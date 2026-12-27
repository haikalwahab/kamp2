package com.kamp.player;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

/**
 * Home-screen widget: cover, song title, artist, time and progress, plus previous / play-pause / next
 * with pixel icons. Colours follow the current Kamp skin (sent by the app through setWidgetTheme).
 * While Kamp is open (even in the background) the buttons control it directly;
 * when it is closed, any tap opens the app.
 */
public class MobiWidget extends AppWidgetProvider {

    static final String ACT = "com.kamp.player.WIDGET_";
    static final Handler H = new Handler(Looper.getMainLooper());
    static Context appCtx;
    /** While music plays, refresh once a second so the time and progress bar move. */
    static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            if (appCtx != null) updateAll(appCtx);
        }
    };

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        updateAll(ctx);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (a != null && a.startsWith(ACT)) {
            String c = a.substring(ACT.length());
            if (MainActivity.current != null) {
                // a tap on the widget may start the music service even from the background
                if (c.equals("play") || c.equals("toggle")) MainActivity.startPlayer(ctx);
                MainActivity.jsCmd(c);
            }
            return;
        }
        super.onReceive(ctx, intent);
    }

    static PendingIntent cmd(Context ctx, String c, int code) {
        if (MainActivity.current == null) return open(ctx);
        Intent i = new Intent(ctx, MobiWidget.class).setAction(ACT + c);
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent open(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, 100, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Skin colours for the widget; defaults are the Windows Classic skin. */
    static final class Theme {
        int face = 0xFFC0C0C0, hi = 0xFFFFFFFF, sh = 0xFF808080, dk = 0xFF0A0A0A, ink = 0xFF000000;
        int lcd = 0xFF000000, grn = 0xFF00E639, dim = 0xFF0A5A1E;
        boolean id = false;
    }

    static int col(JSONObject o, String k, int d) {
        try {
            String s = o.optString(k, "");
            return s.length() > 0 ? Color.parseColor(s) : d;
        } catch (Exception e) {
            return d;
        }
    }

    static Theme theme(Context ctx) {
        Theme t = new Theme();
        try {
            String js = ctx.getSharedPreferences("kamp_widget", Context.MODE_PRIVATE).getString("theme", null);
            if (js == null) return t;
            JSONObject o = new JSONObject(js);
            t.face = col(o, "face", t.face); t.hi = col(o, "hi", t.hi); t.sh = col(o, "sh", t.sh); t.dk = col(o, "dk", t.dk);
            t.ink = col(o, "ink", t.ink); t.lcd = col(o, "lcd", t.lcd); t.grn = col(o, "grn", t.grn); t.dim = col(o, "dim", t.dim);
            t.id = "id".equals(o.optString("lang", ""));
        } catch (Exception ignored) {
        }
        return t;
    }

    static void saveTheme(Context ctx, String json) {
        try {
            ctx.getSharedPreferences("kamp_widget", Context.MODE_PRIVATE).edit().putString("theme", json).apply();
        } catch (Exception ignored) {
        }
        updateAll(ctx);
    }

    /** A Winamp-style raised button face in the skin's colours. */
    static Bitmap bevel(int w, int h, int px, Theme t) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(t.dk); c.drawRect(0, 0, w, h, p);
        p.setColor(t.hi); c.drawRect(0, 0, w - px, h - px, p);
        p.setColor(t.sh); c.drawRect(px, px, w - px, h - px, p);
        p.setColor(t.face); c.drawRect(px, px, w - 2 * px, h - 2 * px, p);
        return b;
    }

    static Bitmap progress(int w, int h, float f, Theme t) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(t.dim); c.drawRect(0, 0, w, h, p);
        p.setColor(t.grn); c.drawRect(0, 0, Math.max(0, Math.min(w, Math.round(w * f))), h, p);
        return b;
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    static void updateAll(Context ctx) {
        try {
            appCtx = ctx.getApplicationContext();
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, MobiWidget.class));
            H.removeCallbacks(TICK);
            if (ids == null || ids.length == 0) return;
            boolean running = MainActivity.current != null;
            Theme t = theme(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            int px = Math.max(1, Math.round(d));
            RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);

            v.setInt(R.id.w_frame, "setBackgroundColor", t.dk);
            v.setInt(R.id.w_root, "setBackgroundColor", t.face);
            v.setInt(R.id.w_lcd, "setBackgroundColor", t.lcd);
            v.setTextColor(R.id.w_title, t.grn);
            v.setTextColor(R.id.w_artist, t.grn);
            v.setTextColor(R.id.w_time, t.grn);
            v.setTextViewText(R.id.w_title, running ? PlayerService.sTitle : "Kamp");
            v.setTextViewText(R.id.w_artist, running ? PlayerService.sArtist : (t.id ? "Ketuk untuk membuka" : "Tap to open"));

            if (running && PlayerService.sArt != null) {
                int s = Math.round(44 * d);
                v.setImageViewBitmap(R.id.w_icon, Bitmap.createScaledBitmap(PlayerService.sArt, s, s, true));
            } else {
                v.setImageViewResource(R.id.w_icon, R.mipmap.ic_launcher);
            }

            long dur = PlayerService.sDur;
            if (running && dur > 0) {
                long pos = PlayerService.sPos;
                if (PlayerService.sPlaying) pos += (long) ((SystemClock.elapsedRealtime() - PlayerService.sPosAt) * PlayerService.sSpeed);
                pos = Math.max(0, Math.min(dur, pos));
                v.setTextViewText(R.id.w_time, fmt(pos) + " / " + fmt(dur));
                v.setViewVisibility(R.id.w_time, View.VISIBLE);
                v.setImageViewBitmap(R.id.w_prog, progress(Math.round(160 * d), Math.max(2, Math.round(3 * d)), (float) pos / dur, t));
                v.setViewVisibility(R.id.w_prog, View.VISIBLE);
            } else {
                v.setViewVisibility(R.id.w_time, View.GONE);
                v.setViewVisibility(R.id.w_prog, View.GONE);
            }

            int bh = Math.round(34 * d);
            v.setImageViewBitmap(R.id.w_prev_bg, bevel(Math.round(34 * d), bh, px, t));
            v.setImageViewBitmap(R.id.w_play_bg, bevel(Math.round(38 * d), bh, px, t));
            v.setImageViewBitmap(R.id.w_next_bg, bevel(Math.round(34 * d), bh, px, t));
            v.setImageViewResource(R.id.w_prev_ic, R.drawable.ic_n_prev);
            v.setImageViewResource(R.id.w_play_ic, running && PlayerService.sPlaying ? R.drawable.ic_n_pause : R.drawable.ic_n_play);
            v.setImageViewResource(R.id.w_next_ic, R.drawable.ic_n_next);
            v.setInt(R.id.w_prev_ic, "setColorFilter", t.ink);
            v.setInt(R.id.w_play_ic, "setColorFilter", t.ink);
            v.setInt(R.id.w_next_ic, "setColorFilter", t.ink);

            v.setOnClickPendingIntent(R.id.w_icon, open(ctx));
            v.setOnClickPendingIntent(R.id.w_lcd, open(ctx));
            v.setOnClickPendingIntent(R.id.w_prev, cmd(ctx, "prev", 101));
            v.setOnClickPendingIntent(R.id.w_play, cmd(ctx, "toggle", 102));
            v.setOnClickPendingIntent(R.id.w_next, cmd(ctx, "next", 103));
            mgr.updateAppWidget(ids, v);

            if (running && PlayerService.sPlaying && dur > 0) H.postDelayed(TICK, 1000);
        } catch (Exception ignored) {
        }
    }
}
