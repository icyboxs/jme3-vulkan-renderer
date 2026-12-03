package com.jme3.renderer.vulkan.pipeline;

import java.util.Arrays;

/**
 * PassKey：Dynamic Rendering 的 RenderPass 等价物。
 *
 * <p>记录一个渲染 Pass 的附件布局：颜色附件数量与各自的 {@code VkFormat}、
 * 深度格式、采样数。MRT（多个颜色附件）要求每个附件格式独立，
 * 因此这里保存数组而不是单一格式。</p>
 */
public final class PassKey {

    public final int colorCount;
    /** 每个颜色附件的 VkFormat；长度等于 {@link #colorCount}。 */
    public final int[] colorFormats;
    public final int depthFormat; // VkFormat or VK_FORMAT_UNDEFINED
    public final int samples;     // VkSampleCountFlagBits

    /** 不可变对象的哈希缓存：每 draw 会被多张 Map 复用，避免重复计算。 */
    private final int cachedHash;

    /** 所有颜色附件同格式的便捷构造。 */
    public PassKey(int colorCount, int colorFormat, int depthFormat, int samples) {
        this(repeat(colorFormat, colorCount), depthFormat, samples);
    }

    public PassKey(int[] colorFormats, int depthFormat, int samples) {
        this.colorFormats = colorFormats != null ? colorFormats.clone() : new int[0];
        this.colorCount = this.colorFormats.length;
        this.depthFormat = depthFormat;
        this.samples = samples;

        int h = colorCount;
        h = 31 * h + depthFormat;
        h = 31 * h + samples;
        h = 31 * h + Arrays.hashCode(this.colorFormats);
        this.cachedHash = h;
    }

    public int getColorFormat(int index) {
        if (index < 0 || index >= colorFormats.length) {
            return 0;
        }
        return colorFormats[index];
    }

    private static int[] repeat(int value, int count) {
        if (count <= 0) {
            return new int[0];
        }
        int[] result = new int[count];
        Arrays.fill(result, value);
        return result;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PassKey)) return false;
        PassKey passKey = (PassKey) o;
        return colorCount == passKey.colorCount
                && Arrays.equals(colorFormats, passKey.colorFormats)
                && depthFormat == passKey.depthFormat
                && samples == passKey.samples;
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }

    @Override
    public String toString() {
        return "PassKey{colorCount=" + colorCount
                + ", colorFormats=" + Arrays.toString(colorFormats)
                + ", depthFormat=" + depthFormat
                + ", samples=" + samples
                + '}';
    }
}
