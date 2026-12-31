package org.touchgrass.escape.probe;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Base64;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Watches the screen and taps it while a script of steps runs, then reports the timeline.
 *
 * Arguments: ms (length), period (least time between screenshots), taps ("x,y|x,y" in percent,
 * tapped in turn) and script (Base64, one step a line). Times are SystemClock.elapsedRealtime.
 */
public final class Probe extends Instrumentation {
    private static final int BLOCKED = 0, ALLOWED = 1, OTHER = 2;
    private static final int COLUMNS = 24, ROWS = 48;
    private static final int TILE_WIDTH = 108, TILES_ACROSS = 12, MAX_TILES = 72;
    /** Least share of the screen, in thousandths, that counts as an app showing. */
    private static final int SHOWING = 20;

    private Bundle arguments;
    private UiAutomation ui;
    private long end;

    /** What the latest screenshot showed. */
    private static final class Look {
        final int[] share = new int[3];
        final int[] x = new int[3];
        final int[] y = new int[3];
        /** Counter drawn by the blocked app, or -1. */
        int phase = -1;
        long at;
    }

    private volatile Look latest = new Look();
    private volatile boolean tapping = true;
    private volatile long blockedGoneAt;
    private volatile String failure;
    private final StringBuffer steps = new StringBuffer();
    private final StringBuffer taps = new StringBuffer();

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments;
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            result.putString("tg_samples", watch());
            result.putString("tg_steps", steps.toString());
            result.putString("tg_taps", taps.toString());
        } catch (Exception e) {
            failure = trace(e);
        }
        if (failure != null) result.putString("tg_failure", failure);
        finish(Activity.RESULT_OK, result);
    }

    private String watch() throws Exception {
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        // Ask for no events, so apps don't produce more of them than they would for a user.
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.eventTypes = 0;
        ui.setServiceInfo(info);

        long length = Long.parseLong(arguments.getString("ms"));
        long period = Long.parseLong(arguments.getString("period", "50"));
        String script = new String(Base64.decode(arguments.getString("script", ""), Base64.DEFAULT),
                StandardCharsets.UTF_8);

        Bitmap first = ui.takeScreenshot();
        int width = first.getWidth(), height = first.getHeight();
        long start = SystemClock.elapsedRealtime();
        end = start + length;
        blockedGoneAt = start;

        String points = arguments.getString("taps", "");
        Thread tapper = new Thread(() -> guarded(() -> tap(points, width, height)), "tapper");
        Thread actor = new Thread(() -> guarded(() -> act(script)), "actor");
        if (!points.isEmpty()) tapper.start();
        actor.start();

        int tileHeight = TILE_WIDTH * height / width + 14;
        Bitmap sheet = Bitmap.createBitmap(TILE_WIDTH * TILES_ACROSS,
                tileHeight * (MAX_TILES / TILES_ACROSS), Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(sheet);
        Paint paint = new Paint();
        paint.setColor(Color.WHITE);
        paint.setTextSize(11);
        long tilePeriod = Math.max(200, length / MAX_TILES);
        int tiles = 0;

        StringBuilder samples = new StringBuilder();
        while (SystemClock.elapsedRealtime() < end) {
            long before = SystemClock.elapsedRealtime();
            Bitmap shot = ui.takeScreenshot();
            long after = SystemClock.elapsedRealtime();
            if (shot == null) continue;
            Look look = look(shot);
            look.at = (before + after) / 2;
            if (look.share[BLOCKED] >= SHOWING) blockedGoneAt = Long.MAX_VALUE;
            else if (blockedGoneAt == Long.MAX_VALUE) blockedGoneAt = look.at;
            latest = look;
            samples.append(look.at).append(',').append(after - before).append(',')
                    .append(look.share[BLOCKED]).append(',').append(look.phase).append(',')
                    .append(look.share[ALLOWED]).append(',').append(look.share[OTHER]).append(';');
            if (tiles < MAX_TILES && look.at - start >= tiles * tilePeriod) {
                int left = tiles % TILES_ACROSS * TILE_WIDTH, top = tiles / TILES_ACROSS * tileHeight;
                canvas.drawBitmap(shot, null, new Rect(left, top, left + TILE_WIDTH - 2, top + tileHeight - 14), null);
                canvas.drawText(String.valueOf(look.at - start), left + 2, top + tileHeight - 3, paint);
                tiles++;
            }
            shot.recycle();
            long rest = period - (SystemClock.elapsedRealtime() - before);
            if (rest > 0) SystemClock.sleep(rest);
        }
        actor.join(5_000);
        tapper.join(5_000);
        try (FileOutputStream out = new FileOutputStream(getTargetContext().getFileStreamPath("sheet.jpg"))) {
            sheet.compress(Bitmap.CompressFormat.JPEG, 70, out);
        }
        return samples.toString();
    }

    private interface Work {
        void run() throws Exception;
    }

    private void guarded(Work work) {
        try {
            work.run();
        } catch (Exception e) {
            failure = trace(e);
        }
    }

    private static String trace(Exception e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    private static Look look(Bitmap shot) {
        Look look = new Look();
        int[] phases = new int[256];
        int[] row = new int[shot.getWidth()];
        int[] count = new int[3];
        long[] x = new long[3], y = new long[3];
        for (int r = 0; r < ROWS; r++) {
            int py = (2 * r + 1) * shot.getHeight() / (2 * ROWS);
            shot.getPixels(row, 0, shot.getWidth(), 0, py, shot.getWidth(), 1);
            for (int c = 0; c < COLUMNS; c++) {
                int px = (2 * c + 1) * shot.getWidth() / (2 * COLUMNS);
                int app = app(row[px]);
                if (app < 0) continue;
                count[app]++;
                x[app] += px;
                y[app] += py;
                if (app == BLOCKED) phases[Color.green(row[px])]++;
            }
        }
        for (int app = 0; app < 3; app++) {
            look.share[app] = count[app] * 1000 / (ROWS * COLUMNS);
            if (count[app] == 0) continue;
            look.x[app] = (int) (x[app] / count[app]);
            look.y[app] = (int) (y[app] / count[app]);
        }
        for (int green = 0; count[BLOCKED] > 0 && green < 256; green++) {
            if (look.phase < 0 || phases[green] > phases[look.phase]) look.phase = green;
        }
        return look;
    }

    /** Which app's fill this is. A dimmed fill still counts: the app can be seen through a scrim. */
    private static int app(int color) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        if (r > 110 && b > 110 && Math.abs(r - b) < 30 && g * 3 < r) return BLOCKED;
        if (g > 110 && r * 3 < g && b * 3 < g && Math.abs(r - b) < 30) return ALLOWED;
        if (b > 110 && r * 3 < b && g * 3 < b && Math.abs(r - g) < 30) return OTHER;
        return -1;
    }

    // ---- Touches

    private void tap(String points, int width, int height) throws Exception {
        String[] places = points.split("\\|");
        for (int i = 0; SystemClock.elapsedRealtime() < end; i++) {
            long before = SystemClock.elapsedRealtime();
            if (tapping) {
                String[] place = places[i % places.length].split(",");
                tap(Integer.parseInt(place[0]) * width / 100, Integer.parseInt(place[1]) * height / 100);
                taps.append(before).append(',').append(SystemClock.elapsedRealtime() - before).append(';');
            }
            long rest = 40 - (SystemClock.elapsedRealtime() - before);
            if (rest > 0) SystemClock.sleep(rest);
        }
    }

    private void tap(int x, int y) throws Exception {
        long down = SystemClock.uptimeMillis();
        inject(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0));
        SystemClock.sleep(8);
        inject(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
    }

    private Method injectNow;

    /** From API 30 the public call waits for window animations to end, which a finger doesn't. */
    private void inject(MotionEvent event) throws ReflectiveOperationException {
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (android.os.Build.VERSION.SDK_INT < 30) {
            ui.injectInputEvent(event, false);
            return;
        }
        if (injectNow == null) {
            injectNow = UiAutomation.class.getMethod(
                    "injectInputEvent", InputEvent.class, boolean.class, boolean.class);
        }
        try {
            injectNow.invoke(ui, event, false, false);
        } catch (InvocationTargetException e) {
            // The dispatcher refuses touches while the display is off or changing.
            if (!(e.getCause() instanceof RuntimeException)) throw e;
        }
    }

    // ---- Script

    private void act(String script) throws Exception {
        String[] lines = script.split("\n");
        int loop = -1;
        for (int i = 0; SystemClock.elapsedRealtime() < end; i++) {
            if (i >= lines.length) {
                if (loop < 0) return;
                i = loop;
            }
            String[] step = lines[i].split(" ", 2);
            String rest = step.length > 1 ? step[1] : "";
            if (!step[0].isEmpty()) {
                steps.append(SystemClock.elapsedRealtime()).append(' ').append(lines[i]).append('\n');
            }
            switch (step[0]) {
                case "": break;
                case "loop": loop = i + 1; break;
                case "mark": break;
                case "sh": shell(rest); break;
                case "wait": SystemClock.sleep(Long.parseLong(rest)); break;
                case "taps": tapping = rest.equals("on"); break;
                case "gone": {
                    long quiet = Long.parseLong(rest);
                    while (SystemClock.elapsedRealtime() < end
                            && SystemClock.elapsedRealtime() - blockedGoneAt < quiet) SystemClock.sleep(20);
                    break;
                }
                case "seen": {
                    long until = SystemClock.elapsedRealtime() + Long.parseLong(rest);
                    while (SystemClock.elapsedRealtime() < Math.min(until, end)
                            && latest.share[BLOCKED] < SHOWING) SystemClock.sleep(20);
                    break;
                }
                case "tapcolor": {
                    // The middle of whatever shows the blocked app's fill, such as its icon.
                    long until = SystemClock.elapsedRealtime() + 5_000;
                    while (SystemClock.elapsedRealtime() < Math.min(until, end)
                            && latest.share[BLOCKED] == 0) SystemClock.sleep(20);
                    Look look = latest;
                    if (look.share[BLOCKED] > 0) tap(look.x[BLOCKED], look.y[BLOCKED]);
                    steps.append(SystemClock.elapsedRealtime()).append(" tapped ")
                            .append(look.x[BLOCKED]).append(' ').append(look.y[BLOCKED]).append('\n');
                    break;
                }
                default: throw new IllegalArgumentException(lines[i]);
            }
        }
    }

    private void shell(String command) throws Exception {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            byte[] buffer = new byte[4096];
            while (in.read(buffer) >= 0) { /* Wait for the command to end. */ }
        }
    }
}
