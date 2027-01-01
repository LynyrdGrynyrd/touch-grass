package org.touchgrass.escape.probe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.ByteBuffer;

public class LookTest {
    private static final int WIDTH = 180, HEIGHT = 380, BAR = 45;
    private static final int[] APP = {255, 20, 255}, COVER = {0x0D, 0x17, 0x12}, BLACK = {0, 0, 0};
    /** All cells between the two bars. */
    private static final int WHOLE = (BAR - Look.STATUS_BAR) * 1000 / Look.ROWS;

    /** This much of the one colour over the other, in per cent, as a fade, a menu or the shade mixes them. */
    private static int[] mixed(int[] over, int percent, int[] under) {
        int[] color = new int[3];
        for (int i = 0; i < 3; i++) color[i] = Math.round((over[i] * percent + under[i] * (100 - percent)) / 100f);
        return color;
    }

    private static ByteBuffer screen(int[] color) {
        ByteBuffer pixels = ByteBuffer.allocate(WIDTH * HEIGHT * 4);
        while (pixels.hasRemaining()) {
            for (int part : color) pixels.put((byte) part);
            pixels.put((byte) 255);
        }
        return pixels;
    }

    private static Look look(int[] color) {
        return Look.at(screen(color), WIDTH * 4, WIDTH, HEIGHT, BAR);
    }

    private static void sees(int blocked, int clear, int[] color) {
        Look look = look(color);
        assertEquals(blocked, look.share[Look.BLOCKED]);
        assertEquals(clear, look.clear);
    }

    private static boolean covers(int[] color) {
        return look(color).cover[10] == (1 << Look.COLUMNS) - 1;
    }

    @Test
    public void aClearAppCountsBothWays() {
        sees(WHOLE, WHOLE, APP);
        assertEquals(20, look(APP).phase);
    }

    @Test
    public void aDarkenedAppCountsUntilNobodyCanMakeItOut() {
        sees(WHOLE, 0, mixed(APP, 40, BLACK));  // Behind a menu.
        sees(WHOLE, 0, mixed(APP, 17, BLACK));
        sees(0, 0, mixed(APP, 15, BLACK));
    }

    @Test
    public void aFadedAppCountsUnderACoverToo() {
        sees(WHOLE, 0, mixed(COVER, 60, APP));
        sees(WHOLE, 0, mixed(COVER, 80, APP));
        sees(0, 0, mixed(COVER, 86, APP));
    }

    @Test
    public void whatAndroidShowsIsNoApp() {
        for (int[] color : new int[][] {BLACK, {255, 255, 255}, {30, 30, 30}, {211, 47, 47}, {24, 128, 56},
                {60, 40, 70}, {0x67, 0x50, 0xA4}, {0xE8, 0xDE, 0xF8}}) sees(0, 0, color);
        assertEquals(WHOLE, look(new int[] {20, 255, 20}).share[Look.ALLOWED]);
    }

    @Test
    public void aDarkenedCoverIsStillACover() {
        assertTrue(covers(COVER));
        for (int percent : new int[] {80, 60, 40, 20}) assertTrue("" + percent, covers(mixed(COVER, percent, BLACK)));
        for (int[] color : new int[][] {BLACK, {5, 5, 5}, {18, 18, 18}, {27, 30, 27}, {20, 255, 20}, mixed(COVER, 90, APP)}) {
            assertFalse(covers(color));
        }
    }

    @Test
    public void theColoursOfACoverThatGoesAreKept() {
        ByteBuffer pixels = screen(COVER);
        String colours = Look.colours(pixels, WIDTH * 4, WIDTH, HEIGHT);
        assertEquals(6 * 12 * 6, colours.length());
        assertTrue(colours.startsWith("0d17120d1712"));
        assertTrue(look(APP).uncovers(look(COVER)));
        assertFalse(look(COVER).uncovers(look(APP)));
        int[] row = new int[Look.ROWS];
        row[2] = 1 << Look.COLUMNS - 1;
        assertEquals("000000000000800000", Look.hex(row).substring(0, 18));
    }
}
