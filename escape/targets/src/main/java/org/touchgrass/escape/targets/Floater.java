package org.touchgrass.escape.targets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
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
        windows.addView(new Fill(app) {
            private boolean drawn;

            /** Android may hold the window back, so it only counts once it draws. */
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (!drawn) log(app, "float");
                drawn = true;
            }
        }, new WindowManager.LayoutParams(
                width * 6 / 10, width * 6 / 10,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE));
    }
}
