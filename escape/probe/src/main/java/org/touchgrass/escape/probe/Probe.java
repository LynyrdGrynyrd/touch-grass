package org.touchgrass.escape.probe;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.app.WallpaperManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Base64;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Records every frame the screen shows and taps it while a script of steps runs, then writes the
 * timeline to files/timeline.txt and a sheet of frames to files/sheet.jpg. The step "activities"
 * also writes files/activities.txt.
 *
 * Arguments: ms (length), taps ("x,y|x,y" in percent, tapped in turn; "aim" follows the blocked app
 * to wherever it last showed), script (Base64, one step a line), and after with afterms: a second
 * script that starts when the first one's time is up. Times are
 * SystemClock.elapsedRealtime. With "plain" it only makes the wallpaper black. Lines in the timeline:
 *   B row,height                                      the grid's first row behind the navigation bar, and how
 *                                                     high Android says that the bar is, in pixels
 *   F stamp,arrival,run,blocked,phase,allowed,other,strip,faint
 *                                                     a frame, with each app's share in thousandths, the
 *                                                     blocked app's with what shows behind the navigation bar,
 *                                                     and how much has at least a trace of its colour
 *   M stamp,cover,blocked                             from this frame on, which cells of the grid show Touch
 *                                                     Grass's cover and the blocked app: a bit each, row by
 *                                                     row from the top left, in hexadecimal. The rows behind
 *                                                     the navigation bar are included
 *   S before,after,blocked                            a screenshot, to check the frames against
 *   T before,took,x,y                                 a tap sent, and where in thousandths
 *   X time step                                       a step of the script started
 *   A time,running                                    whether the named service runs, 1 or 0
 *   N time,shows                                      whether the window to close is there, 1 or 0
 *   Q time,took                                       a question to a service, which only the main thread
 *                                                     of its app answers, and how long that took
 *   P time,usage...                                   which kinds of sound Android is playing from now on, by
 *                                                     the usage that their apps gave
 *   W time,share                                      how much of the screen, in thousandths, windows of
 *                                                     the watched app cover that take touches
 */
public final class Probe extends Instrumentation {
    private static final int BLOCKED = 0, ALLOWED = 1, OTHER = 2;
    /** The background of every cover, GrassPalette.Night. The small card after a block has another one. */
    private static final int COVER = Color.rgb(0x0D, 0x17, 0x12);
    private static final int COLUMNS = 24, ROWS = 48;
    /** Rows of the grid behind the status bar. Nobody can use an app there. */
    private static final int STATUS_BAR = 2;
    private static final int FRAME_WIDTH = 180;
    /** Frames that can wait in the queue. The run count of a frame shows how close it came to that. */
    private static final int QUEUE = 12;
    /** When a recording ends nothing else on the phone is called with this, so logcat can also be ended by it. */
    private static final String OUR_LOG = "TGEscape:I";
    private static final int TILE_WIDTH = 90, TILES_ACROSS = 14, MAX_TILES = 112;
    /** Least share of the screen, in thousandths, that counts as an app showing. */
    private static final int SHOWING = 20;
    private static final Pattern FRAME = Pattern.compile("[fF]rame=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    private Bundle arguments;
    private UiAutomation ui;
    private int width, height;
    /** The first row of the grid behind the navigation bar. Nobody can use an app from there on. */
    private int navigationBar;
    /** When the script last came to its mark. */
    private volatile long marked, loggedAt;
    /** When the first script has to stop, and when everything does. */
    private volatile long end, finish;
    private volatile String points;
    private PrintWriter timeline;

    /** Which apps a picture of the screen shows, and where, in thousandths. */
    private static final class Look {
        final int[] share = new int[3];
        /** The blocked app's share with what shows behind the navigation bar. */
        int strip;
        /** The share with at least a trace of the blocked app's colour: from a tenth of it on over the cover or black. */
        int faint;
        final int[] x = new int[3];
        final int[] y = new int[3];
        /** Which cells of the grid show the cover and the blocked app: one int a row, one bit a column. */
        final int[] cover = new int[ROWS], blocked = new int[ROWS];
        /** Counter drawn by the blocked app, or -1. */
        int phase = -1;

        boolean sameCells(Look other) {
            return Arrays.equals(cover, other.cover) && Arrays.equals(blocked, other.blocked);
        }
    }

    private volatile Look latest = new Look();
    private volatile boolean tapping = true;
    private volatile long blockedGoneAt;
    /** Where the blocked app last showed, in thousandths. */
    private volatile int aimX = -1, aimY;
    private volatile String failure;
    /** Reads what the apps log as they do. */
    private volatile Thread log;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments;
        start();
    }

