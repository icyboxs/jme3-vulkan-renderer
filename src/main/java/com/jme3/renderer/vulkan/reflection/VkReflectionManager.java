package com.jme3.renderer.vulkan.reflection;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.shader.ShaderArtifact;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * S2-T3/S2-T4: 反射结果缓存 + 命中统计回调
 *
 * 说明： - 主路径请使用 reflect(ShaderArtifact vert, ShaderArtifact frag)，会走真实 SPIR-V
 * 反射。 - reflect(int vertHash, int fragHash) 仅为兼容旧调用，返回固定 fallback 结果。
 */
public final class VkReflectionManager {

    private static final Logger LOGGER = Logger.getLogger(VkReflectionManager.class.getName());

    private final SpirvReflector reflector = new SpirvReflector();

    public interface StatsSink {

        void onHit();

        void onMiss();
    }

    private StatsSink statsSink;

    private final Map<VkReflectionCacheKey, VkReflectionResult> cache = new HashMap<>();

    private long hitCount = 0;
    private long missCount = 0;

    public VkReflectionManager() {
    }

    public void setStatsSink(StatsSink statsSink) {
        this.statsSink = statsSink;
    }

    public long getHitCount() {
        return hitCount;
    }

    public long getMissCount() {
        return missCount;
    }

    public int cacheSize() {
        return cache.size();
    }

    public void clear() {
        cache.clear();
        hitCount = 0;
        missCount = 0;
    }

    /**
     * 主路径：真实反射（SpirvReflector）。
     */
    public VkReflectionResult reflect(ShaderArtifact vert, ShaderArtifact frag) {
        return reflect(vert, null, null, null, frag);
    }

    /**
     * 五阶段图形反射（Vertex / TessellationControl / TessellationEvaluation /
     * Geometry / Fragment）。
     */
    public VkReflectionResult reflect(ShaderArtifact vert, ShaderArtifact tesc,
            ShaderArtifact tese, ShaderArtifact geom, ShaderArtifact frag) {
        int vHash = (vert != null) ? vert.sourceHash : 0;
        int tcHash = (tesc != null) ? tesc.sourceHash : 0;
        int teHash = (tese != null) ? tese.sourceHash : 0;
        int gHash = (geom != null) ? geom.sourceHash : 0;
        int fHash = (frag != null) ? frag.sourceHash : 0;

        VkReflectionCacheKey key = new VkReflectionCacheKey(vHash, tcHash, teHash,
                gHash, fHash, 0);

        VkReflectionResult cached = cache.get(key);
        if (cached != null) {
            onCacheHit(key, false);
            return cached;
        }

        onCacheMiss(key, false);

        VkReflectionResult r = reflector.reflect(
                vert != null ? vert.spirv : null,
                tesc != null ? tesc.spirv : null,
                tese != null ? tese.spirv : null,
                geom != null ? geom.spirv : null,
                frag != null ? frag.spirv : null,
                vHash, tcHash, teHash, gHash, fHash
        );

        cache.put(key, r);
        return r;
    }

    // ---------------- internal ----------------
    private void onCacheHit(VkReflectionCacheKey key, boolean verboseLog) {
        hitCount++;
        if (statsSink != null) {
            statsSink.onHit();
        }
        if (verboseLog) {
            LOGGER.info("[Reflect] cache HIT key=" + key);
        }
    }

    private void onCacheMiss(VkReflectionCacheKey key, boolean verboseLog) {
        missCount++;
        if (statsSink != null) {
            statsSink.onMiss();
        }
        if (verboseLog) {
            LOGGER.info("[Reflect] cache MISS key=" + key);
        }
    }

    private static void logReflectionResult(VkReflectionResult r) {
        for (VkReflectionResult.DescriptorBinding b : r.descriptorBindings) {
            LOGGER.info("[Reflect][SetBinding] set=" + b.set
                    + " binding=" + b.binding
                    + " type=" + b.type
                    + " stageFlags=" + b.stageFlags
                    + " name=" + b.name);
        }
        for (VkReflectionResult.UboMember m : r.uboMembers) {
            LOGGER.info("[Reflect][UBO] block=" + m.blockName
                    + " member=" + m.memberName
                    + " offset=" + m.offset
                    + " size=" + m.size);
        }
        for (VkPushConstantRangeInfo pc : r.pushConstantRanges) {
            LOGGER.info("[Reflect][PushConst] offset=" + pc.offset
                    + " size=" + pc.size
                    + " stageFlags=" + pc.stageFlags);
        }
    }



    public VkReflectionResult reflectCompute(com.jme3.renderer.vulkan.shader.ShaderArtifact comp) {
        int cHash = (comp != null) ? comp.sourceHash : 0;
        VkReflectionCacheKey key = new VkReflectionCacheKey(0, 0, cHash);

        VkReflectionResult cached = cache.get(key);
        if (cached != null) {
            onCacheHit(key, false);
            return cached;
        }
        onCacheMiss(key, false);

        VkReflectionResult r = reflector.reflectCompute(comp != null ? comp.spirv : null, cHash);
        cache.put(key, r);
        return r;
    }

    public VkReflectionResult reflectVertexOnly(com.jme3.renderer.vulkan.shader.ShaderArtifact vert) {
        int vHash = (vert != null) ? vert.sourceHash : 0;
        VkReflectionCacheKey key = new VkReflectionCacheKey(vHash, 0);

        VkReflectionResult cached = cache.get(key);
        if (cached != null) {
            onCacheHit(key, false);
            return cached;
        }
        onCacheMiss(key, false);

        VkReflectionResult r = reflector.reflectVertexOnly(vert != null ? vert.spirv : null, vHash);
        cache.put(key, r);
        return r;
    }
}
