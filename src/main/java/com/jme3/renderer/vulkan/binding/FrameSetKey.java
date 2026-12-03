package com.jme3.renderer.vulkan.binding;

import java.util.Objects;

/**
 * 帧级描述符集缓存键。
 * 以 frameIndex、setLayout、pipelineHash、objectId、extraTexId 五元组
 * 唯一定位一个帧级描述符集，用于 PlanDrivenSetResolver 的按帧隔离缓存。
 */
final class FrameSetKey {

    final int frameIndex;
    final long setLayout;
    final int pipelineHash;
    final int objectId;
    final int extraTexId;
    /** 不可变 key 的哈希缓存（每 draw 每帧都会查缓存）。 */
    private final int cachedHash;

    FrameSetKey(int frameIndex, long setLayout, int pipelineHash, int objectId, int extraTexId) {
        this.frameIndex = frameIndex;
        this.setLayout = setLayout;
        this.pipelineHash = pipelineHash;
        this.objectId = objectId;
        this.extraTexId = extraTexId;

        int h = frameIndex;
        h = 31 * h + (int) (setLayout ^ (setLayout >>> 32));
        h = 31 * h + pipelineHash;
        h = 31 * h + objectId;
        h = 31 * h + extraTexId;
        this.cachedHash = h;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FrameSetKey)) return false;
        FrameSetKey k = (FrameSetKey) o;
        return frameIndex == k.frameIndex && setLayout == k.setLayout && pipelineHash == k.pipelineHash
                && objectId == k.objectId && extraTexId == k.extraTexId;
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }
}