    @Override
    public void onStart() {
        try (PrintWriter out = new PrintWriter(new File(getTargetContext().getFilesDir(), "timeline.txt"))) {
            timeline = out;
            if (arguments.containsKey("read")) read();
            else if (arguments.containsKey("plain")) blacken();
            else watch();
        } catch (Exception e) {
            failure = trace(e);
        }
        Bundle result = new Bundle();
        result.putString("tg_result", failure == null ? "ok" : failure);
        finish(Activity.RESULT_OK, result);
    }

    private synchronized void write(String line) {
        timeline.println(line);
    }

    /** Some versions come with a pink wallpaper, which a faint trace of the blocked app can't be told from. */
    private void blacken() throws Exception {
        Bitmap black = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        black.eraseColor(Color.BLACK);
        WallpaperManager.getInstance(getTargetContext()).setBitmap(black);
    }

    private void watch() throws Exception {
        if (Build.VERSION.SDK_INT >= 31) {
            // Screenshots, touches and shell only: the probe is no accessibility service itself. Without
            // the second flag Android would stop all the others, the blocker's included, while it runs.
            ui = getUiAutomation(UiAutomation.FLAG_DONT_USE_ACCESSIBILITY
                    | UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        } else {
            // Below that the probe is an accessibility service itself. Ask for no events, so
            // apps don't produce more of them than they would for a user.
            ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = ui.getServiceInfo();
            info.eventTypes = 0;
            ui.setServiceInfo(info);
        }
        // From API 34 the shell identity is what allows recording. Before that it gets in the way: Android
        // would look for the recording grant on the shell instead of on the probe.
        if (Build.VERSION.SDK_INT >= 34) ui.adoptShellPermissionIdentity();

        long length = Long.parseLong(arguments.getString("ms"));
        long after = Long.parseLong(arguments.getString("afterms", "0"));
        points = arguments.getString("taps", "");
        Bitmap first = ui.takeScreenshot();
        width = first.getWidth();
        height = first.getHeight();
        int bar = navigationBarHeight();
        while (navigationBar < ROWS && (2 * navigationBar + 1) * height < 2 * ROWS * (height - bar)) navigationBar++;
        write("B " + navigationBar + ',' + bar);

        ImageReader reader = ImageReader.newInstance(
                FRAME_WIDTH, FRAME_WIDTH * height / width, PixelFormat.RGBA_8888, QUEUE);
        VirtualDisplay mirror = mirror(reader);
        if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT < 34) ui.adoptShellPermissionIdentity();
        try {
            end = SystemClock.elapsedRealtime() + length;
            finish = end + after;
            blockedGoneAt = SystemClock.elapsedRealtime();
            Thread tapper = started("tapper", this::taps);
            Thread actor = started("actor", () -> {
                act(script("script"));
                if (after == 0) return;
                until(length, () -> false);
                end = finish;
                act(script("after"));
            });
            Thread checker = started("checker", this::screenshots);
            frames(reader);
            tapper.join(5_000);
            actor.join(5_000);
            checker.join(5_000);
        } finally {
            if (log != null) {
                // logcat never ends by itself, and on Android 12 and older am instrument waits for it.
                shell("pkill -f " + OUR_LOG);
                log.join(5_000);
            }
            mirror.release();
            reader.close();
        }
    }

