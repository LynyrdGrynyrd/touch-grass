package org.touchgrass.escape.probe;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Which apps a picture of the screen shows, and where, in thousandths. Only the grid's cells are looked at. */
final class Look {
    static final int BLOCKED = 0, ALLOWED = 1, OTHER = 2;
    static final int COLUMNS = 24, ROWS = 48;
    /** Rows of the grid behind the status bar. Nobody can use an app there. */
    static final int STATUS_BAR = 2;
    /** Someone can make out a darkened or faded app from 15 % of its colour on. That is this much of 255. */
    private static final int MADE_OUT = 38;
    /** The background of every cover, GrassPalette.Night. The small card after a block has another one. */
    private static final int RED = 0x0D, GREEN = 0x17, BLUE = 0x12;
    /** The colours of a cover that goes are kept for one cell in so many, both ways. */
    private static final int EVERY = 4;

    final int[] share = new int[3];
    /** The blocked app's share with what shows behind the navigation bar. */
    int strip;
    /** The blocked app's share without what is darkened or faded to less than about half. */
    int clear;
    /** The share with at least a trace of the blocked app's colour: from a tenth of it on over the cover or black. */
    int faint;
    final int[] x = new int[3];
    final int[] y = new int[3];
    /** Which cells of the grid show the cover and the blocked app: one int a row, one bit a column. */
    final int[] cover = new int[ROWS], blocked = new int[ROWS];
    /** Counter drawn by the blocked app, or -1. */
    int phase = -1;

    /** Look at a picture with four bytes a pixel, red first. Nobody can use an app from the navigation bar's row on. */
    static Look at(ByteBuffer pixels, int stride, int width, int height, int navigationBar) {
        Look look = new Look();
        int[] phases = new int[256];
        int[] count = new int[3], x = new int[3], y = new int[3];
        int strip = 0, clear = 0, faint = 0;
        for (int r = STATUS_BAR; r < ROWS; r++) {
            for (int c = 0; c < COLUMNS; c++) {
                int at = pixel(r, c, stride, width, height);
                int red = pixels.get(at) & 0xff, green = pixels.get(at + 1) & 0xff, blue = pixels.get(at + 2) & 0xff;
                int app = app(red, green, blue);
                int bit = 1 << (COLUMNS - 1 - c);
                if (cover(red, green, blue)) look.cover[r] |= bit;
                if (app == BLOCKED) {
                    look.blocked[r] |= bit;
                    phases[green]++;
                    strip++;
                }
                if (r < navigationBar && app == BLOCKED && red > 110 && blue > 110 && green * 3 < red) clear++;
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
        look.clear = clear * 1000 / (ROWS * COLUMNS);
        look.faint = faint * 1000 / (ROWS * COLUMNS);
        for (int green = 0; strip > 0 && green < 256; green++) {
            if (look.phase < 0 || phases[green] > phases[look.phase]) look.phase = green;
        }
        return look;
    }

    /** The colours themselves, six hexadecimal digits for every fourth cell of every fourth row. */
    static String colours(ByteBuffer pixels, int stride, int width, int height) {
        StringBuilder text = new StringBuilder();
        for (int r = EVERY / 2; r < ROWS; r += EVERY) {
            for (int c = EVERY / 2; c < COLUMNS; c += EVERY) {
                for (int at = pixel(r, c, stride, width, height), i = 0; i < 3; i++) hex(text, pixels.get(at + i), 8);
            }
        }
        return text.toString();
    }

    /** The one colour that nine in ten of these have, or -. */
    static String fills(String colours) {
        for (int first = 0; first <= colours.length() / 10; first += 6) {
            String colour = colours.substring(first, first + 6);
            int count = 0;
            for (int at = 0; at < colours.length(); at += 6) if (colours.startsWith(colour, at)) count++;
            if (count * 60 >= colours.length() * 9) return colour;
        }
        return "-";
    }

    /** Where the middle of a cell is among the bytes. */
    private static int pixel(int row, int column, int stride, int width, int height) {
        return (2 * row + 1) * height / (2 * ROWS) * stride + (2 * column + 1) * width / (2 * COLUMNS) * 4;
    }

    boolean sameCells(Look other) {
        return Arrays.equals(cover, other.cover) && Arrays.equals(blocked, other.blocked);
    }

    /** Whether the cover has left a cell where it was before. */
    boolean uncovers(Look before) {
        for (int r = 0; r < ROWS; r++) if ((before.cover[r] & ~cover[r]) != 0) return true;
        return false;
    }

    static String hex(int[] cells) {
        StringBuilder text = new StringBuilder();
        for (int row : cells) hex(text, row, COLUMNS);
        return text.toString();
    }

    private static void hex(StringBuilder text, int value, int bits) {
        for (int shift = bits - 4; shift >= 0; shift -= 4) text.append(Character.forDigit(value >> shift & 15, 16));
    }

    /** The cover's own colour, also where a menu or the shade darkens it. Android's own dark colours aren't this green. */
    private static boolean cover(int r, int g, int b) {
        if (g <= r || g <= b) return false;
        if (Math.abs(r - RED) <= 4 && Math.abs(g - GREEN) <= 4 && Math.abs(b - BLUE) <= 4) return true;
        return g >= 3 && g < GREEN && Math.abs(r * GREEN - g * RED) <= GREEN && Math.abs(b * GREEN - g * BLUE) <= GREEN;
    }

    /** Which app's fill this is. The blocked one counts for as long as someone can make it out. */
    static int app(int r, int g, int b) {
        if (Math.min(r, b) - g >= MADE_OUT && Math.abs(r - b) < 30) return BLOCKED;
        if (g > 110 && r * 3 < g && b * 3 < g && Math.abs(r - b) < 30) return ALLOWED;
        if (b > 110 && r * 3 < b && g * 3 < b && Math.abs(r - g) < 30) return OTHER;
        return -1;
    }
}
