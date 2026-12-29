package com.djm800.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;

/**
 * Keeps the process (and with it the sound engine) alive while the screen is off or another app is in front:
 * a foreground service with a notification, a processor wake lock, and Wi-Fi locks for network MIDI.
 */
public class PlayService extends Service {
    private static final String CHANNEL = "play";
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private WifiManager.MulticastLock multicast;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Звук работает", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("DJM-800 DJ App")
                .setContentText("Звуковой движок работает — нажмите, чтобы вернуться")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // the microphone type may only be named once the permission is granted
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK | (mic ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0));
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(1, n);
            }
        } catch (RuntimeException e) {
            try {
                if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(1, n);
            } catch (RuntimeException e2) {
                stopSelf();                      // the sound still works while the app is on the screen
                return START_NOT_STICKY;
            }
        }
        locks();
        return START_NOT_STICKY;
    }

    private void locks() {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "djm800:play");
                wake.setReferenceCounted(false);
            }
            if (!wake.isHeld()) wake.acquire();
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                if (wifi == null) {
                    wifi = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "djm800:net");
                    wifi.setReferenceCounted(false);
                }
                if (!wifi.isHeld()) wifi.acquire();
                if (multicast == null) {                 // lets the engine answer "who offers network MIDI" questions (mDNS)
                    multicast = wm.createMulticastLock("djm800:mdns");
                    multicast.setReferenceCounted(false);
                }
                if (!multicast.isHeld()) multicast.acquire();
            }
        } catch (RuntimeException ignored) {
            // a missing lock only means the system may slow the app down with the screen off
        }
    }

    @Override
    public void onDestroy() {
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (RuntimeException ignored) {}
        try { if (wifi != null && wifi.isHeld()) wifi.release(); } catch (RuntimeException ignored) {}
        try { if (multicast != null && multicast.isHeld()) multicast.release(); } catch (RuntimeException ignored) {}
        stopForeground(true);
        super.onDestroy();
    }

    /** The app was swiped away from the list of recent apps: the sound must stop with it. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Engine.shutdown();
        stopSelf();
        Process.killProcess(Process.myPid());
    }
}
