package com.hamza.kemet.browser.gecko;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Foreground mediaPlayback service keeping GeckoView video audio playing when screen locks or browser minimizes! */
public final class GeckoBgAudioService extends Service {
    public static final String ACTION_START = "com.hamza.kemet.browser.gecko.BG_START";
    public static final String ACTION_STOP = "com.hamza.kemet.browser.gecko.BG_STOP";
    public static final String EXTRA_TITLE = "title";
    private static final String CH = "araby_gecko_bg_audio";
    private static final int NID = 8844;

    public static volatile boolean isActive = false;
    private PowerManager.WakeLock wakeLock;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel c = new NotificationChannel(CH, "3araby Gecko · صوت بالخلفية", NotificationManager.IMPORTANCE_LOW);
                c.setShowBadge(false);
                nm.createNotificationChannel(c);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(act)) {
            isActive = false;
            releaseWl();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        if (title == null || title.trim().isEmpty()) title = "تشغيل صوت الفيديو بالخلفية";
        isActive = true;
        acquireWl();

        Intent open = new Intent(this, GeckoBrowserActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent opi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, GeckoBgAudioService.class).setAction(ACTION_STOP);
        PendingIntent spi = PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Notification n = nb.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("🎧 3araby Gecko Pro · صوت بالخلفية")
                .setContentText(title)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(opi)
                .addAction(0, "⏹ إيقاف", spi).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NID, n);
        return START_STICKY;
    }

    private void acquireWl() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "arabygecko:BgAudio");
            }
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(3 * 60 * 60 * 1000L);
        } catch (Throwable ignored) {}
    }

    private void releaseWl() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
    }

    @Override public void onDestroy() { isActive = false; releaseWl(); super.onDestroy(); }
}
