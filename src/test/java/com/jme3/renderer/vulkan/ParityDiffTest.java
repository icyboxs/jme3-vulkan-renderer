package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ParityDiff} 的 CPU 单测（phase1 §6.2，进常规 CI）。
 */
class ParityDiffTest {

    private static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    @Test
    void identicalArraysReportZeroDiff() {
        int[] a = new int[16];
        for (int i = 0; i < a.length; i++) {
            a[i] = argb(255, i, i * 3 & 0xFF, i * 7 & 0xFF);
        }
        int[] b = a.clone();
        ParityDiff.Result r = ParityDiff.compare(a, b, 4, 4);
        assertTrue(r.identical());
        assertEquals(0, r.maxAbsError);
        assertEquals(-1, r.minX);
        assertEquals("[parity] OK diff=0 pixels=16", r.describe());
    }

    @Test
    void singlePixelDiffLocatesBoundsAndChannels() {
        int[] a = new int[100];
        int[] b = new int[100];
        for (int i = 0; i < 100; i++) {
            a[i] = argb(255, 10, 20, 30);
            b[i] = a[i];
        }
        // (x=7, y=3) 处只改 green + 5；(x=2, y=9) 处只改 alpha - 200。
        b[3 * 10 + 7] = argb(255, 10, 25, 30);
        b[9 * 10 + 2] = argb(55, 10, 20, 30);

        ParityDiff.Result r = ParityDiff.compare(a, b, 10, 10);
        assertEquals(2, r.diffPixels);
        assertEquals(200, r.maxAbsError);
        assertEquals(200, r.channelMaxError[0], "alpha 通道差 255-55");
        assertEquals(5, r.channelMaxError[2], "green 通道差");
        assertEquals(0, r.channelMaxError[1]);
        assertEquals(0, r.channelMaxError[3]);
        assertEquals(2, r.minX);
        assertEquals(3, r.minY);
        assertEquals(7, r.maxX);
        assertEquals(9, r.maxY);
    }

    @Test
    void anyNonZeroDiffIsNotIdentical_noTolerance() {
        int[] a = {argb(255, 0, 0, 0), argb(255, 255, 255, 255)};
        int[] b = {argb(255, 1, 0, 0), argb(255, 255, 255, 255)};
        ParityDiff.Result r = ParityDiff.compare(a, b, 2, 1);
        // 阈值固定 0：哪怕 1/255 也算 DIFF，阶段 2 禁止改成"容差内一致"。
        assertEquals(1, r.diffPixels);
        assertTrue(!r.identical());
    }

    @Test
    void shortBufferRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ParityDiff.compare(new int[3], new int[4], 2, 2));
    }

    @Test
    void rgba8ConversionMatchesArgbLayout() {
        // 2x1：RGBA bytes = (1,2,3,4), (250,251,252,253)
        ByteBuffer buf = ByteBuffer.allocate(8);
        for (int v : new int[]{1, 2, 3, 4, 250, 251, 252, 253}) {
            buf.put((byte) v);
        }
        buf.flip();
        int[] argb = ParityDiff.argbFromRgba8(buf, 2, 1);
        assertArrayEquals(new int[]{argb(4, 1, 2, 3), argb(253, 250, 251, 252)}, argb);
    }
}
