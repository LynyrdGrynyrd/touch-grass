package org.touchgrass.escape.targets;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/** A flat fill that keeps moving, and a log of every touch that arrives. */
public class Screen extends Activity {
    static final String TAG = "TGEscape";

    /** Enter picture-in-picture on leaving. */
    private boolean pip;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new Fill(this));
        apply(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        apply(intent);
    }

    private void apply(Intent intent) {
        boolean before = pip;
        pip = intent.getBooleanExtra("pip", false);
        // The other screens don't support picture-in-picture, and asking there throws.
        if (Build.VERSION.SDK_INT >= 31 && pip != before) {
            setPictureInPictureParams(new PictureInPictureParams.Builder().setAutoEnterEnabled(pip).build());
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (pip && Build.VERSION.SDK_INT < 31) {
            enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean entered, Configuration configuration) {
        super.onPictureInPictureModeChanged(entered, configuration);
        log(entered ? "pip" : "unpip");
    }

    @Override
    protected void onResume() {
        super.onResume();
        log("resume");
        if (isInMultiWindowMode()) log("windowed");
    }

    @Override
    public void onMultiWindowModeChanged(boolean entered, Configuration configuration) {
        super.onMultiWindowModeChanged(entered, configuration);
        if (entered) log("windowed");
    }

    @Override
    protected void onPause() {
        super.onPause();
        log("pause");
    }

    @Override
    protected void onStop() {
        super.onStop();
        log("stop");
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        log(focused ? "focus" : "unfocus");
    }

    private void log(String event) {
        Log.i(TAG, getPackageName() + " " + event + " " + SystemClock.elapsedRealtime());
    }

    private final class Fill extends View {
        private final int color;

        Fill(Context context) {
            super(context);
            color = context.getColor(R.color.fill);
        }

        /** The unused channels count up every 100 ms, so a snapshot of the app can be told from the app. */
        @Override
        protected void onDraw(Canvas canvas) {
            int phase = (int) (SystemClock.elapsedRealtime() / 100 % 12) * 4;
            canvas.drawColor(Color.rgb(
                    Math.max(Color.red(color), phase),
                    Math.max(Color.green(color), phase),
                    Math.max(Color.blue(color), phase)));
            postInvalidateDelayed(50);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) log("touch");
            return true;
        }
    }
}
