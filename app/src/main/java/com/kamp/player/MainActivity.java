package com.kamp.player;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.content.pm.ActivityInfo;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Kamp: the web player (assets/index.html) inside a WebView, plus a small bridge that
 * remembers the music folders/files the user picked (persistable SAF permissions), so songs
 * are read straight from the phone every time the app opens. Nothing is copied.
 */
public class MainActivity extends Activity {

    static final String HOST = "appassets.androidplatform.net";
    static final int REQ_TREE = 1;
    static final int REQ_FILES = 2;
    static final int REQ_CHOOSER = 3;
    static final int REQ_PERM_AUDIO = 10;
    static final int REQ_SAVE = 4;
    static final int REQ_WRITE = 5;
    static final int REQ_WRITE_MANY = 6;
    static final int REQ_PERM_WRITE = 11;
    byte[] pendData;
    Uri pendUri;
    String saveText;
    byte[] saveBytes;
    static final String K_ALL = "allMusic";
    static final String K_TREES = "trees";
    static final String K_FILES = "files";

    WebView web;
    SharedPreferences prefs;
    static MainActivity current;
    boolean full;
    ValueCallback<Uri[]> chooserCb;
    ByteArrayOutputStream wBuf;
    String wTarget;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("kamp", MODE_PRIVATE);
        current = this;
        KampWidget.updateAll(this);
        full = prefs.getBoolean("full", false);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 9);
        }
        // start in the colour of the last skin used (saved by setBarColor), so there is no flash of another colour
        String bar = prefs.getString("bar", "#2b2b2b");
        applyBarColor(bar);

        web = new WebView(this);
        try { web.setBackgroundColor(Color.parseColor(bar)); } catch (Exception e) { web.setBackgroundColor(Color.parseColor("#2b2b2b")); }
        setContentView(web);
        // no system scrollbar line along the screen edge while the page scrolls (it ignores the skin)
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        try { registerReceiver(volRx, new IntentFilter("android.media.VOLUME_CHANGED_ACTION")); } catch (Exception ignored) { }
        // Keep the page's process at high priority while the app is in the background,
        // otherwise Android slows it down and heavy audio effects (8D, room) crackle and stutter.
        if (Build.VERSION.SDK_INT >= 26) {
            try { web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false); } catch (Throwable t) { }
        }

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        // lets the page's own display size (Accessibility) work: the page sets its layout width and scale itself
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);

        web.addJavascriptInterface(new Bridge(), "KampAndroid");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (chooserCb != null) chooserCb.onReceiveValue(null);
                chooserCb = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_CHOOSER);
                } catch (Exception e) {
                    chooserCb = null;
                    return false;
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return intercept(request);
            }

            /* Android ended the page's process (low memory, WebView update): without this the whole app closes.
               Start the screen again and let the page continue the song where it was. */
            @android.annotation.TargetApi(26)
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                if (prefs != null) prefs.edit().putBoolean("resumeAfterGone", PlayerService.sPlaying).apply();
                try {
                    android.view.ViewGroup p = (android.view.ViewGroup) view.getParent();
                    if (p != null) p.removeView(view);
                } catch (Exception ignored) { }
                if (web == view) web = null;
                try { view.destroy(); } catch (Exception ignored) { }
                mh.post(new Runnable() {
                    @Override
                    public void run() { recreate(); }
                });
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        applyFull();
        alarmPending = getIntent() != null && getIntent().getBooleanExtra("alarm", false);
        if (alarmPending) overLock(true);
        web.loadUrl("https://" + HOST + "/assets/index.html");
    }

    /** Opened by the alarm (from its notification or the alarm itself) while Kamp was already running. */
    boolean alarmPending;
    boolean startLater;

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("alarm", false)) {
            try { ((android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(AlarmReceiver.NID); } catch (Exception ignored) { }
            overLock(true);
            jsCmd("alarmShow");
        }
    }

    /** Only while the alarm rings: show Kamp over the lock screen and switch the screen on. */
    @SuppressWarnings("deprecation")
    void overLock(boolean on) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on);
            setTurnScreenOn(on);
        } else if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
    }

    /** Back button: keep the music playing, just send the app to the background. */
    @Override
    public void onBackPressed() {
        /* the page closes what is on top first (menu, dialog, Now Playing, bedside clock, full screen); only when nothing is open does the app go to the background */
        if (web == null) { moveTaskToBack(true); return; }
        web.evaluateJavascript("(window.kampBack&&window.kampBack())?'1':'0'", new android.webkit.ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                if (v == null || !v.contains("1")) moveTaskToBack(true);
            }
        });
    }


    /** Starts the music service as a foreground service (allowed here: alarm, widget tap, app on screen). */
    static void startPlayer(Context c) {
        if (PlayerService.instance != null) return;
        try {
            Intent i = new Intent(c, PlayerService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) { }
    }

    /** Runs a player command (play, pause, toggle, next, prev, stop) inside the page. */
    static void jsCmd(final String c) {
        final MainActivity a = current;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (a.web != null) a.web.evaluateJavascript("window.kampCmd&&window.kampCmd('" + c + "')", null);
            }
        });
    }

    int sysVolPct() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return max > 0 ? Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max) : 100;
        } catch (Exception e) { return 100; }
    }

    void pushSysVol() {
        if (web != null) web.evaluateJavascript("window.onSysVol&&window.onSysVol(" + sysVolPct() + ")", null);
    }

    // volume keys, the system slider or Bluetooth earbuds changed the media volume: move the VOL slider too
    BroadcastReceiver volRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i != null && i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", AudioManager.STREAM_MUSIC) == AudioManager.STREAM_MUSIC) pushSysVol();
        }
    };

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(volRx); } catch (Exception ignored) { }
        if (current == this) current = null;
        mh.removeCallbacks(rescan);
        if (musicObs != null) {
            try {
                getContentResolver().unregisterContentObserver(musicObs);
            } catch (Exception ignored) {
            }
            musicObs = null;
        }
        KampWidget.updateAll(this);
        if (PlayerService.instance != null && !isChangingConfigurations()) PlayerService.instance.stopNow();
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    void applyFull() {
        View d = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = full ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            getWindow().setAttributes(lp);
        }
        if (full) {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    /** Android shows the bars again after some gestures; hide them again in full screen. */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && full) applyFull();
    }

    void applyBarColor(String hex) {
        try {
            int c = Color.parseColor(hex);
            if (prefs != null) prefs.edit().putString("bar", hex).apply();
            getWindow().setStatusBarColor(c);
            getWindow().setNavigationBarColor(c);
            if (web != null) web.setBackgroundColor(c);
        } catch (Exception ignored) {
        }
    }

    static Bitmap decodeCover(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            int sample = 1;
            while (o.outWidth / sample > 512 || o.outHeight / sample > 512) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o2);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ serving files

    WebResourceResponse intercept(WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!HOST.equals(u.getHost())) return null;
        String path = u.getPath();
        if (path == null) return notFound();
        try {
            if (path.startsWith("/assets/")) {
                String name = path.substring("/assets/".length());
                InputStream in = getAssets().open(name);
                String mime = mimeOf(name);
                Map<String, String> h = new HashMap<>();
                h.put("Access-Control-Allow-Origin", "*");
                return new WebResourceResponse(mime, mime.startsWith("text/") || mime.endsWith("javascript") ? "utf-8" : null, 200, "OK", h, in);
            }
            if (path.equals("/media")) {
                String cu = u.getQueryParameter("u");
                if (cu == null) return notFound();
                // the player asks with p=1: give it a cleaned copy when the file is one it can't open
                if ("1".equals(u.getQueryParameter("p"))) {
                    File fx = playableCopy(Uri.parse(cu));
                    if (fx != null) return fileResponse(fx, fx.getName().endsWith(".ogg") ? "audio/ogg" : "audio/mp4", r.getRequestHeaders());
                }
                return media(Uri.parse(cu), r.getRequestHeaders());
            }
        } catch (Exception e) {
            return notFound();
        }
        return notFound();
    }

    WebResourceResponse media(Uri cu, Map<String, String> reqHeaders) throws IOException {
        ContentResolver cr = getContentResolver();
        AssetFileDescriptor afd = cr.openAssetFileDescriptor(cu, "r");
        if (afd == null) return notFound();
        // the real size of the file right now; the size kept in Android's media library can be out of date
        // (e.g. just after the tags were edited), and a wrong size makes the player stall when seeking
        long len = afd.getLength();
        try {
            long st = afd.getParcelFileDescriptor().getStatSize();
            if (st > 0 && afd.getStartOffset() == 0) len = st;
        } catch (Exception ignored) {
        }
        if (len < 0) len = querySize(cu);

        String mime = cr.getType(cu);
        if (mime == null || mime.isEmpty() || mime.equals("application/octet-stream")) {
            // media-library links end in a number, so look up the file's real name to guess the type
            String nm = queryName(cu);
            mime = mimeOf(nm != null ? nm : String.valueOf(cu.getLastPathSegment()));
        }
        // what the file really holds, from its first bytes: a name like ".mp3" can hide M4A or Ogg audio,
        // and a wrong type stops the WebView player from opening it
        String sn = sniffMime(cr, cu);
        if (sn != null) mime = sn;
        // raw AAC (ADTS) files are reported under several names; the WebView player only knows "audio/aac" for them
        String ml = mime.toLowerCase(Locale.ROOT);
        // Opus and Ogg: phones report them as audio/opus, audio/x-opus+ogg, application/ogg or even video/ogg;
        // the WebView player knows them as audio/ogg, so go by the file name for these
        String fnm = sn == null ? queryName(cu) : null;
        if (fnm != null) {
            String fl = fnm.toLowerCase(Locale.ROOT);
            if (fl.endsWith(".opus") || fl.endsWith(".ogg") || fl.endsWith(".oga")) { mime = "audio/ogg"; ml = mime; }
        }
        if (ml.contains("opus") || ml.equals("application/ogg") || ml.equals("video/ogg") || ml.equals("application/x-ogg")) { mime = "audio/ogg"; ml = mime; }
        if (ml.equals("audio/aac-adts") || ml.equals("audio/x-aac") || ml.equals("audio/aacp") || ml.equals("audio/vnd.dlna.adts") || ml.equals("audio/mp4a-latm")) mime = "audio/aac";

        String range = null;
        if (reqHeaders != null) {
            for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                if ("range".equalsIgnoreCase(e.getKey())) range = e.getValue();
            }
        }

        long start = 0;
        long end = len - 1;
        int status = 200;
        String reason = "OK";
        if (range != null && range.startsWith("bytes=") && len > 0) {
            String spec = range.substring(6).split(",")[0].trim();
            int dash = spec.indexOf('-');
            try {
                if (dash == 0) {                     // "bytes=-500" (last 500 bytes)
                    long n = Long.parseLong(spec.substring(1).trim());
                    start = Math.max(0, len - n);
                } else if (dash > 0) {
                    start = Long.parseLong(spec.substring(0, dash).trim());
                    String e2 = spec.substring(dash + 1).trim();
                    if (!e2.isEmpty()) end = Math.min(Long.parseLong(e2), len - 1);
                }
                status = 206;
                reason = "Partial Content";
            } catch (NumberFormatException ignored) {
                start = 0;
                end = len - 1;
            }
            if (start > end) {
                afd.close();
                Map<String, String> h = new HashMap<>();
                h.put("Content-Range", "bytes */" + len);
                return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0]));
            }
        }

        InputStream in = afd.createInputStream();
        skipFully(in, start);
        in = new java.io.BufferedInputStream(in, 64 * 1024);

        Map<String, String> h = new HashMap<>();
        h.put("Accept-Ranges", "bytes");
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        if (len >= 0) {
            long count = end - start + 1;
            h.put("Content-Length", String.valueOf(count));
            if (status == 206) h.put("Content-Range", "bytes " + start + "-" + end + "/" + len);
            in = new BoundedInputStream(in, count);
        }
        return new WebResourceResponse(mime, null, status, reason, h, in);
    }

    /* ---------- cleaned copies for files the WebView player refuses (see Playable) ---------- */
    final Map<String, String> playChecked = new HashMap<>();   // uri+size -> cleaned file path, or "" when not needed

    File playableCopy(Uri cu) {
        try {
            ContentResolver cr = getContentResolver();
            long size = querySize(cu);
            String key = cu.toString() + "|" + size;
            synchronized (playChecked) {
                String v = playChecked.get(key);
                if (v != null) { if (v.isEmpty()) return null; File f = new File(v); if (f.length() > 0) return f; }
            }
            String kind = null;
            InputStream h = cr.openInputStream(cu);
            if (h != null) {
                byte[] b = new byte[12];
                int n = 0, r;
                while (n < 12 && (r = h.read(b, n, 12 - n)) > 0) n += r;
                h.close();
                kind = Playable.kind(b);
            }
            String done = "";
            if (kind != null && size <= Playable.MAX) {
                File dir = new File(getCacheDir(), "playable");
                if (!dir.isDirectory()) dir.mkdirs();
                File out = new File(dir, Integer.toHexString(key.hashCode()) + (kind.equals("ogg") ? ".ogg" : ".m4a"));
                if (out.length() > 0) done = out.getPath();
                else {
                    InputStream in = cr.openInputStream(cu);
                    byte[] d = in == null ? null : Playable.readAll(in, size);
                    if (in != null) in.close();
                    File tmp = new File(dir, out.getName() + ".part");
                    boolean ok = d != null && (kind.equals("ogg") ? Playable.cleanOgg(d, tmp) : Playable.fastStart(d, tmp));
                    if (ok && tmp.renameTo(out)) { done = out.getPath(); trimPlayable(dir); }
                    else tmp.delete();
                }
            }
            synchronized (playChecked) {
                if (playChecked.size() > 2000) playChecked.clear();
                playChecked.put(key, done);
            }
            return done.isEmpty() ? null : new File(done);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Keeps the cleaned copies under 300 MB, oldest out first. */
    static void trimPlayable(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        long total = 0;
        for (File f : fs) { total += f.length(); if (total > 300L * 1024 * 1024) f.delete(); }
    }

    /** Serves a file from the app's own storage, with byte ranges, like media() does for the phone's files. */
    static WebResourceResponse fileResponse(File f, String mime, Map<String, String> reqHeaders) throws IOException {
        long len = f.length(), start = 0, end = len - 1;
        int status = 200;
        String reason = "OK", range = null;
        if (reqHeaders != null) for (Map.Entry<String, String> e : reqHeaders.entrySet()) if ("range".equalsIgnoreCase(e.getKey())) range = e.getValue();
        if (range != null && range.startsWith("bytes=") && len > 0) {
            String spec = range.substring(6).split(",")[0].trim();
            int dash = spec.indexOf('-');
            try {
                if (dash == 0) start = Math.max(0, len - Long.parseLong(spec.substring(1).trim()));
                else if (dash > 0) {
                    start = Long.parseLong(spec.substring(0, dash).trim());
                    String e2 = spec.substring(dash + 1).trim();
                    if (!e2.isEmpty()) end = Math.min(Long.parseLong(e2), len - 1);
                }
                status = 206;
                reason = "Partial Content";
            } catch (NumberFormatException ignored) { start = 0; end = len - 1; }
            if (start > end) {
                Map<String, String> h = new HashMap<>();
                h.put("Content-Range", "bytes */" + len);
                return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0]));
            }
        }
        f.setLastModified(System.currentTimeMillis());
        InputStream in = new java.io.FileInputStream(f);
        skipFully(in, start);
        Map<String, String> h = new HashMap<>();
        h.put("Accept-Ranges", "bytes");
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        h.put("Content-Length", String.valueOf(end - start + 1));
        if (status == 206) h.put("Content-Range", "bytes " + start + "-" + end + "/" + len);
        return new WebResourceResponse(mime, null, status, reason, h, new BoundedInputStream(new java.io.BufferedInputStream(in, 64 * 1024), end - start + 1));
    }

    static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) {
            long k = in.skip(n);
            if (k <= 0) {
                if (in.read() < 0) return;
                k = 1;
            }
            n -= k;
        }
    }

    static WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html";
        if (n.endsWith(".js")) return "application/javascript";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".woff")) return "font/woff";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".aac")) return "audio/aac";
        if (n.endsWith(".m4a") || n.endsWith(".mp4")) return "audio/mp4";
        if (n.endsWith(".ogg") || n.endsWith(".oga") || n.endsWith(".opus")) return "audio/ogg";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".webm")) return "audio/webm";
        return "application/octet-stream";
    }

    static boolean isAudio(String name, String mime) {
        if (mime != null && mime.startsWith("audio/")) return true;
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".aac") || n.endsWith(".ogg") || n.endsWith(".oga")
                || n.endsWith(".opus") || n.endsWith(".wav") || n.endsWith(".flac") || n.endsWith(".webm");
    }

    final Map<String, String> sniffed = new HashMap<>();

    /** The audio type from the file's first bytes (MP4/M4A, Ogg, FLAC, WAV, WebM, MP3, raw AAC), or null if unknown. */
    String sniffMime(ContentResolver cr, Uri u) {
        String key = u.toString();
        synchronized (sniffed) {
            if (sniffed.containsKey(key)) return sniffed.get(key);
        }
        String m = null;
        InputStream in = null;
        try {
            in = cr.openInputStream(u);
            byte[] b = new byte[12];
            int n = 0;
            while (in != null && n < 12) {
                int r = in.read(b, n, 12 - n);
                if (r < 0) break;
                n += r;
            }
            if (n >= 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') m = "audio/mp4";
            else if (n >= 4 && b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') m = "audio/ogg";
            else if (n >= 4 && b[0] == 'f' && b[1] == 'L' && b[2] == 'a' && b[3] == 'C') m = "audio/flac";
            else if (n >= 4 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') m = "audio/wav";
            else if (n >= 4 && (b[0] & 0xff) == 0x1A && (b[1] & 0xff) == 0x45 && (b[2] & 0xff) == 0xDF && (b[3] & 0xff) == 0xA3) m = "audio/webm";
            else if (n >= 3 && b[0] == 'I' && b[1] == 'D' && b[2] == '3') m = "audio/mpeg";
            else if (n >= 2 && (b[0] & 0xff) == 0xFF && ((b[1] & 0xff) & 0xF6) == 0xF0) m = "audio/aac";
            else if (n >= 2 && (b[0] & 0xff) == 0xFF && ((b[1] & 0xff) & 0xE0) == 0xE0) m = "audio/mpeg";
        } catch (Exception ignored) {
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
        }
        synchronized (sniffed) {
            if (sniffed.size() > 400) sniffed.clear();
            sniffed.put(key, m);
        }
        return m;
    }

    /** Forget what a file was sniffed as (after its tags were rewritten). */
    void unsniff(Uri u) {
        synchronized (sniffed) { sniffed.remove(u.toString()); }
    }

    String queryName(Uri u) {
        Cursor c = null;
        try {
            c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    long querySize(Uri u) {
        Cursor c = null;
        try {
            c = getContentResolver().query(u, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }

    // ------------------------------------------------------------------ picking & scanning

    class Bridge {
        // The VOL slider follows the phone's media volume: read it, set it (no system popup)
        @JavascriptInterface
        public int sysVol() { return sysVolPct(); }

        @JavascriptInterface
        public void setSysVol(int pct) {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int v = Math.max(0, Math.min(max, Math.round(pct / 100f * max)));
                if (v != am.getStreamVolume(AudioManager.STREAM_MUSIC)) am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void pickFolder() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    try {
                        startActivityForResult(i, REQ_TREE);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void pickFiles() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    // some phones list .opus files as "ogg" or "unknown" instead of audio, so allow those too
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/ogg", "application/x-ogg", "video/ogg", "application/octet-stream"});
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    try {
                        startActivityForResult(i, REQ_FILES);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        /** Re-reads every remembered folder and file; called by the page on start-up. */
        @JavascriptInterface
        public void scan() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    deliver(scanAll(), false);
                }
            }).start();
        }

        /** Song/state changed: update the notification and keep playing in the background. */
        @JavascriptInterface
        public void updateNow(String title, String artist, final boolean playing, String cover) {
            PlayerService.sTitle = title == null || title.isEmpty() ? "Kamp" : title;
            PlayerService.sArtist = artist == null ? "" : artist;
            PlayerService.sPlaying = playing;
            if ("none".equals(cover)) {
                PlayerService.sArt = null;
            } else if (cover != null && cover.startsWith("data:")) {
                PlayerService.sArt = decodeCover(cover);
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (PlayerService.instance != null) {
                        PlayerService.instance.refresh();
                    } else if (playing) {
                        Intent i = new Intent(MainActivity.this, PlayerService.class);
                        try {
                            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                            else startService(i);
                        } catch (Exception e) {
                            // Android does not allow it from the background: try again as soon as Kamp is on screen
                            startLater = true;
                        }
                    }
                }
            });
        }

        /** Copy text (lyrics) to the Android clipboard. */
        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Kamp", text));
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        /** Position / length / speed for the notification seek bar. A new length also updates the metadata. */
        @JavascriptInterface
        public void updatePos(final double posMs, final double durMs, final boolean playing, final double speed) {
            final long dur = (long) Math.max(0, durMs);
            final boolean durChanged = dur != PlayerService.sDur;
            PlayerService.sPos = (long) Math.max(0, posMs);
            PlayerService.sDur = dur;
            PlayerService.sPosAt = android.os.SystemClock.elapsedRealtime();
            PlayerService.sSpeed = (float) (speed > 0 ? speed : 1);
            PlayerService.sPlaying = playing;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    PlayerService ps = PlayerService.instance;
                    if (ps == null) return;
                    if (durChanged) ps.refresh();
                    else ps.refreshState();
                    KampWidget.updateAll(getApplicationContext());
                }
            });
        }

        /** Full screen: hides the status bar (and notification icons) and the navigation bar. */
        @JavascriptInterface
        public void setFullscreen(final boolean on) {
            prefs.edit().putBoolean("full", on).apply();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    full = on;
                    applyFull();
                }
            });
        }

        /** True once after the page was rebuilt while music was playing: the page then plays on. */
        @JavascriptInterface
        public boolean takeResume() {
            boolean b = prefs != null && prefs.getBoolean("resumeAfterGone", false);
            if (b) prefs.edit().putBoolean("resumeAfterGone", false).apply();
            return b;
        }

        /** True when the phone's battery saver leaves Kamp alone in the background. */
        @JavascriptInterface
        public boolean batteryFree() {
            if (Build.VERSION.SDK_INT < 23) return true;
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception e) { return true; }
        }

        /** Asks Android to leave Kamp out of battery optimisation (or opens that settings page). */
        @JavascriptInterface
        public void askBatteryFree() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT < 23) return;
                    try {
                        Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        try { startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) { }
                    }
                }
            });
        }

        /** Bedside-clock alarm run by Android: the moment in ms since 1970, or 0 to remove it. */
        @JavascriptInterface
        public void setAlarm(double at) {
            AlarmReceiver.schedule(MainActivity.this, (long) at);
        }

        /** The alarm was stopped or snoozed: Kamp goes back behind the lock screen. */
        @JavascriptInterface
        public void alarmDone() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() { overLock(false); }
            });
        }

        /** True once, when Kamp was started by the alarm; the page then rings. */
        @JavascriptInterface
        public boolean takeAlarm() {
            boolean b = alarmPending;
            alarmPending = false;
            if (b) try { ((android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(AlarmReceiver.NID); } catch (Exception ignored) { }
            return b;
        }

        /** Screen light for the bedside clock: 0.0-1.0, or below 0 to follow the phone again. */
        @JavascriptInterface
        public void setBrightness(final float v) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = v < 0 ? android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.01f, Math.min(1f, v));
                    getWindow().setAttributes(lp);
                }
            });
        }

        /** Screen turn for the full-screen visualizer: "land", "port", or "auto" (follow the phone). */
        @JavascriptInterface
        public void setOrientation(final String o) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    int r = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
                    if ("land".equals(o)) r = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
                    else if ("port".equals(o)) r = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
                    setRequestedOrientation(r);
                }
            });
        }

        /** Keep the screen on (true) or let it turn off as usual (false). */
        @JavascriptInterface
        public void keepScreen(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        /** Songs now reached through their folder: give back the single-file permissions (Android keeps at most ~512). */
        @JavascriptInterface
        public void forgetFiles(String json) {
            try {
                JSONArray arr = new JSONArray(json);
                Set<String> files = new HashSet<>(prefs.getStringSet(K_FILES, new HashSet<String>()));
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.getString(i);
                    files.remove(u);
                    try {
                        getContentResolver().releasePersistableUriPermission(Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {
                    }
                }
                prefs.edit().putStringSet(K_FILES, files).apply();
            } catch (Exception ignored) {
            }
        }

        /** How many single files / folders Android currently remembers for Kamp. */
        @JavascriptInterface
        public int grantCount() {
            try {
                return getContentResolver().getPersistedUriPermissions().size();
            } catch (Exception e) {
                return 0;
            }
        }

        /** "All music on this phone": one permission, no limit, new songs appear by themselves. */
        @JavascriptInterface
        public void enableAllMusic() {
            prefs.edit().putBoolean(K_ALL, true).apply();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (hasAudioPermission()) deliverAllMusic();
                    else requestPermissions(new String[]{audioPermission()}, REQ_PERM_AUDIO);
                }
            });
        }

        /** Read every song on the phone once (asks for the permission first if needed); nothing is added automatically afterwards. */
        @JavascriptInterface
        public void readAllMusicOnce() {
            prefs.edit().putBoolean(K_ALL, false).apply();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (hasAudioPermission()) deliverMusicOnce();
                    else {
                        readOncePending = true;
                        requestPermissions(new String[]{audioPermission()}, REQ_PERM_AUDIO);
                    }
                }
            });
        }

        @JavascriptInterface
        public void disableAllMusic() {
            prefs.edit().putBoolean(K_ALL, false).apply();
        }

        @JavascriptInterface
        public boolean allMusicOn() {
            return prefs.getBoolean(K_ALL, false) && hasAudioPermission();
        }

        /** True when Android still lets Kamp open this song. */
        @JavascriptInterface
        public boolean canRead(String uri) {
            try {
                AssetFileDescriptor a = getContentResolver().openAssetFileDescriptor(Uri.parse(uri), "r");
                if (a == null) return false;
                a.close();
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        /** Saving edited tags into a music file: the page sends the new file in pieces. */
        @JavascriptInterface
        public boolean writeBegin(String uri) {
            wTarget = uri;
            wBuf = new ByteArrayOutputStream();
            return true;
        }

        @JavascriptInterface
        public void writeChunk(String b64) {
            if (wBuf == null) return;
            byte[] b = Base64.decode(b64, Base64.DEFAULT);
            wBuf.write(b, 0, b.length);
        }

        @JavascriptInterface
        public String writeEnd() {
            if (wBuf == null || wTarget == null) return "nothing to write";
            byte[] data = wBuf.toByteArray();
            wBuf = null;
            final Uri u = Uri.parse(wTarget);
            wTarget = null;
            try {
                return doWrite(u, data);
            } catch (SecurityException e) {
                return askToWrite(u, data, e);
            }
        }

        /**
         * Before changing a whole album: ask Android once for all its songs from the media library,
         * instead of one question per song. Returns "ok" when nothing needs asking, else "pending".
         */
        @JavascriptInterface
        public String askWriteMany(String json) {
            if (Build.VERSION.SDK_INT < 30) return "ok";
            try {
                JSONArray a = new JSONArray(json);
                final java.util.List<Uri> media = new java.util.ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    Uri u = Uri.parse(a.getString(i));
                    if ("media".equals(u.getAuthority())) media.add(u);
                }
                if (media.isEmpty()) return "ok";
                final android.content.IntentSender is = MediaStore.createWriteRequest(getContentResolver(), media).getIntentSender();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            startIntentSenderForResult(is, REQ_WRITE_MANY, null, 0, 0, 0);
                        } catch (Exception e) {
                            notifyWrite("no permission");
                        }
                    }
                });
                return "pending";
            } catch (Exception e) {
                return "ok";
            }
        }

        @JavascriptInterface
        public void writeAbort() {
            wBuf = null;
            wTarget = null;
        }

        /** Home-screen widget colours (JSON from the current skin) and language. */
        @JavascriptInterface
        public void setWidgetTheme(final String json) {
            KampWidget.saveTheme(getApplicationContext(), json);
        }

        /** Status/navigation bar colour, so it matches the current skin. */
        @JavascriptInterface
        public void setBarColor(final String hex) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    applyBarColor(hex);
                }
            });
        }


        /** Automatic backup: write the backup quietly to Download/Kamp (no dialog) and keep only the newest 4.
         *  Android 10+: through MediaStore Downloads, no permission needed. Older: public Download/Kamp when
         *  storage permission is granted, otherwise the app's own files folder. Returns where it went, or "". */
        @JavascriptInterface
        public String autoBackup(String name, String text) {
            if (name == null || text == null || !name.startsWith("Kamp-auto-")) return "";
            byte[] data;
            try { data = text.getBytes("UTF-8"); } catch (Exception e) { return ""; }
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContentResolver();
                Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                String rel = Environment.DIRECTORY_DOWNLOADS + "/Kamp/";
                // replace a backup from the same day, then list ours to prune the old ones
                ArrayList<long[]> mine = new ArrayList<long[]>();
                ArrayList<String> names = new ArrayList<String>();
                Cursor c = null;
                try {
                    c = cr.query(coll, new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                            MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE 'Kamp-auto-%'",
                            new String[]{rel}, null);
                    while (c != null && c.moveToNext()) { mine.add(new long[]{c.getLong(0)}); names.add(c.getString(1)); }
                } catch (Exception ignored) {
                } finally { if (c != null) c.close(); }
                for (int i = 0; i < names.size(); i++) {
                    if (name.equals(names.get(i))) {
                        try { cr.delete(ContentUris.withAppendedId(coll, mine.get(i)[0]), null, null); } catch (Exception ignored) { }
                        names.remove(i); mine.remove(i); i--;
                    }
                }
                Uri out = null;
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                    out = cr.insert(coll, v);
                    if (out == null) return "";
                    OutputStream os = cr.openOutputStream(out);
                    if (os == null) return "";
                    try { os.write(data); } finally { os.close(); }
                } catch (Exception e) {
                    if (out != null) try { cr.delete(out, null, null); } catch (Exception ignored) { }
                    return "";
                }
                // keep the newest 4 (names sort by date: Kamp-auto-YYYYMMDD.json)
                ArrayList<Integer> idx = new ArrayList<Integer>();
                for (int i = 0; i < names.size(); i++) idx.add(i);
                final ArrayList<String> fn = names;
                java.util.Collections.sort(idx, new java.util.Comparator<Integer>() {
                    @Override public int compare(Integer a, Integer b) { return fn.get(b).compareTo(fn.get(a)); }
                });
                for (int k = 3; k < idx.size(); k++) {
                    try { cr.delete(ContentUris.withAppendedId(coll, mine.get(idx.get(k))[0]), null, null); } catch (Exception ignored) { }
                }
                return "Download/Kamp/" + name;
            }
            File dir;
            String shown;
            boolean pub = checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (pub) {
                dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kamp");
                shown = "Download/Kamp/";
            } else {
                File base = getExternalFilesDir(null);
                if (base == null) base = getFilesDir();
                dir = new File(base, "backups");
                shown = dir.getAbsolutePath() + "/";
            }
            if (!dir.isDirectory() && !dir.mkdirs()) return "";
            File f = new File(dir, name);
            FileOutputStream fo = null;
            try {
                fo = new FileOutputStream(f);
                fo.write(data);
            } catch (Exception e) {
                return "";
            } finally {
                if (fo != null) try { fo.close(); } catch (IOException ignored) { }
            }
            File[] all = dir.listFiles();
            if (all != null) {
                ArrayList<File> ours = new ArrayList<File>();
                for (File x : all) if (x.getName().startsWith("Kamp-auto-")) ours.add(x);
                File[] arr = ours.toArray(new File[0]);
                Arrays.sort(arr, new java.util.Comparator<File>() {
                    @Override public int compare(File a, File b) { return b.getName().compareTo(a.getName()); }
                });
                for (int k = 4; k < arr.length; k++) arr[k].delete();
            }
            return shown + name;
        }

        /** Save a text file (e.g. a playlist .m3u) where the user chooses. */
        @JavascriptInterface
        public void saveText(final String name, String text) {
            saveText = text;
            saveBytes = null;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType(name.endsWith(".m3u") ? "audio/x-mpegurl" : name.endsWith(".json") ? "application/json" : "text/plain");
                    i.putExtra(Intent.EXTRA_TITLE, name);
                    try {
                        startActivityForResult(i, REQ_SAVE);
                    } catch (Exception e) {
                        saveText = null;
                    }
                }
            });
        }

        /** Save a picture (the Kamp Wrapped card) where the user chooses. */
        @JavascriptInterface
        public void saveImage(final String name, String b64) {
            try { saveBytes = Base64.decode(b64, Base64.DEFAULT); } catch (Exception e) { saveBytes = null; return; }
            saveText = null;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("image/png");
                    i.putExtra(Intent.EXTRA_TITLE, name);
                    try {
                        startActivityForResult(i, REQ_SAVE);
                    } catch (Exception e) {
                        saveBytes = null;
                    }
                }
            });
        }

        /** Share a picture to other apps. It is put in Pictures/Kamp first so other apps can open it
         *  (Android 10+). On older Android the user picks where to save it instead. */
        @JavascriptInterface
        public void shareImage(final String b64) {
            final byte[] png;
            try { png = Base64.decode(b64, Base64.DEFAULT); } catch (Exception e) { return; }
            if (Build.VERSION.SDK_INT < 29) { saveImage("kamp-wrapped.png", b64); return; }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Uri uri = null;
                    OutputStream out = null;
                    try {
                        android.content.ContentValues v = new android.content.ContentValues();
                        v.put(MediaStore.Images.Media.DISPLAY_NAME, "kamp-wrapped-" + System.currentTimeMillis() + ".png");
                        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kamp");
                        uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                        if (uri != null) {
                            out = getContentResolver().openOutputStream(uri);
                            if (out != null) out.write(png);
                        }
                    } catch (Exception e) {
                        uri = null;
                    } finally {
                        if (out != null) try { out.close(); } catch (Exception ignored) { }
                    }
                    if (uri == null) return;
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("image/png");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(Intent.createChooser(send, "Kamp Wrapped"));
                    } catch (Exception ignored) { }
                }
            });
        }

        /** Lyrics file next to a song (same name, .lrc), or "" when there is none. */
        @JavascriptInterface
        public String lrcFor(String songUri) {
            try {
                Uri u = Uri.parse(songUri);
                if (DocumentsContract.isDocumentUri(MainActivity.this, u)) {
                    String id = DocumentsContract.getDocumentId(u);
                    int dot = id.lastIndexOf('.');
                    if (dot > 0) {
                        String lid = id.substring(0, dot) + ".lrc";
                        Uri lu;
                        try {
                            String tree = DocumentsContract.getTreeDocumentId(u);
                            lu = DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri(u.getAuthority(), tree), lid);
                        } catch (Exception e) {
                            lu = DocumentsContract.buildDocumentUri(u.getAuthority(), lid);
                        }
                        String t = readAll(lu);
                        if (t != null) return t;
                    }
                }
                if ("media".equals(u.getAuthority())) {
                    Cursor c = getContentResolver().query(u, new String[]{"_data"}, null, null, null);
                    if (c != null) {
                        try {
                            if (c.moveToFirst()) {
                                String path = c.getString(0);
                                int dot = path == null ? -1 : path.lastIndexOf('.');
                                if (dot > 0) {
                                    java.io.File f = new java.io.File(path.substring(0, dot) + ".lrc");
                                    if (f.canRead()) {
                                        String t = readAll(Uri.fromFile(f));
                                        if (t != null) return t;
                                    }
                                }
                            }
                        } finally {
                            c.close();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return "";
        }

        /** Forget all remembered folders and files. */
        @JavascriptInterface
        public void forgetAll() {
            for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                try {
                    getContentResolver().releasePersistableUriPermission(p.getUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
            }
            prefs.edit().clear().apply();
        }
    }



    /** Writes the new file; a SecurityException is passed on so the caller can ask the user. */
    String doWrite(Uri u, byte[] data) {
        OutputStream out = null;
        try {
            out = getContentResolver().openOutputStream(u, "wt");
            if (out == null) return "cannot open file";
            out.write(data);
            out.flush();
            return "ok";
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * Songs found through "all music on this phone" belong to Android's media library:
     * Android asks the user once per song before another app may change the file.
     */
    String askToWrite(Uri u, byte[] data, SecurityException e) {
        if (!"media".equals(u.getAuthority())) return "no permission";
        pendData = data;
        pendUri = u;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                java.util.List<Uri> one = new java.util.ArrayList<>();
                one.add(u);
                launchSender(MediaStore.createWriteRequest(getContentResolver(), one).getIntentSender());
                return "pending";
            }
            if (Build.VERSION.SDK_INT == 29 && e instanceof android.app.RecoverableSecurityException) {
                launchSender(((android.app.RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender());
                return "pending";
            }
            if (Build.VERSION.SDK_INT < 29) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, REQ_PERM_WRITE);
                    }
                });
                return "pending";
            }
        } catch (Exception ignored) {
        }
        pendData = null;
        pendUri = null;
        return "no permission";
    }

    void notifyWrite(String r) {
        final String js = "window.onNativeWrite&&window.onNativeWrite(" + JSONObject.quote(r) + ")";
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript(js, null);
            }
        });
    }

    void launchSender(final android.content.IntentSender is) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    startIntentSenderForResult(is, REQ_WRITE, null, 0, 0, 0);
                } catch (Exception e) {
                    finishPending(false);
                }
            }
        });
    }

    /** The user answered: write the waiting file (or give up) and tell the page. */
    void finishPending(final boolean allowed) {
        final byte[] data = pendData;
        final Uri u = pendUri;
        pendData = null;
        pendUri = null;
        new Thread(new Runnable() {
            @Override
            public void run() {
                String r = "no permission";
                if (allowed && data != null && u != null) {
                    try {
                        r = doWrite(u, data);
                    } catch (SecurityException e) {
                        r = "no permission";
                    }
                }
                final String js = "window.onNativeWrite&&window.onNativeWrite(" + JSONObject.quote(r) + ")";
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (web != null) web.evaluateJavascript(js, null);
                    }
                });
            }
        }).start();
    }

    String readAll(Uri u) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(u);
            if (in == null) return null;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0 && o.size() < 512 * 1024) o.write(b, 0, n);
            return new String(o.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_WRITE_MANY) {
            super.onActivityResult(requestCode, resultCode, data);
            notifyWrite(resultCode == RESULT_OK ? "ok" : "no permission");
            return;
        }
        if (requestCode == REQ_WRITE) {
            super.onActivityResult(requestCode, resultCode, data);
            finishPending(resultCode == RESULT_OK);
            return;
        }
        if (requestCode == REQ_SAVE) {
            super.onActivityResult(requestCode, resultCode, data);
            String text = saveText;
            byte[] bytes = saveBytes;
            saveText = null;
            saveBytes = null;
            boolean ok = false;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && (text != null || bytes != null)) {
                OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(data.getData(), "wt");
                    if (out != null) { out.write(bytes != null ? bytes : text.getBytes("UTF-8")); ok = true; }
                } catch (Exception ignored) {
                } finally {
                    if (out != null) try { out.close(); } catch (Exception ignored) { }
                }
            }
            final String msg = ok ? "saved" : "notsaved";
            if (web != null) web.evaluateJavascript("window.onNativeMsg&&window.onNativeMsg('" + msg + "')", null);
            return;
        }
        onActivityResult2(requestCode, resultCode, data);
    }

    void onActivityResult2(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CHOOSER) {
            if (chooserCb != null) chooserCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            chooserCb = null;
            return;
        }
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_TREE && data.getData() != null) {
            final Uri tree = data.getData();
            keep(tree);
            remember(K_TREES, tree.toString());
            new Thread(new Runnable() {
                @Override
                public void run() {
                    JSONArray out = new JSONArray();
                    Set<String> seen = new HashSet<>();
                    scanTree(tree, out, seen);
                    deliver(allMusicOn() ? viaMedia(out, mediaIndex()) : out, true);
                }
            }).start();
        } else if (requestCode == REQ_FILES) {
            final Set<String> picked = new HashSet<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) picked.add(u.toString());
                }
            } else if (data.getData() != null) {
                picked.add(data.getData().toString());
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    // with "all music" on, a picked song that Android's music catalogue already knows
                    // is opened through the catalogue: no per-file permission is used, so no 512 limit
                    Map<String, JSONObject> idx = allMusicOn() ? mediaIndex() : null;
                    JSONArray out = new JSONArray();
                    for (String s : picked) {
                        Uri u = Uri.parse(s);
                        JSONObject o = fileInfo(u);
                        if (o == null) continue;
                        JSONObject m = idx == null ? null : idx.get(o.optString("name") + "|" + o.optLong("size"));
                        if (m != null) {
                            out.put(m);
                        } else {
                            keep(u);
                            remember(K_FILES, s);
                            out.put(o);
                        }
                    }
                    deliver(out, true);
                }
            }).start();
        }
    }

    String audioPermission() {
        return Build.VERSION.SDK_INT >= 33 && getApplicationInfo().targetSdkVersion >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE";
    }

    boolean hasAudioPermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") == PackageManager.PERMISSION_GRANTED) return true;
        return Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.READ_MEDIA_AUDIO") == PackageManager.PERMISSION_GRANTED;
    }

    boolean askedSettings = false;

    /** Permission was refused for good ("don't ask again"): open the app's settings so the user can allow it there. */
    void openAppSettings() {
        askedSettings = true;
        try {
            Intent i = new Intent("android.settings.APPLICATION_DETAILS_SETTINGS", Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushSysVol();
        if (startLater) { startLater = false; if (PlayerService.sPlaying) startPlayer(this); }
        // back in the app: pick up songs added meanwhile (downloads, copies)
        if (!firstResume && prefs != null && prefs.getBoolean(K_ALL, false)) {
            mh.removeCallbacks(rescan);
            mh.postDelayed(rescan, 1500);
        }
        firstResume = false;
        watchMusic();
        // back from the settings page with the permission now allowed: read the music right away
        if (askedSettings && prefs != null && prefs.getBoolean(K_ALL, false) && hasAudioPermission()) {
            askedSettings = false;
            deliverAllMusic();
        }
    }

    /* "All music": when Android adds or removes songs, read the catalogue again (a few seconds later, once) */
    final android.os.Handler mh = new android.os.Handler(android.os.Looper.getMainLooper());
    android.database.ContentObserver musicObs = null;
    boolean firstResume = true;
    final Runnable rescan = new Runnable() {
        @Override
        public void run() {
            if (prefs == null || !prefs.getBoolean(K_ALL, false) || !hasAudioPermission()) return;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    deliver(scanAll(), false);
                }
            }).start();
        }
    };

    void watchMusic() {
        if (musicObs != null || prefs == null || !prefs.getBoolean(K_ALL, false)) return;
        musicObs = new android.database.ContentObserver(mh) {
            @Override
            public void onChange(boolean selfChange) {
                mh.removeCallbacks(rescan);
                mh.postDelayed(rescan, 4000);
            }
        };
        try {
            getContentResolver().registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, musicObs);
        } catch (Exception e) {
            musicObs = null;
        }
    }

    boolean readOncePending = false;

    /** One read of Android's music catalogue, without watching for new songs. */
    void deliverMusicOnce() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONArray out = new JSONArray();
                scanMedia(out, new HashSet<String>());
                deliver(out, true, "all");
            }
        }).start();
    }

    void deliverAllMusic() {
        watchMusic();
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONArray out = new JSONArray();
                scanMedia(out, new HashSet<String>());
                deliver(out, true, "all");
            }
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM_WRITE) {
            finishPending(grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (requestCode != REQ_PERM_AUDIO) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (readOncePending && !prefs.getBoolean(K_ALL, false)) {
                readOncePending = false;
                deliverMusicOnce();
            } else deliverAllMusic();
        } else {
            readOncePending = false;
            boolean forever = Build.VERSION.SDK_INT >= 23 && !shouldShowRequestPermissionRationale(audioPermission());
            final String js = "window.onNativeMsg&&window.onNativeMsg('" + (forever ? "permSettings" : "permDenied") + "')";
            if (web != null) web.evaluateJavascript(js, null);
            if (forever) openAppSettings();      // keep the choice on; it starts working once allowed in settings
            else prefs.edit().putBoolean(K_ALL, false).apply();
        }
    }

    /** Every song Android's media catalogue knows about (internal storage and SD card), ringtones and voice notes excluded. */
    void scanMedia(JSONArray out, Set<String> seen) {
        Uri base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                // folder of the song, for "Browse by folder"
                Build.VERSION.SDK_INT >= 29 ? "relative_path" : "_data"
        };
        Cursor c = null;
        try {
            String path = "IFNULL(" + (Build.VERSION.SDK_INT >= 29 ? "relative_path" : "_data") + ",'')";
            String dur = MediaStore.Audio.Media.DURATION;
            String noTone = MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND " + MediaStore.Audio.Media.IS_ALARM + " = 0 AND "
                    + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0";
            // short files are songs too when they sit in a Music folder (intros, interludes)
            String inMusic = "(" + path + " LIKE 'Music/%' OR " + path + " LIKE '%/Music/%')";
            String ogg = "(" + MediaStore.Audio.Media.DISPLAY_NAME + " LIKE '%.opus' OR " + MediaStore.Audio.Media.DISPLAY_NAME + " LIKE '%.ogg' OR "
                    + MediaStore.Audio.Media.MIME_TYPE + " IN ('audio/ogg','audio/opus','audio/x-opus+ogg','application/ogg'))";
            // voice messages and recordings are not music
            String voice = "(" + path + " LIKE '%Voice Notes%' OR " + path + " LIKE '%Voice Recorder%' OR " + path + " LIKE '%VoiceRecorder%' OR "
                    + path + " LIKE '%Sound recordings%' OR " + path + " LIKE '%Recordings/%' OR " + path + " LIKE '%Call%Record%')";
            String sel = "(" + MediaStore.Audio.Media.IS_MUSIC + " != 0 OR (" + noTone + " AND (" + dur + " >= 45000 OR " + inMusic + ")) OR ("
                    + ogg + " AND " + noTone + " AND (IFNULL(" + dur + ",0) = 0 OR " + dur + " >= 45000 OR " + inMusic + "))) AND NOT " + voice;
            c = getContentResolver().query(base, cols, sel, null, null);
            if (c == null) return;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String u = ContentUris.withAppendedId(base, id).toString();
                if (!seen.add(u)) continue;
                JSONObject o = new JSONObject();
                o.put("u", u);
                o.put("name", c.isNull(1) ? "Song" : c.getString(1));
                o.put("size", c.isNull(2) ? 0 : c.getLong(2));
                o.put("lm", c.isNull(3) ? 0 : c.getLong(3) * 1000L);
                if (!c.isNull(4)) {
                    String d = c.getString(4);
                    if (Build.VERSION.SDK_INT < 29) {          // full path: keep the folder, drop "/storage/emulated/0/"
                        int sl = d.lastIndexOf('/');
                        d = sl > 0 ? d.substring(0, sl) : "";
                        d = d.replaceFirst("^/storage/emulated/\\d+/?", "").replaceFirst("^/storage/[^/]+/?", "");
                    }
                    o.put("d", d.replaceAll("/+$", ""));
                }
                out.put(o);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
    }

    boolean allMusicOn() {
        return prefs != null && prefs.getBoolean(K_ALL, false) && hasAudioPermission();
    }

    /** Android's music catalogue by "file name|size". */
    Map<String, JSONObject> mediaIndex() {
        JSONArray a = new JSONArray();
        scanMedia(a, new HashSet<String>());
        Map<String, JSONObject> m = new HashMap<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) m.put(o.optString("name") + "|" + o.optLong("size"), o);
        }
        return m;
    }

    /** Swap folder songs for their catalogue entries where Android knows them. */
    JSONArray viaMedia(JSONArray in, Map<String, JSONObject> idx) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject o = in.optJSONObject(i);
            if (o == null) continue;
            JSONObject m = idx.get(o.optString("name") + "|" + o.optLong("size"));
            out.put(m != null ? m : o);
        }
        return out;
    }

    void keep(Uri u) {
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
    }

    void remember(String key, String value) {
        Set<String> set = new HashSet<>(prefs.getStringSet(key, new HashSet<String>()));
        set.add(value);
        prefs.edit().putStringSet(key, set).apply();
    }

    JSONArray scanAll() {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        boolean all = allMusicOn();
        if (all) scanMedia(out, seen);
        Set<String> known = new HashSet<>();
        if (all) for (int i = 0; i < out.length(); i++) {
            JSONObject o = out.optJSONObject(i);
            if (o != null) known.add(o.optString("name") + "|" + o.optLong("size"));
        }
        for (String t : prefs.getStringSet(K_TREES, new HashSet<String>())) {
            JSONArray tr = new JSONArray();
            scanTree(Uri.parse(t), tr, seen);
            for (int i = 0; i < tr.length(); i++) {
                JSONObject o = tr.optJSONObject(i);
                // already listed from the music catalogue: don't list it twice
                if (o != null && !known.contains(o.optString("name") + "|" + o.optLong("size"))) out.put(o);
            }
        }
        for (String f : prefs.getStringSet(K_FILES, new HashSet<String>())) {
            if (seen.contains(f)) continue;
            JSONObject o = fileInfo(Uri.parse(f));
            if (o != null) {
                out.put(o);
                seen.add(f);
            }
        }
        return out;
    }

    void scanTree(Uri tree, JSONArray out, Set<String> seen) {
        try {
            walk(tree, DocumentsContract.getTreeDocumentId(tree), out, seen, 0);
        } catch (Exception ignored) {
            // permission revoked or folder deleted: just skip it
        }
    }

    void walk(Uri tree, String docId, JSONArray out, Set<String> seen, int depth) {
        if (depth > 8) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        Cursor c = null;
        try {
            c = getContentResolver().query(children, cols, null, null, null);
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(tree, id, out, seen, depth + 1);
                } else if (isAudio(name, mime)) {
                    String u = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                    if (!seen.add(u)) continue;
                    JSONObject o = new JSONObject();
                    o.put("u", u);
                    o.put("name", name == null ? "Lagu" : name);
                    o.put("size", c.isNull(3) ? 0 : c.getLong(3));
                    o.put("lm", c.isNull(4) ? 0 : c.getLong(4));
                    out.put(o);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
    }

    JSONObject fileInfo(Uri u) {
        Cursor c = null;
        try {
            c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
            if (c == null || !c.moveToFirst()) return null;
            JSONObject o = new JSONObject();
            o.put("u", u.toString());
            o.put("name", c.isNull(0) ? "Lagu" : c.getString(0));
            o.put("size", c.isNull(1) ? 0 : c.getLong(1));
            o.put("lm", 0);
            return o;
        } catch (Exception e) {
            return null;   // file was moved or deleted
        } finally {
            if (c != null) c.close();
        }
    }

    void deliver(JSONArray arr, boolean explicit) {
        deliver(arr, explicit, "");
    }

    void deliver(JSONArray arr, boolean explicit, String mode) {
        final String js = "window.onNativeFiles&&window.onNativeFiles(" + arr.toString() + "," + explicit + ",'" + mode + "')";
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript(js, null);
            }
        });
    }

    /** Lets the player read only the requested byte range of a song. */
    static class BoundedInputStream extends InputStream {
        private final InputStream in;
        private long left;

        BoundedInputStream(InputStream in, long limit) {
            this.in = in;
            this.left = limit;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int b = in.read();
            if (b >= 0) left--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(in.available(), left);
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
