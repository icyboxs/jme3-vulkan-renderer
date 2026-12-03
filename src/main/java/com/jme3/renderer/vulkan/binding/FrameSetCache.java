package com.jme3.renderer.vulkan.binding;

import java.util.HashMap;
import java.util.Map;

/**
 * 按 frameIndex 管理 descriptor set 缓存。
 * 典型用于 set1 这类 PER_FRAME 缓存资源。
 * @author icyboxs
 */
public final class FrameSetCache {

    // frameIndex -> (cacheKey -> descriptorSet)
    private final HashMap<Integer, HashMap<Long, Long>> cacheByFrame = new HashMap<>();

    public void clearAll() {
        for (Map<Long, Long> m : cacheByFrame.values()) {
            m.clear();
        }
        cacheByFrame.clear();
    }
}
