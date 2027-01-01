package org.touchgrass.escape.targets;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.WindowManager;

/** Shows the fill and logs how the system treats it. */
public class Screen extends Activity {
    /** Enter picture-in-picture on leaving. */
    private boolean pip;
    private boolean left;
    /** Android may start the screen anew when its window gets another size. */
    private static boolean windowed;
    /** Ends the sound of an app that plays only while it is open. */
    private Runnable silence = () -> {};
    private Fill fill;
    /** Keep the main thread busy for so many ms after the first picture, once or for as long as it is open. */
    private int hang;
    private boolean again;
    /** The one that someone opened last, for Ring. */
    static Screen open;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = this;
        fill = new Fill(this);
        fill.still = getIntent().getBooleanExtra("still", false);
        setContentView(fill);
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
        // As banks do, so that nobody can be led to tap through another app's window.
        findViewById(android.R.id.content).setFilterTouchesWhenObscured(intent.getBooleanExtra("shy", false));
        // As video apps do. Whether the phone still gets to rest then is a question of battery.
        if (intent.getBooleanExtra("awake", false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int usage = intent.getIntExtra("sound", 0);
        boolean pauses = intent.getBooleanExtra("pauses", false);
        if (usage != 0) getWindow().getDecorView().postDelayed(() -> {
            if (pauses && left) return;
            Runnable stop = Sound.play(getApplicationContext(), usage);
            if (pauses) silence = stop;
        }, intent.getIntExtra("soundafter", 0));
        if (intent.getBooleanExtra("dialogs", false)) flicker(new AlertDialog.Builder(this)
                .setMessage("Escape").setCancelable(false).create());
        hang = intent.getIntExtra("hang", 0);
        again = intent.getBooleanExtra("again", false);
        fill.hangs = hang > 0;
        if (intent.getBooleanExtra("ask", false)) requestPermissions(new String[] {Manifest.permission.CAMERA}, 1);
    }

    /** As an app does that is loading. */
    private void hang() {
        if (left) return;
        log("hang");
        SystemClock.sleep(hang);
        log("unhang");
        if (again) fill.postDelayed(this::hang, 100);
    }

    /** Open and close a dialog for as long as the app lives. */
    private void flicker(Dialog dialog) {
        if (isDestroyed()) return;
        if (dialog.isShowing()) dialog.dismiss();
        else dialog.show();
        getWindow().getDecorView().postDelayed(() -> flicker(dialog), 300);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        // Nothing comes back if the dialog was interrupted.
        if (results.length > 0) log(results[0] == PackageManager.PERMISSION_GRANTED ? "granted" : "denied");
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
        size(isInMultiWindowMode());
    }

    private void size(boolean window) {
        if (window) log("windowed");
        else if (windowed) log("unwindowed");
        windowed = window;
    }

    @Override
    public void onMultiWindowModeChanged(boolean entered, Configuration configuration) {
        super.onMultiWindowModeChanged(entered, configuration);
        size(entered);
    }

    @Override
    protected void onPause() {
        super.onPause();
        log("pause");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (open == this) open = null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        left = false;
        if (hang > 0) fill.drawn = this::hang;
    }

    @Override
    protected void onStop() {
        super.onStop();
        left = true;
        silence.run();
        silence = () -> {};
        log("stop");
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        log(focused ? "focus" : "unfocus");
    }

    private void log(String event) {
        Fill.log(this, event);
    }
}
