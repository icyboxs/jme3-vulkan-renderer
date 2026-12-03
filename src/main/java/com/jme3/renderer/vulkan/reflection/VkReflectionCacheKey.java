package com.jme3.renderer.vulkan.reflection;

import java.util.Objects;

public final class VkReflectionCacheKey {
    public final int vertSpvHash;
    public final int tescSpvHash;
    public final int teseSpvHash;
    public final int geomSpvHash;
    public final int fragSpvHash;
    public final int compSpvHash;

    public VkReflectionCacheKey(int vertSpvHash, int tescSpvHash, int teseSpvHash,
            int geomSpvHash, int fragSpvHash, int compSpvHash) {
        this.vertSpvHash = vertSpvHash;
        this.tescSpvHash = tescSpvHash;
        this.teseSpvHash = teseSpvHash;
        this.geomSpvHash = geomSpvHash;
        this.fragSpvHash = fragSpvHash;
        this.compSpvHash = compSpvHash;
    }

    public VkReflectionCacheKey(int vertSpvHash, int fragSpvHash, int compSpvHash) {
        this(vertSpvHash, 0, 0, 0, fragSpvHash, compSpvHash);
    }

    public VkReflectionCacheKey(int vertSpvHash, int fragSpvHash) {
        this(vertSpvHash, 0, 0, 0, fragSpvHash, 0);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VkReflectionCacheKey)) return false;
        VkReflectionCacheKey that = (VkReflectionCacheKey) o;
        return vertSpvHash == that.vertSpvHash
                && tescSpvHash == that.tescSpvHash
                && teseSpvHash == that.teseSpvHash
                && geomSpvHash == that.geomSpvHash
                && fragSpvHash == that.fragSpvHash
                && compSpvHash == that.compSpvHash;
    }

    @Override
    public int hashCode() {
        return Objects.hash(vertSpvHash, tescSpvHash, teseSpvHash,
                geomSpvHash, fragSpvHash, compSpvHash);
    }

    @Override
    public String toString() {
        return "VkReflectionCacheKey{vert=" + vertSpvHash
                + ", tesc=" + tescSpvHash + ", tese=" + teseSpvHash
                + ", geom=" + geomSpvHash + ", frag=" + fragSpvHash
                + ", comp=" + compSpvHash + '}';
    }
}
