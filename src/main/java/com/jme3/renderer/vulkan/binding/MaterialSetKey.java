package com.jme3.renderer.vulkan.binding;

import java.util.Arrays;
import java.util.Objects;

/**
 * 材质描述符集缓存键。
 * 以 setLayout、pipelineHash、view/sampler 句柄数组四元组唯一定位一个材质描述符集，
 * 用于 PlanDrivenSetResolver 的按帧隔离材质缓存。
 */
final class MaterialSetKey {

    final long setLayout;
    final int pipelineHash;
    final long[] views;
    final long[] samplers;
    /** 不可变 key 的哈希缓存（每 draw 都会查材质描述符缓存）。 */
    private final int cachedHash;

    MaterialSetKey(long setLayout, int pipelineHash, long[] views, long[] samplers) {
        this.setLayout = setLayout;
        this.pipelineHash = pipelineHash;
        this.views = views;
        this.samplers = samplers;

        int h = (int) (setLayout ^ (setLayout >>> 32));
        h = 31 * h + pipelineHash;
        h = 31 * h + Arrays.hashCode(views);
        h = 31 * h + Arrays.hashCode(samplers);
        this.cachedHash = h;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MaterialSetKey)) return false;
        MaterialSetKey k = (MaterialSetKey) o;
        return setLayout == k.setLayout && pipelineHash == k.pipelineHash
                && Arrays.equals(views, k.views) && Arrays.equals(samplers, k.samplers);
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }
}
