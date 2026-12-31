package org.touchgrass.escape.targets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.view.WindowManager;

/** Floats the fill over other apps without any activity, the way chat heads do. */
public final class Floater extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        WindowManager windows = app.getSystemService(WindowManager.class);
        int width = app.getResources().getDisplayMetrics().widthPixels;
        // Centered, so it's clear of where the rig taps the app below.
        windows.addView(new Fill(app), new WindowManager.LayoutParams(
                width * 6 / 10, width * 6 / 10,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE));
        Fill.log(context, "float");
    }
}
