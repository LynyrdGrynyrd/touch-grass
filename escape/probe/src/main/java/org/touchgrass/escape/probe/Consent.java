package org.touchgrass.escape.probe;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/** Collects the screen recording grant. The rig allows the PROJECT_MEDIA app-op, so no dialog shows. */
public final class Consent extends Activity {
    static final BlockingQueue<Intent> GRANTS = new ArrayBlockingQueue<>(1);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), 1);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result == RESULT_OK) GRANTS.add(data);
        finish();
    }
}
