package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.texture.Texture;
import java.util.Objects;

public final class VkSamplerKey {
    public final int magFilter;
    public final int minFilter;
    public final int wrapS;
    public final int wrapT;
    public final int wrapR;
    public final int aniso;
    public final int compareMode;
    /** 纹理的 mip 层数（用于 maxLod）。 */
    public final int mipLevels;
    private final int cachedHash;

    VkSamplerKey(Texture tex, int defaultAniso, int mipLevels) {
        Texture.MagFilter mag = tex != null ? tex.getMagFilter() : Texture.MagFilter.Bilinear;
        Texture.MinFilter min = tex != null ? tex.getMinFilter() : Texture.MinFilter.BilinearNoMipMaps;
        Texture.WrapMode ws = wrapMode(tex, Texture.WrapAxis.S);
        Texture.WrapMode wt = wrapMode(tex, Texture.WrapAxis.T);
        Texture.WrapMode wr = wrapMode(tex, Texture.WrapAxis.R);
        Texture.ShadowCompareMode compare = tex != null ? tex.getShadowCompareMode() : null;

        //如果纹理过滤等级为 0 或未设置，说明它希望使用全局默认配置
        int a = tex != null ? tex.getAnisotropicFilter() : 0;
        if (a < 1) {
            a = defaultAniso;
        }

        this.magFilter = mag != null ? mag.ordinal() : 0;
        this.minFilter = min != null ? min.ordinal() : 0;
        this.wrapS = ws != null ? ws.ordinal() : 0;
        this.wrapT = wt != null ? wt.ordinal() : 0;
        this.wrapR = wr != null ? wr.ordinal() : 0;
        this.aniso = Math.max(1, a);
        this.compareMode = compare != null ? compare.ordinal() : 0;
        this.mipLevels = Math.max(1, mipLevels);

        int h = this.magFilter;
        h = 31 * h + this.minFilter;
        h = 31 * h + this.wrapS;
        h = 31 * h + this.wrapT;
        h = 31 * h + this.wrapR;
        h = 31 * h + this.aniso;
        h = 31 * h + this.compareMode;
        h = 31 * h + this.mipLevels;
        this.cachedHash = h;
    }

    /**
     * 计算纹理的 mip 层数：优先使用已上传的 mip 链，否则按尺寸推导完整链。
     */
    static int mipLevels(Texture tex) {
        if (tex == null || tex.getImage() == null) {
            return 1;
        }
        int[] sizes = tex.getImage().getMipMapSizes();
        if (sizes != null && sizes.length > 0) {
            return sizes.length;
        }
        Texture.MinFilter min = tex.getMinFilter();
        if (min == null || !min.usesMipMapLevels()) {
            return 1;
        }
        return com.jme3.renderer.vulkan.resource.VkFormats.fullMipLevels(
                tex.getImage().getWidth(), tex.getImage().getHeight(),
                tex.getImage().getDepth());
    }

    /**
     * 安全读取纹理的 wrap 模式。
     *
     * <p>jME 3.10 的 {@code Texture2D}/{@code TextureCubeMap} 只实现 S/T 轴，
     * 调用 {@code getWrap(WrapAxis.R)} 会抛 {@code IllegalArgumentException}。
     * 这里对不支持 R 轴的纹理回退为 {@code EdgeClamp}（R 轴对它们无意义）。</p>
     */
    static Texture.WrapMode wrapMode(Texture tex, Texture.WrapAxis axis) {
        if (tex == null) {
            return Texture.WrapMode.EdgeClamp;
        }
        if (axis == Texture.WrapAxis.R && !supportsWrapR(tex)) {
            return Texture.WrapMode.EdgeClamp;
        }
        try {
            Texture.WrapMode mode = tex.getWrap(axis);
            return mode != null ? mode : Texture.WrapMode.EdgeClamp;
        } catch (IllegalArgumentException ignored) {
            return Texture.WrapMode.EdgeClamp;
        }
    }

    private static boolean supportsWrapR(Texture tex) {
        Texture.Type type = tex.getType();
        return type == Texture.Type.ThreeDimensional
                || type == Texture.Type.TwoDimensionalArray;
    }

    @Override public boolean equals(Object o){
        if (this == o) return true;
        if (!(o instanceof VkSamplerKey)) return false;
        VkSamplerKey k = (VkSamplerKey)o;
        return magFilter==k.magFilter && minFilter==k.minFilter && wrapS==k.wrapS && wrapT==k.wrapT
                && wrapR==k.wrapR && aniso==k.aniso && compareMode==k.compareMode
                && mipLevels==k.mipLevels;
    }

    @Override public int hashCode(){
        return cachedHash;
    }
}
