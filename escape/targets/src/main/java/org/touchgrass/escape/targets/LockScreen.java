package org.touchgrass.escape.targets;

import android.os.Bundle;
import android.view.WindowManager;

/** Shows over the keyguard. */
public final class LockScreen extends Screen {
    // The manifest attributes that replaced these flags only exist from API 27.
    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle state) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        super.onCreate(state);
    }
}
