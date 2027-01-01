package org.touchgrass.escape.targets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/** A flat fill that keeps moving, and a log of every touch that arrives. */
class Fill extends View {
    private final int color;
    /** Stands still, as an app does that only shows text. */
    boolean still;
    /** What to do once the next picture is out. */
    Runnable drawn;
    /** Gets to a touch long after it was made, so the log says when that was. */
    boolean hangs;

    Fill(Context context) {
        super(context);
        color = context.getColor(R.color.fill);
    }

    static void log(Context context, String event) {
        log(context, event, SystemClock.elapsedRealtime());
    }

    private static void log(Context context, String event, long at) {
        Log.i("TGEscape", context.getPackageName() + " " + event + " " + at);
    }

    /** The unused channels count up every 100 ms, so a snapshot of the app can be told from the app. */
    @Override
    protected void onDraw(Canvas canvas) {
        int phase = (int) (SystemClock.elapsedRealtime() / 100 % 12) * 4;
        canvas.drawColor(Color.rgb(
                Math.max(Color.red(color), phase),
                Math.max(Color.green(color), phase),
                Math.max(Color.blue(color), phase)));
        if (!still) postInvalidateDelayed(50);
        if (drawn != null) post(drawn);
        drawn = null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            long waited = hangs ? SystemClock.uptimeMillis() - event.getEventTime() : 0;
            log(getContext(), "touch", SystemClock.elapsedRealtime() - waited);
        }
        return true;
    }
}
