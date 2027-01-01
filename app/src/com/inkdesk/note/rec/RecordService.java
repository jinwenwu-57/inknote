package com.inkdesk.note.rec;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

import com.inkdesk.note.T;
import com.inkdesk.note.R;

/** Keeps a recording alive while the screen is off or another app is in front. */
public class RecordService extends Service {
    private static final String STOP = "stop";
    private PowerManager.WakeLock awake;

    public static void start(Context c, String note) {
        c.startForegroundService(new Intent(c, RecordService.class).putExtra("note", note));
    }

    public static void stop() { Recorder.stop(); }

    static Notification.Builder note(Context c, String title, String text) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("work", T.s("录音和转文字"), NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(c, "work").setSmallIcon(R.drawable.ic_mic).setContentTitle(title).setContentText(text).setOngoing(true)
                .setOnlyAlertOnce(true);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && STOP.equals(i.getAction())) {
            Recorder.stop();
            return START_NOT_STICKY;
        }
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, RecordService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, note(this, T.s("墨痕正在录音"), T.s("锁屏后也会继续录")).addAction(new Notification.Action.Builder(null, T.s("停止"), stop).build()).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        String note = i == null ? null : i.getStringExtra("note");
        if (note == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (awake == null) {
            awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Mohen:record");
            awake.acquire(6 * 3600_000L + 60_000);
        }
        Recorder.start(this, note);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (awake != null && awake.isHeld()) awake.release();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
