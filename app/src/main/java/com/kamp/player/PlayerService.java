package com.kamp.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps Kamp alive while music plays in the background and shows the
 * media notification (also used by the lock screen and headset buttons).
 * The music itself plays in MainActivity's WebView; this service only
 * forwards button presses to it.
 */
public class PlayerService extends Service {

    static final String CHANNEL = "kamp_playback";
    static final int NOTIF_ID = 7;
    static final String ACT = "com.kamp.player.";

    static PlayerService instance;

    // Latest state, set by MainActivity's bridge.
    static String sTitle = "Kamp";
    static String sArtist = "";
    static boolean sPlaying = false;
    static Bitmap sArt = null;
    /** Position (ms) at the time it was reported, song length (ms) and speed, for the notification seek bar. */
    static long sPos = 0, sDur = 0, sPosAt = 0;
    static float sSpeed = 1f;

    MediaSession session;
    PowerManager.WakeLock wakeLock;

    /* Audio focus (calls, other apps) is handled by the WebView itself; asking for it here too
       made the two fight and stop the music every time Play was pressed. */

    /** Headphones unplugged / Bluetooth headset disconnected: pause instead of playing on the speaker. */
    final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()) && sPlaying) {
                MainActivity.jsCmd("pause");
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Pemutar musik", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Kontrol musik Kamp");
            ch.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }

        session = new MediaSession(this, "Kamp");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { MainActivity.jsCmd("play"); }
            @Override public void onPause() { MainActivity.jsCmd("pause"); }
            @Override public void onSkipToNext() { MainActivity.jsCmd("next"); }
            @Override public void onSkipToPrevious() { MainActivity.jsCmd("prev"); }
            @Override public void onSeekTo(long pos) { sPos = Math.max(0, pos); sPosAt = android.os.SystemClock.elapsedRealtime(); MainActivity.jsCmd("seek:" + sPos); refreshState(); }
            @Override public void onStop() { MainActivity.jsCmd("stop"); stopNow(); }
        });
        /* Android 7 only passes headset buttons to a session that says it takes them */
        if (Build.VERSION.SDK_INT < 26) {
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        }
        /* headset / Bluetooth buttons pressed after the session ended (long pause, Stop): Android sends them here */
        try {
            Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON).setClass(this, MediaButtonReceiver.class);
            session.setMediaButtonReceiver(PendingIntent.getBroadcast(this, 6, mb, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } catch (Exception ignored) { }
        session.setActive(true);

        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kamp:playback");
            wakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (a != null && a.startsWith(ACT)) {
            String c = a.substring(ACT.length());
            if (c.equals("dismiss")) {          // the paused notification was swiped away
                if (!sPlaying) stopNow();
                return START_NOT_STICKY;
            }
            if (c.equals("stop")) {
                MainActivity.jsCmd("stop");
                showNotification();      // must be foreground before stopping
                stopNow();
                return START_NOT_STICKY;
            }
            MainActivity.jsCmd(c);
        }
        refresh();
        return START_NOT_STICKY;
    }

    /** Called whenever the song or play/pause state changes. */
    void refresh() {
        MediaMetadata.Builder md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, sTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, sArtist);
        if (sArt != null) md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, sArt);
        if (sDur > 0) md.putLong(MediaMetadata.METADATA_KEY_DURATION, sDur);
        session.setMetadata(md.build());
        refreshState();
        showNotification();
        // paused for a while: let the notification be swiped away (it comes back, fixed, when the music plays)
        mh.removeCallbacks(detach);
        if (!sPlaying) mh.postDelayed(detach, 5 * 60 * 1000L);
        KampWidget.updateAll(this);
        if (wakeLock != null) {
            if (sPlaying) wakeLock.acquire(6 * 60 * 60 * 1000L);
            else if (wakeLock.isHeld()) wakeLock.release();
        }
    }

    final android.os.Handler mh = new android.os.Handler(android.os.Looper.getMainLooper());
    final Runnable detach = new Runnable() {
        @SuppressWarnings("deprecation")
        @Override
        public void run() {
            if (sPlaying) return;
            stopForeground(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, build(false));
        }
    };

    /** Play state and position only: cheap, called on play / pause / seek. */
    void refreshState() {
        if (session == null) return;
        long at = sPosAt > 0 ? sPosAt : android.os.SystemClock.elapsedRealtime();
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP
                        | PlaybackState.ACTION_SEEK_TO)
                .setState(sPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        sDur > 0 ? sPos : PlaybackState.PLAYBACK_POSITION_UNKNOWN, sPlaying ? sSpeed : 0f, at)
                .build());
    }

    PendingIntent action(String c, int code) {
        Intent i = new Intent(this, PlayerService.class).setAction(ACT + c);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @SuppressWarnings("deprecation")
    void showNotification() {
        Notification n = build(true);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, n);
        }
    }

    @SuppressWarnings("deprecation")
    Notification build(boolean fixed) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        b.setSmallIcon(R.drawable.ic_n_note)
                .setContentTitle(sTitle)
                .setContentText(sArtist)
                .setContentIntent(openPi)
                .setOngoing(fixed)
                .setDeleteIntent(action("dismiss", 5))
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(R.drawable.ic_n_prev, "Sebelumnya", action("prev", 1))
                .addAction(sPlaying ? R.drawable.ic_n_pause : R.drawable.ic_n_play,
                        sPlaying ? "Jeda" : "Putar", action("toggle", 2))
                .addAction(R.drawable.ic_n_next, "Berikutnya", action("next", 3))
                .addAction(R.drawable.ic_n_close, "Stop", action("stop", 4))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (sArt != null) b.setLargeIcon(sArt);
        return b.build();
    }

    @SuppressWarnings("deprecation")
    void stopNow() {
        mh.removeCallbacks(detach);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(true);
        stopSelf();
    }

    /** App swiped away from recent apps: stop like other music players. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        /* stop the music itself too: otherwise the page can keep playing with no notification to stop it */
        sPlaying = false;
        MainActivity.stopMusicNow();
        stopNow();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(noisy); } catch (Exception ignored) { }
        sPlaying = false;
        KampWidget.updateAll(this);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (session != null) {
            session.setActive(false);
            session.release();
        }
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
