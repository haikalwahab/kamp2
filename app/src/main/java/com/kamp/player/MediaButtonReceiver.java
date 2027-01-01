package com.kamp.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * Headset and Bluetooth buttons that arrive while Kamp's media session is not running
 * (paused for a long time, or after Stop). Android keeps sending them to the app that played last.
 * The music plays inside the page, so this only works while Kamp is still open in the background.
 */
public class MediaButtonReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null || !Intent.ACTION_MEDIA_BUTTON.equals(i.getAction())) return;
        KeyEvent ev = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (ev == null || ev.getAction() != KeyEvent.ACTION_DOWN || ev.getRepeatCount() > 0) return;
        String cmd;
        switch (ev.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                cmd = PlayerService.sPlaying ? "pause" : "play"; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: cmd = "pause"; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: cmd = "next"; break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: cmd = "prev"; break;
            case KeyEvent.KEYCODE_MEDIA_STOP: cmd = "stop"; break;
            default: return;
        }
        if (MainActivity.current == null) return;   // Kamp is closed: nothing to play with
        if (cmd.equals("play") || cmd.equals("next") || cmd.equals("prev")) MainActivity.startPlayer(c);
        MainActivity.jsCmd(cmd);
    }
}
