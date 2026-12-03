package com.jme3.renderer.vulkan;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

/**
 * C4（phase1 §6.2）：逐像素 parity 比较工具（纯 CPU）。
 *
 * <p><b>阈值固定为 0，不提供容差。</b>理由：回读内容是<b>显示域</b>（swapchain sRGB
 * 编码后）的 RGBA8 像素。同一硬件、同一帧、静态场景下，任何非零差异都对应渲染管线的
 * 真实行为差异（绑定/布局/上传/混合出错），而不是浮点噪音——浮点差异只会出现在回读
 * 之前的线性域，编码成 8 bit 显示域后要么为 0、要么已经是肉眼可见级别的错误。
 * "容差内一致"会把串材质、错 mip、错布局这类 bug 伪装成浮点误差，阶段 2 的一切 A/B
 * 都以本类的 {@code diff == 0} 为唯一放行标准。</p>
 *
 * <p>像素数组约定：行主序 {@code y * width + x}，int 为 ARGB（{@code 0xAARRGGBB}）；
 * 与 {@code BufferedImage.getRGB} 一致。数组本身允许来自不同来源（PNG 解码 /
 * {@link #argbFromRgba8} 回读转换），只要两侧用同一转换即可。</p>
 */
public final class ParityDiff {

    /** 比较结果：最大通道差、差异像素数与差异包围盒。 */
    public static final class Result {
        public final int width;
        public final int height;
        /** 所有通道 |a-b| 的最大值；0 表示完全一致。 */
        public final int maxAbsError;
        /** 任一通道不同的像素数。 */
        public final int diffPixels;
        /** 差异包围盒（闭区间）；{@link #diffPixels} == 0 时为 {-1,-1,-1,-1}。 */
        public final int minX;
        public final int minY;
        public final int maxX;
        public final int maxY;
        /** 每个通道各自的最大差：[alpha, red, green, blue]。 */
        public final int[] channelMaxError;

        Result(int width, int height, int maxAbsError, int diffPixels,
                int minX, int minY, int maxX, int maxY, int[] channelMaxError) {
            this.width = width;
            this.height = height;
            this.maxAbsError = maxAbsError;
            this.diffPixels = diffPixels;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.channelMaxError = channelMaxError;
        }

        public boolean identical() {
            return diffPixels == 0;
        }

        /** 单行摘要，供 CI 日志 grep。 */
        public String describe() {
            if (identical()) {
                return "[parity] OK diff=0 pixels=" + (width * height);
            }
            return "[parity] DIFF pixels=" + diffPixels + "/" + (width * height)
                    + " maxAbsError=" + maxAbsError
                    + " channel(a,r,g,b)=(" + channelMaxError[0] + "," + channelMaxError[1]
                    + "," + channelMaxError[2] + "," + channelMaxError[3] + ")"
                    + " bounds=[" + minX + "," + minY + " .. " + maxX + "," + maxY + "]";
        }

        @Override
        public String toString() {
            return describe();
        }
    }

    private ParityDiff() {
    }

    /**
     * 逐像素逐通道比较两组 ARGB 像素。
     *
     * @throws IllegalArgumentException 数组长度不足 {@code width * height}
     */
    public static Result compare(int[] a, int[] b, int width, int height) {
        int need = width * height;
        if (a == null || b == null || a.length < need || b.length < need) {
            throw new IllegalArgumentException("parity buffers too small: a="
                    + (a == null ? -1 : a.length) + " b=" + (b == null ? -1 : b.length)
                    + " need=" + need);
        }
        int maxAbs = 0;
        int diff = 0;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = -1, maxY = -1;
        int[] ch = new int[4];
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int pa = a[row + x];
                int pb = b[row + x];
                if (pa == pb) {
                    continue;
                }
                diff++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                int da = Math.abs(((pa >>> 24) & 0xFF) - ((pb >>> 24) & 0xFF));
                int dr = Math.abs(((pa >>> 16) & 0xFF) - ((pb >>> 16) & 0xFF));
                int dg = Math.abs(((pa >>> 8) & 0xFF) - ((pb >>> 8) & 0xFF));
                int db = Math.abs((pa & 0xFF) - (pb & 0xFF));
                if (da > ch[0]) ch[0] = da;
                if (dr > ch[1]) ch[1] = dr;
                if (dg > ch[2]) ch[2] = dg;
                if (db > ch[3]) ch[3] = db;
                int m = da;
                if (dr > m) m = dr;
                if (dg > m) m = dg;
                if (db > m) m = db;
                if (m > maxAbs) maxAbs = m;
            }
        }
        if (diff == 0) {
            minX = minY = -1;
            maxX = maxY = -1;
        }
        return new Result(width, height, maxAbs, diff, minX, minY, maxX, maxY, ch);
    }

    /**
     * RGBA8 {@link ByteBuffer}（GPU 回读缓冲，position 起读）→ ARGB int[]。
     *
     * <p>行序保持后端回读原样（parity 的 record/compare 两侧走同一转换，行序只要自洽；
     * PNG 写出也走同一数组，比较语义不受影响）。</p>
     */
    public static int[] argbFromRgba8(ByteBuffer rgba, int width, int height) {
        int[] out = new int[width * height];
        int pos = rgba.position();
        for (int i = 0; i < out.length; i++) {
            int r = rgba.get(pos + i * 4) & 0xFF;
            int g = rgba.get(pos + i * 4 + 1) & 0xFF;
            int b = rgba.get(pos + i * 4 + 2) & 0xFF;
            int al = rgba.get(pos + i * 4 + 3) & 0xFF;
            out[i] = (al << 24) | (r << 16) | (g << 8) | b;
        }
        return out;
    }

    /** ARGB int[]（行主序）→ 可直接写 PNG 的 {@link BufferedImage}。 */
    public static BufferedImage toImage(int[] argb, int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, width, height, argb, 0, width);
        return img;
    }

    /** PNG 像素（BufferedImage 的 ARGB 行主序）→ 比较用 int[]。 */
    public static int[] fromImage(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] out = new int[w * h];
        img.getRGB(0, 0, w, h, out, 0, w);
        return out;
    }
}
