package org.touchgrass.escape.targets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;

/** Someone calls in this app. A screen of it that is open shows that over the keyguard, and Android's audio mode changes if asked to. */
public final class Ring extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int mode = intent.getIntExtra("mode", AudioManager.MODE_INVALID);
        if (mode != AudioManager.MODE_INVALID) context.getSystemService(AudioManager.class).setMode(mode);
        if (Screen.open != null && Build.VERSION.SDK_INT >= 27) {
            Screen.open.setShowWhenLocked(true);
            Screen.open.setTurnScreenOn(true);
        }
    }
}
