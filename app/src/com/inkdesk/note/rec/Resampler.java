package com.inkdesk.note.rec;

/** Any sample rate to 16 kHz mono, in pieces. Windowed-sinc, so speech keeps its clarity and nothing folds back. */
final class Resampler {
    private static final int ZERO = 12, STEPS = 256;
    private final double ratio;
    private final float[][] table;
    private final int half;
    private float[] buf = new float[0];
    /** Index of buf[0] in the input, and the next output sample. */
    private long base, next;

    Resampler(int from, int to) {
        ratio = (double) from / to;
        if (from == to) {
            table = null;
            half = 0;
            return;
        }
        double cut = Math.min(1, 1 / ratio) * 0.95;
        half = (int) Math.ceil(ZERO / cut);
        table = new float[STEPS + 1][2 * half + 1];
        for (int s = 0; s <= STEPS; s++) {
            double sum = 0;
            for (int k = -half; k <= half; k++) {
                double x = k - (double) s / STEPS, w = Math.abs(x) >= half ? 0 : 0.5 + 0.5 * Math.cos(Math.PI * x / half);
                double v = (x == 0 ? 1 : Math.sin(Math.PI * x * cut) / (Math.PI * x * cut)) * w;
                table[s][k + half] = (float) v;
                sum += v;
            }
            for (int k = 0; k <= 2 * half; k++) table[s][k] /= (float) sum;
        }
        base = -half;
        buf = new float[half];
    }

    float[] push(float[] in, int n) {
        if (table == null) return java.util.Arrays.copyOf(in, n);
        float[] all = java.util.Arrays.copyOf(buf, buf.length + n);
        System.arraycopy(in, 0, all, buf.length, n);
        long end = base + all.length;
        int count = 0;
        while ((long) ((next + count) * ratio) + half + 1 < end) count++;
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            double x = (next + i) * ratio;
            long at = (long) x;
            float[] t = table[(int) ((x - at) * STEPS + 0.5)];
            int from = (int) (at - half - base);
            float v = 0;
            for (int k = 0; k < t.length; k++) v += t[k] * all[from + k];
            out[i] = v;
        }
        next += count;
        int drop = (int) Math.max(0, Math.min(all.length, (long) (next * ratio) - half - base));
        buf = java.util.Arrays.copyOfRange(all, drop, all.length);
        base += drop;
        return out;
    }
}
