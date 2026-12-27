package com.kamp.player;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * The bedside-clock alarm, run by Android itself: it goes off even when Kamp is in the background,
 * the screen is off or the bedside clock is closed.
 */
public class AlarmReceiver extends BroadcastReceiver {
    static final String CH = "kamp_alarm";
    static final int NID = 77;

    static int piFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
    }

    static PendingIntent fire(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class);
        i.setAction("com.kamp.player.ALARM");
        return PendingIntent.getBroadcast(c, 7, i, piFlags());
    }

    static PendingIntent open(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.setAction("com.kamp.player.OPEN_ALARM");
        i.putExtra("alarm", true);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 8, i, piFlags());
    }

    /** Sets the alarm for the given moment (milliseconds since 1970), or removes it when at <= 0. */
    static void schedule(Context c, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent p = fire(c);
        am.cancel(p);
        if (at <= System.currentTimeMillis()) return;
        try {
            // shows the alarm icon in the status bar and is allowed to wake the phone exactly on time
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, open(c)), p);
        } catch (SecurityException e) {
            if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
            else am.setExact(AlarmManager.RTC_WAKEUP, at, p);
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        PlayerService.sPlaying = true;
        MainActivity.startPlayer(c);
        // Kamp is still running: let the page ring (music with a soft fade-in) and bring the app forward
        if (MainActivity.current != null) {
            MainActivity.jsCmd("alarm");
            try {
                Intent i = new Intent(c, MainActivity.class);
                i.putExtra("alarm", true);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                c.startActivity(i);
            } catch (Exception ignored) { }
        }
        // a notification that opens Kamp over the lock screen (and starts it if it was closed)
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH, "Alarm", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH) : new Notification.Builder(c);
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Kamp")
                .setContentText("Alarm")
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(open(c))
                .setFullScreenIntent(open(c), true);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_MAX);
        try { nm.notify(NID, b.build()); } catch (Exception ignored) { }
    }
}
