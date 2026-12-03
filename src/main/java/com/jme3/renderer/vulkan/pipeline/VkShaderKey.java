package com.jme3.renderer.vulkan.pipeline;

import java.util.Objects;

public final class VkShaderKey {

    public final int vertHash;
    public final int tescHash;
    public final int teseHash;
    public final int geomHash;
    public final int fragHash;

    /** Vulkan 后端额外的变体开关（决定 adapter 注入的 defines） */
    public final VkVariantKey variant;

    public VkShaderKey(int vertHash, int fragHash, VkVariantKey variant) {
        this(vertHash, 0, 0, 0, fragHash, variant);
    }

    public VkShaderKey(int vertHash, int tescHash, int teseHash, int geomHash,
            int fragHash, VkVariantKey variant) {
        this.vertHash = vertHash;
        this.tescHash = tescHash;
        this.teseHash = teseHash;
        this.geomHash = geomHash;
        this.fragHash = fragHash;
        this.variant = variant;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VkShaderKey)) return false;
        VkShaderKey that = (VkShaderKey) o;
        return vertHash == that.vertHash
                && tescHash == that.tescHash
                && teseHash == that.teseHash
                && geomHash == that.geomHash
                && fragHash == that.fragHash
                && Objects.equals(variant, that.variant);
    }

    @Override
    public int hashCode() {
        return Objects.hash(vertHash, tescHash, teseHash, geomHash, fragHash, variant);
    }

    @Override
    public String toString() {
        return "VkShaderKey{vertHash=" + vertHash
                + ", tescHash=" + tescHash + ", teseHash=" + teseHash
                + ", geomHash=" + geomHash + ", fragHash=" + fragHash
                + ", variant=" + variant + '}';
    }
}