    /**
     * What every window says and where, a line each, for the rig to find a button by its name. Only this way of
     * starting reads the screen, and the rig never does it while it times something.
     */
    private void read() throws Exception {
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
        // Android hands out the windows only some time after being asked for them.
        for (int i = 0; i < 30 && ui.getWindows().isEmpty(); i++) SystemClock.sleep(100);
        int number = 0;
        for (AccessibilityWindowInfo window : ui.getWindows()) read(number++, window.getRoot());
    }

    private void read(int window, AccessibilityNodeInfo node) {
        if (node == null || !node.isVisibleToUser()) return;
        Rect at = new Rect();
        node.getBoundsInScreen(at);
        write(window + "\t" + at.left + '\t' + at.top + '\t' + at.right + '\t' + at.bottom + '\t'
                + (node.isClickable() ? 1 : 0) + '\t' + line(node.getViewIdResourceName()) + '\t' + line(node.getText())
                + '\t' + line(node.getContentDescription()));
        for (int i = 0; i < node.getChildCount(); i++) read(window, node.getChild(i));
    }

    private static String line(CharSequence text) {
        return text == null ? "" : text.toString().replaceAll("\\s+", " ");
    }

    /** Ask Android about the blocker while the app that it should have blocked is still open. */
    private void evidence() throws Exception {
        try (PrintWriter out = new PrintWriter(new File(getTargetContext().getFilesDir(), "evidence.txt"))) {
            out.println("Asked at " + SystemClock.elapsedRealtime());
            for (String command : script("evidence").split("\n")) {
                out.println("\n$ " + command);
                out.println(shell(command));
                out.flush();
            }
        }
    }

    /** The buttons' bar, or the low strip that gestures leave. */
    private int navigationBarHeight() throws Exception {
        if (Build.VERSION.SDK_INT >= 30) {
            return getContext().getSystemService(WindowManager.class).getMaximumWindowMetrics().getWindowInsets()
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
        }
        return height - window("NavigationBar").top;
    }

    private String script(String name) {
        return new String(Base64.decode(arguments.getString(name, ""), Base64.DEFAULT), StandardCharsets.UTF_8);
    }

    private interface Work {
        void run() throws Exception;
    }

