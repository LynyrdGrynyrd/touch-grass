package org.touchgrass.escape.targets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.view.WindowManager;

/** Lays a see-through window over the whole screen that takes every touch, with a patch of the fill in it. */
public final class Modal extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        // Without any of the flags that let touches through, Android tells accessibility
        // services nothing about the windows below.
        app.getSystemService(WindowManager.class).addView(new Fill(app) {
            @Override
            protected void onDraw(Canvas canvas) {
                canvas.clipRect(getWidth() / 4, getHeight() * 6 / 10, getWidth() * 3 / 4, getHeight() * 3 / 4);
                super.onDraw(canvas);
            }
        }, new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT));
    }
}
