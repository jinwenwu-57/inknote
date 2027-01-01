package com.inkdesk.note.rec;

import com.inkdesk.note.T;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Sound files: the raw AAC stream written while recording, its final .m4a, and decoding of either for recognition. */
public final class Sound {
    public static final int RATE = 16000;
    /** Samples in one AAC frame. */
    static final int FRAME = 1024;

    private Sound() {}

    /** Header of one AAC-LC frame, 16 kHz mono. With it a file cut off anywhere is still readable up to there. */
    static void adts(byte[] h, int payload) {
        int n = payload + 7;
        h[0] = (byte) 0xFF;
        h[1] = (byte) 0xF1;
        h[2] = (byte) (1 << 6 | 8 << 2);
        h[3] = (byte) (1 << 6 | n >> 11);
        h[4] = (byte) (n >> 3);
        h[5] = (byte) ((n & 7) << 5 | 0x1F);
        h[6] = (byte) 0xFC;
    }

    private static boolean fill(InputStream in, byte[] b, int n) throws IOException {
        for (int k = 0; k < n; ) {
            int r = in.read(b, k, n - k);
            if (r < 0) return false;
            k += r;
        }
        return true;
    }

    /** Repacks the frames as .m4a without touching the sound. Returns the length in ms; 0 = nothing usable. */
    static long toM4a(File adts, File m4a) throws IOException {
        MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1);
        // AudioSpecificConfig: AAC-LC, 16 kHz (index 8), one channel.
        f.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{0x14, 0x08}));
        MediaMuxer mux = new MediaMuxer(m4a.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        long frames = 0;
        try (InputStream in = new BufferedInputStream(new FileInputStream(adts), 1 << 16)) {
            int track = mux.addTrack(f);
            mux.start();
            byte[] h = new byte[7], data = new byte[8192];
            MediaCodec.BufferInfo i = new MediaCodec.BufferInfo();
            while (fill(in, h, 7)) {
                if ((h[0] & 0xFF) != 0xFF || (h[1] & 0xF0) != 0xF0) break; // garbage after a crash
                int n = ((h[3] & 3) << 11 | (h[4] & 0xFF) << 3 | (h[5] & 0xE0) >> 5) - 7;
                if (n <= 0 || n > data.length || !fill(in, data, n)) break;
                i.set(0, n, frames * FRAME * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                mux.writeSampleData(track, ByteBuffer.wrap(data, 0, n), i);
                frames++;
            }
            if (frames > 0) mux.stop();
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException(T.s("无法整理录音文件"), e);
        } finally {
            try {
                mux.release();
            } catch (IllegalStateException e) {
                // an empty file has nothing to finish
            }
        }
        return frames * FRAME * 1000 / RATE;
    }

    interface Sink {
        /** 16 kHz mono; returns false to stop. */
        boolean samples(float[] s) throws IOException;
    }

    public static long length(File f) throws IOException {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(f.getPath());
            MediaFormat m = track(x);
            return m.containsKey(MediaFormat.KEY_DURATION) ? m.getLong(MediaFormat.KEY_DURATION) / 1000 : 0;
        } finally {
            x.release();
        }
    }

    private static MediaFormat track(MediaExtractor x) throws IOException {
        for (int i = 0; i < x.getTrackCount(); i++) {
            MediaFormat m = x.getTrackFormat(i);
            if (String.valueOf(m.getString(MediaFormat.KEY_MIME)).startsWith("audio/")) {
                x.selectTrack(i);
                return m;
            }
        }
        throw new IOException(T.s("这个文件里没有声音"));
    }

    /** Decodes from a time on, in small pieces, so length does not matter for memory. Returns the time of the first sample. */
    static long decode(File f, long fromMs, Sink out) throws IOException {
        MediaExtractor x = new MediaExtractor();
        MediaCodec c = null;
        try {
            x.setDataSource(f.getPath());
            MediaFormat m = track(x);
            if (fromMs > 0) x.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long first = Math.max(0, x.getSampleTime() / 1000);
            c = MediaCodec.createDecoderByType(m.getString(MediaFormat.KEY_MIME));
            c.configure(m, null, null, 0);
            c.start();
            int rate = m.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels = m.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            boolean floats = false, fed = false;
            Resampler r = new Resampler(rate, RATE);
            MediaCodec.BufferInfo i = new MediaCodec.BufferInfo();
            int idle = 0;
            while (true) {
                if (!fed) {
                    int k = c.dequeueInputBuffer(10_000);
                    if (k >= 0) {
                        int n = x.readSampleData(c.getInputBuffer(k), 0);
                        if (n < 0) {
                            c.queueInputBuffer(k, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            fed = true;
                        } else {
                            c.queueInputBuffer(k, 0, n, x.getSampleTime(), 0);
                            x.advance();
                        }
                    }
                }
                int k = c.dequeueOutputBuffer(i, 10_000);
                if (k == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat o = c.getOutputFormat();
                    int now = o.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (now != rate) r = new Resampler(rate = now, RATE);
                    channels = o.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    floats = o.containsKey(MediaFormat.KEY_PCM_ENCODING) && o.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT;
                } else if (k >= 0) {
                    idle = 0;
                    ByteBuffer b = c.getOutputBuffer(k).order(ByteOrder.nativeOrder());
                    int n = i.size / (floats ? 4 : 2) / channels;
                    float[] s = new float[n];
                    b.position(i.offset);
                    for (int j = 0; j < n; j++) {
                        float v = 0;
                        for (int h = 0; h < channels; h++) v += floats ? b.getFloat() : b.getShort() / 32768f;
                        s[j] = v / channels;
                    }
                    c.releaseOutputBuffer(k, false);
                    if (n > 0 && !out.samples(r.push(s, n))) return first;
                    if ((i.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return first;
                } else if (++idle > 1000) throw new IOException(T.s("录音解码没有响应"));
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException(T.s("无法解码这个录音：{0}", e.getMessage()), e);
        } finally {
            if (c != null) c.release();
            x.release();
        }
    }
}