    private Thread started(String name, Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                failure = trace(e);
            }
        }, name);
        thread.start();
        return thread;
    }

    private static String trace(Exception e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    // ---- Frames

    /** A small copy of the screen that SurfaceFlinger redraws for each frame it shows. */
    private VirtualDisplay mirror(ImageReader reader) throws Exception {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR;
        if (Build.VERSION.SDK_INT >= 34) {
            return getContext().getSystemService(DisplayManager.class).createVirtualDisplay(
                    "escape", reader.getWidth(), reader.getHeight(), 160, reader.getSurface(), flags);
        }
        // The shell identity can't record there. Take the way a screen recorder app does.
        // The shell opens it, because an app in the background may not from API 29.
        shell("am start -n " + getContext().getPackageName() + "/.Consent");
        Intent grant = Consent.GRANTS.poll(10, TimeUnit.SECONDS);
        if (grant == null) throw new IllegalStateException("No screen recording grant");
        MediaProjection projection = getContext().getSystemService(MediaProjectionManager.class)
                .getMediaProjection(Activity.RESULT_OK, grant);
        VirtualDisplay display = projection.createVirtualDisplay(
                "escape", reader.getWidth(), reader.getHeight(), 160, flags, reader.getSurface(), null, null);
        // The consent screen has closed itself. Let what was below it come back.
        SystemClock.sleep(1_500);
        return display;
    }

    private void frames(ImageReader reader) throws Exception {
        int tileHeight = TILE_WIDTH * height / width + 14;
        Bitmap sheet = Bitmap.createBitmap(TILE_WIDTH * TILES_ACROSS,
                tileHeight * (MAX_TILES / TILES_ACROSS), Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(sheet);
        Paint paint = new Paint();
        paint.setColor(Color.WHITE);
        paint.setTextSize(11);
        long start = SystemClock.elapsedRealtime(), length = finish - start;
        // Image stamps use the monotonic clock. The device never sleeps here, so the two move together.
        long offset = SystemClock.elapsedRealtimeNanos() - System.nanoTime();
        Bitmap picture = null;
        long nextTile = 0;
        int tiles = 0, run = 0;
        boolean showed = false, asked = arguments.getString("evidence") == null;
        long opened = 0, focusEnds = Long.parseLong(arguments.getString("focusends", "" + Long.MAX_VALUE));
        Look previous = null;
        while (SystemClock.elapsedRealtime() < finish) {
            Image image = reader.acquireNextImage();
            if (image == null) {
                run = 0;
                SystemClock.sleep(3);
                continue;
            }
            run++;
            long arrival = SystemClock.elapsedRealtime();
            long stamp = (image.getTimestamp() + offset) / 1_000_000;
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer pixels = plane.getBuffer();
            Look look = look(pixels, plane.getRowStride(), image.getWidth(), image.getHeight());
            boolean shows = look.share[BLOCKED] >= SHOWING;
            if (shows) {
                blockedGoneAt = Long.MAX_VALUE;
                aimX = look.x[BLOCKED];
                aimY = look.y[BLOCKED];
            } else if (blockedGoneAt == Long.MAX_VALUE) {
                blockedGoneAt = stamp;
            }
            if (shows && !showed) opened = stamp;
            if (shows && !asked && stamp - opened >= 4_000 && stamp < focusEnds) {
                asked = true;
                started("evidence", this::evidence);
            }
            if (previous == null || !look.sameCells(previous)) {
                write("M " + stamp + ',' + hex(look.cover) + ',' + hex(look.blocked));
            }
            previous = look;
            latest = look;
            write("F " + stamp + ',' + arrival + ',' + run + ',' + look.share[BLOCKED] + ',' + look.phase
                    + ',' + look.share[ALLOWED] + ',' + look.share[OTHER] + ',' + look.strip + ',' + look.faint);
            // Every appearance and disappearance gets a tile, and so does every step of the way.
            if (tiles < MAX_TILES && (shows != showed || stamp - start >= nextTile)) {
                if (picture == null) {
                    picture = Bitmap.createBitmap(plane.getRowStride() / 4, image.getHeight(), Bitmap.Config.ARGB_8888);
                }
                pixels.rewind();
                picture.copyPixelsFromBuffer(pixels);
                int left = tiles % TILES_ACROSS * TILE_WIDTH, top = tiles / TILES_ACROSS * tileHeight;
                canvas.drawBitmap(picture, new Rect(0, 0, image.getWidth(), image.getHeight()),
                        new Rect(left, top, left + TILE_WIDTH - 2, top + tileHeight - 14), null);
                canvas.drawText(String.valueOf(stamp - start), left + 2, top + tileHeight - 3, paint);
                tiles++;
                nextTile = stamp - start + length / 56;
            }
            showed = shows;
            image.close();
        }
        try (FileOutputStream out = new FileOutputStream(new File(getTargetContext().getFilesDir(), "sheet.jpg"))) {
            sheet.compress(Bitmap.CompressFormat.JPEG, 75, out);
        }
    }

    /** An independent, slower look at the real screen. */
    private void screenshots() {
        while (SystemClock.elapsedRealtime() < finish) {
            long before = SystemClock.elapsedRealtime();
            Bitmap shot = ui.takeScreenshot();
            long after = SystemClock.elapsedRealtime();
            if (shot != null) {
                int seen = 0;
                for (int r = STATUS_BAR; r < navigationBar; r++) {
                    for (int c = 0; c < COLUMNS; c++) {
                        int color = shot.getPixel((2 * c + 1) * shot.getWidth() / (2 * COLUMNS),
                                (2 * r + 1) * shot.getHeight() / (2 * ROWS));
                        if (app(Color.red(color), Color.green(color), Color.blue(color)) == BLOCKED) seen++;
                    }
                }
                write("S " + before + ',' + after + ',' + seen * 1000 / (ROWS * COLUMNS));
                shot.recycle();
            }
            SystemClock.sleep(500);
        }
    }

    private Look look(ByteBuffer pixels, int stride, int width, int height) {
        Look look = new Look();
        int[] phases = new int[256];
        int[] count = new int[3], x = new int[3], y = new int[3];
        int strip = 0, faint = 0;
        for (int r = STATUS_BAR; r < ROWS; r++) {
            int row = (2 * r + 1) * height / (2 * ROWS) * stride;
            for (int c = 0; c < COLUMNS; c++) {
                int at = row + (2 * c + 1) * width / (2 * COLUMNS) * 4;
                int red = pixels.get(at) & 0xff, green = pixels.get(at + 1) & 0xff, blue = pixels.get(at + 2) & 0xff;
                int app = app(red, green, blue);
                int bit = 1 << (COLUMNS - 1 - c);
                if (cover(red, green, blue)) look.cover[r] |= bit;
                if (app == BLOCKED) {
                    look.blocked[r] |= bit;
                    phases[green]++;
                    strip++;
                }
                // Red icons are no trace of it.
                if (r < navigationBar && Math.min(red, blue) - green >= 15 && red - blue < 30) faint++;
                if (app < 0 || r >= navigationBar) continue;
                count[app]++;
                x[app] += (2 * c + 1) * 1000 / (2 * COLUMNS);
                y[app] += (2 * r + 1) * 1000 / (2 * ROWS);
            }
        }
        for (int app = 0; app < 3; app++) {
            look.share[app] = count[app] * 1000 / (ROWS * COLUMNS);
            if (count[app] == 0) continue;
            look.x[app] = x[app] / count[app];
            look.y[app] = y[app] / count[app];
        }
        look.strip = strip * 1000 / (ROWS * COLUMNS);
        look.faint = faint * 1000 / (ROWS * COLUMNS);
        for (int green = 0; strip > 0 && green < 256; green++) {
            if (look.phase < 0 || phases[green] > phases[look.phase]) look.phase = green;
        }
        return look;
    }

    private static String hex(int[] cells) {
        StringBuilder text = new StringBuilder();
        for (int row : cells) {
            for (int shift = COLUMNS - 4; shift >= 0; shift -= 4) text.append(Character.forDigit(row >> shift & 15, 16));
        }
        return text.toString();
    }

    private static boolean cover(int r, int g, int b) {
        return Math.abs(r - Color.red(COVER)) <= 4 && Math.abs(g - Color.green(COVER)) <= 4
                && Math.abs(b - Color.blue(COVER)) <= 4 && g > r && g > b;
    }

    /** Which app's fill this is. A dimmed fill still counts: the app can be seen through a scrim. */
    private static int app(int r, int g, int b) {
        if (r > 110 && b > 110 && Math.abs(r - b) < 30 && g * 3 < r) return BLOCKED;
        if (g > 110 && r * 3 < g && b * 3 < g && Math.abs(r - b) < 30) return ALLOWED;
        if (b > 110 && r * 3 < b && g * 3 < b && Math.abs(r - g) < 30) return OTHER;
        return -1;
    }

    // ---- Touches

    private void taps() throws Exception {
        for (int i = 0; SystemClock.elapsedRealtime() < finish; i++) {
            long before = SystemClock.elapsedRealtime();
            String[] places = points.split("\\|");
            String place = places[i % places.length];
            if (tapping && place.equals("aim")) {
                if (aimX >= 0) tap(aimX, aimY);
            } else if (tapping && !place.isEmpty()) {
                tapPercent(place.split(","));
            }
            long rest = 40 - (SystemClock.elapsedRealtime() - before);
            if (rest > 0) SystemClock.sleep(rest);
        }
    }

    private void tapPercent(String[] place) throws Exception {
        tap(Integer.parseInt(place[0]) * 10, Integer.parseInt(place[1]) * 10);
    }

    /** x and y in thousandths of the screen. */
    private void tap(int x, int y) throws Exception {
        long before = SystemClock.elapsedRealtime();
        long down = SystemClock.uptimeMillis();
        float px = x * width / 1000f, py = y * height / 1000f;
        touch(down, MotionEvent.ACTION_DOWN, px, py);
        SystemClock.sleep(8);
        touch(down, MotionEvent.ACTION_UP, px, py);
        write("T " + before + ',' + (SystemClock.elapsedRealtime() - before) + ',' + x + ',' + y);
    }

    /** Open Recents with its button, or with a swipe up from the bottom edge that stops halfway. */
    private void recents(String way) throws Exception {
        long down = SystemClock.uptimeMillis();
        if (way.equals("button")) {
            inject(new KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_APP_SWITCH, 0));
            inject(new KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_APP_SWITCH, 0));
            return;
        }
        float x = width / 2f, y = height - 2;
        touch(down, MotionEvent.ACTION_DOWN, x, y);
        for (int i = 1; i <= 80; i++) {
            SystemClock.sleep(10);
            touch(down, MotionEvent.ACTION_MOVE, x, y - height * 0.5f * Math.min(i, 25) / 25);
        }
        touch(down, MotionEvent.ACTION_UP, x, y - height * 0.5f);
    }

    private void touch(long down, int action, float x, float y) throws ReflectiveOperationException {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inject(event);
    }

    /** From API 29 UiAutomation holds an event until window animations end, which a finger doesn't. */
    private void inject(InputEvent event) throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 29) {
            ui.injectInputEvent(event, false);
            return;
        }
        InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class)
                .invoke(getContext().getSystemService(InputManager.class), event,
                        0 /* INJECT_INPUT_EVENT_MODE_ASYNC */);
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
            write("X " + SystemClock.elapsedRealtime() + ' ' + lines[i]);
            switch (step[0]) {
                case "loop": loop = i + 1; break;
                case "mark": marked = SystemClock.elapsedRealtime(); break;
                case "opened": case "left": case "closed": break;
                case "clock": {
                    // Move the wall clock by this many ms, as a person would in Settings.
                    long to = System.currentTimeMillis() + Long.parseLong(rest);
                    shell(Build.VERSION.SDK_INT >= 31 ? "cmd alarm set-time " + to : "su 0 service call alarm 2 i64 " + to);
                    write("C " + SystemClock.elapsedRealtime() + ',' + System.currentTimeMillis());
                    break;
                }
                case "tapping": points = rest; break;
                case "service": {
                    String[] service = rest.split(" ");
                    boolean runs = Pattern.compile("ServiceRecord\\{.*" + service[1])
                            .matcher(shell("dumpsys activity services " + service[0])).find();
                    write("A " + SystemClock.elapsedRealtime() + ',' + (runs ? 1 : 0));
                    break;
                }
                case "activities":
                    // How windows are arranged, for the host to read.
                    try (PrintWriter out = new PrintWriter(
                            new File(getTargetContext().getFilesDir(), "activities.txt"))) {
                        out.print(shell("dumpsys activity activities"));
                    }
                    break;
                case "watch": watchWindows(rest.split(" ")[0], Long.parseLong(rest.split(" ")[1])); break;
                case "sh": shell(rest); break;
                case "wait": SystemClock.sleep(Long.parseLong(rest)); break;
                case "after": {
                    long left = loggedAt + Long.parseLong(rest) - SystemClock.elapsedRealtime();
                    if (left > 0) SystemClock.sleep(left);
                    break;
                }
                case "taps": tapping = rest.equals("on"); break;
                case "resumed": {
                    String[] app = rest.split(" ");
                    boolean open = app.length > 2;
                    until(Long.parseLong(app[1]), () -> resumed(app[0], open));
                    break;
                }
                case "comes": logged(rest.split(" "), "resume"); break;
                case "leaves": logged(rest.split(" "), "pause"); break;
                case "close": close(rest); break;
                case "sounds": {
                    AudioManager audio = getContext().getSystemService(AudioManager.class);
                    playing(audio.getActivePlaybackConfigurations());
                    audio.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                        @Override
                        public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> players) {
                            playing(players);
                        }
                    }, new Handler(Looper.getMainLooper()));
                    break;
                }
                case "connections": started("connections", () -> connections(rest)); break;
                case "ask":
                    started("asker", () -> {
                        long asked = SystemClock.elapsedRealtime();
                        shell("dumpsys activity service " + rest);
                        write("Q " + asked + ',' + (SystemClock.elapsedRealtime() - asked));
                    });
                    break;
                case "recents": recents(rest); break;
                case "tapat": tapPercent(rest.split(" ")); break;
                case "seen": until(Long.parseLong(rest), () -> latest.share[BLOCKED] >= SHOWING); break;
                case "gone": {
                    long quiet = Long.parseLong(rest);
                    until(Long.MAX_VALUE, () -> SystemClock.elapsedRealtime() - blockedGoneAt >= quiet);
                    break;
                }
                case "tapicon":
                    // Whatever shows the blocked app's fill now, such as its bubble.
                    if (until(5_000, () -> latest.share[BLOCKED] > 0)) {
                        Look look = latest;
                        tap(look.x[BLOCKED], look.y[BLOCKED]);
                        write("X " + SystemClock.elapsedRealtime() + " tapped " + look.x[BLOCKED] + ' ' + look.y[BLOCKED]);
                    }
                    break;
                default: throw new IllegalArgumentException(lines[i]);
            }
        }
    }

    /**
     * Whether an app resumed since the mark, by its own log. One that was open before
     * may never have paused, and then it logs nothing.
     */
    private boolean resumed(String app, boolean open) throws Exception {
        Matcher event = Pattern.compile("(?m)^" + Pattern.quote(app) + " (resume|pause) (\\d+)$")
                .matcher(shell("logcat -d -v raw -s " + OUR_LOG));
        while (event.find()) {
            if (Long.parseLong(event.group(2)) < marked) continue;
            if (event.group(1).equals("resume")) return true;
            open = false;
        }
        return open;
    }

    /** Wait for the app to log this, as it's written. Asking for the whole log takes 0.1 s each time. */
    private void logged(String[] app, String what) throws Exception {
        CountDownLatch came = new CountDownLatch(1);
        loggedAt = 0;
        ParcelFileDescriptor output = ui.executeShellCommand("logcat -v raw -T 20 -s " + OUR_LOG);
        log = started("log", () -> {
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(
                    new ParcelFileDescriptor.AutoCloseInputStream(output)))) {
                // To the end. Android 8 ends the instrumentation if nobody reads what a command still has to say.
                for (String line; (line = lines.readLine()) != null; ) {
                    String[] event = line.split(" ");
                    if (came.getCount() > 0 && event.length == 3 && event[0].equals(app[0]) && event[1].equals(what)
                            && Long.parseLong(event[2]) >= marked) {
                        loggedAt = Long.parseLong(event[2]);
                        came.countDown();
                    }
                }
            }
        });
        if (!came.await(Long.parseLong(app[1]), TimeUnit.MILLISECONDS)) loggedAt = SystemClock.elapsedRealtime();
    }

    private void playing(List<AudioPlaybackConfiguration> players) {
        StringBuilder row = new StringBuilder("P " + SystemClock.elapsedRealtime());
        for (AudioPlaybackConfiguration player : players) row.append(',').append(player.getAudioAttributes().getUsage());
        write(row.toString());
    }

    /** What Android says about each window on the screen. */
    private String[] visibleWindows() throws Exception {
        // Each window starts a line with its number. The tail after the last one is about the display.
        return shell("dumpsys window visible").split("\n  Window #");
    }

    /** Where the window with this title is, or null if there's none. */
    private Rect window(String title) throws Exception {
        for (String window : visibleWindows()) {
            Matcher frame = FRAME.matcher(window);
            // The line that starts a window ends with its title.
            if (window.split("\n", 2)[0].contains(" " + title) && frame.find()) return rect(frame);
        }
        return null;
    }

    private static Rect rect(Matcher frame) {
        return new Rect(Integer.parseInt(frame.group(1)), Integer.parseInt(frame.group(2)),
                Integer.parseInt(frame.group(3)), Integer.parseInt(frame.group(4)));
    }

    /** Close one of Android's dialogs about an app with its last button. That sits a bit above the edge. */
    private void close(String title) throws Exception {
        float density = getContext().getResources().getDisplayMetrics().density;
        Rect dialog = window(title);
        write("N " + SystemClock.elapsedRealtime() + ',' + (dialog == null ? 0 : 1));
        for (int above = 28; dialog != null && above <= 76; above += 12) {
            tap(dialog.centerX() * 1000 / width, (int) (dialog.bottom - above * density) * 1000 / height);
            SystemClock.sleep(600);
            dialog = window(title);
        }
        write("N " + SystemClock.elapsedRealtime() + ',' + (dialog == null ? 0 : 1));
    }

    /** Note every 200 ms how much of the screen an app's touchable windows cover. */
    private void watchWindows(String app, long length) throws Exception {
        long until = SystemClock.elapsedRealtime() + length;
        // Before API 28 the flags are printed as a number.
        Pattern flags = Pattern.compile(" fl=#(\\p{XDigit}+)");
        while (SystemClock.elapsedRealtime() < until) {
            long at = SystemClock.elapsedRealtime();
            Region covered = new Region();
            for (String window : visibleWindows()) {
                Matcher found = FRAME.matcher(window);
                Matcher number = flags.matcher(window);
                boolean untouchable = window.contains("NOT_TOUCHABLE") || number.find()
                        && (Long.parseLong(number.group(1), 16) & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0;
                if (!window.contains("package=" + app + " ") || untouchable || !found.find()) continue;
                covered.op(rect(found), Region.Op.UNION);
            }
            covered.op(new Rect(0, 0, width, height), Region.Op.INTERSECT);
            long area = 0;
            Rect part = new Rect();
            for (RegionIterator parts = new RegionIterator(covered); parts.next(part); ) {
                area += (long) part.width() * part.height();
            }
            write("W " + at + ',' + area * 1000 / ((long) width * height));
            SystemClock.sleep(200);
        }
    }

    /** Note when Android connects an app's accessibility service, and when it loses it. */
    private void connections(String app) {
        AccessibilityManager manager = getContext().getSystemService(AccessibilityManager.class);
        Boolean before = null;
        for (; SystemClock.elapsedRealtime() < end; SystemClock.sleep(50)) {
            boolean now = false;
            for (AccessibilityServiceInfo service : manager.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) now |= service.getId().startsWith(app + "/");
            if (before == null || now != before) write("L " + SystemClock.elapsedRealtime() + ',' + (now ? 1 : 0));
            before = now;
        }
    }

    private interface Check {
        boolean ok() throws Exception;
    }

    /** Wait for a check, for at most this long and never past the end of the run. */
    private boolean until(long most, Check check) throws Exception {
        long now = SystemClock.elapsedRealtime();
        long limit = most < end - now ? now + most : end;
        while (!check.ok()) {
            if (SystemClock.elapsedRealtime() >= limit) return false;
            SystemClock.sleep(10);
        }
        return true;
    }

    /** Waits for the command to end. */
    private String shell(String command) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            byte[] buffer = new byte[4096];
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) out.write(buffer, 0, read);
        }
        return out.toString("UTF-8");
    }
}
