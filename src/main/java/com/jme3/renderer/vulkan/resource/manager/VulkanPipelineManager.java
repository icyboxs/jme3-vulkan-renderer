package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.renderer.vulkan.resource.VkPushConstantLayout;
import com.jme3.renderer.vulkan.descriptor.PipelineLayoutFactory;
import com.jme3.renderer.vulkan.descriptor.BindingPlanBuilder;

import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.pipeline.*;
import com.jme3.renderer.vulkan.reflection.*;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats;
import com.jme3.renderer.vulkan.shader.ShaderArtifact;
import com.jme3.renderer.vulkan.shader.VulkanShaders;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.*;

public final class VulkanPipelineManager implements PipelineManager {

    private static final Logger LOGGER = Logger.getLogger(VulkanPipelineManager.class.getName());

    private final Map<VkPipelineKey, Integer> pipelinePushConstantSize = new HashMap<>();
    private final Map<VkPipelineKey, Boolean> pipelineHasPushConstants = new HashMap<>();
    private final Map<VkPipelineKey, ParamBindingPlan> pipelineParamPlanCache = new HashMap<>();
    private final Map<VkPipelineKey, PipelineDescriptorBindingPlan> pipelineBindingPlanCache = new HashMap<>();

    private final Map<VkComputePipelineKey, VulkanPipeline> computePipelineCache = new HashMap<>();
    private final Map<VkComputePipelineKey, PipelineDescriptorBindingPlan> computeBindingPlanCache = new HashMap<>();
    private final Map<VkComputePipelineKey, VkUboLayout> computeUboLayoutCache = new HashMap<>();

    private final VkContext vk;
    private final VulkanShaders shaders;
    private PassKey defaultPassKey;
    private final VulkanRuntimeStats stats;

    private VulkanPipeline basePipeline;
    private final Map<VkPipelineKey, VulkanPipeline> pipelineCache = new HashMap<>();
    private final Map<VkPipelineKey, VkUboLayout> pipelineUboLayoutCache = new HashMap<>();
    private final Map<VkPipelineKey, VkPushConstantLayout> pipelinePushConstantLayoutCache = new HashMap<>();

    private final VkReflectionManager reflectionManager;
    private final PipelineLayoutFactory layoutFactory;
    private final VertexLayoutResolver vertexResolver;

    public VulkanPipelineManager(VkContext vk, VulkanShaders shaders, PassKey defaultPassKey, VulkanRuntimeStats stats) {
        this.vk = vk;
        this.shaders = shaders;
        this.defaultPassKey = defaultPassKey;
        this.stats = stats;
        this.reflectionManager = new VkReflectionManager();
        this.reflectionManager.setStatsSink(new VkReflectionManager.StatsSink() {
            @Override
            public void onHit() {
                stats.reflectionHit++;
                stats.frameReflectionHit++;
            }

            @Override
            public void onMiss() {
                stats.reflectionMiss++;
                stats.frameReflectionMiss++;
            }
        });
        this.layoutFactory = new PipelineLayoutFactory(vk);
        this.vertexResolver = new VertexLayoutResolver();
    }

    public void init() throws IOException {
        if (basePipeline != null) {
            return;
        }

        VkPipelineKey baseKey = new VkPipelineKey(
                new VkShaderKey(0, 0, new VkVariantKey(false, false, false)),
                defaultPassKey, VK_CULL_MODE_NONE, true, true, VK_COMPARE_OP_LESS_OR_EQUAL,
                true, false, 0f, 0f, com.jme3.scene.Mesh.Mode.Triangles,
                com.jme3.material.RenderState.BlendMode.Off,
                com.jme3.material.RenderState.BlendFunc.Src_Alpha,
                com.jme3.material.RenderState.BlendFunc.One_Minus_Src_Alpha,
                com.jme3.material.RenderState.BlendFunc.One,
                com.jme3.material.RenderState.BlendFunc.One_Minus_Src_Alpha,
                com.jme3.material.RenderState.BlendEquation.Add,
                com.jme3.material.RenderState.BlendEquationAlpha.InheritColor,
                0L, 0L, new int[0], new int[0], false
        );
        pipelinePushConstantSize.put(baseKey, 0);

        long[] baseSetLayouts = layoutFactory.buildSetLayoutsForSignature(
                VkPipelineLayoutSignature.empty());

        basePipeline = new VulkanPipeline(vk, shaders, baseSetLayouts, baseKey, 0L,
                (com.jme3.renderer.vulkan.shader.ShaderStageSet) null, 0);
        basePipeline.init();
        pipelineCache.put(baseKey, basePipeline);

        layoutFactory.cacheLayout(VkPipelineLayoutSignature.empty(), basePipeline.getPipelineLayout());

        pipelineUboLayoutCache.put(baseKey, VkUboLayout.empty());
        pipelineHasPushConstants.put(baseKey, false);
    }

    public VulkanPipeline getOrCreatePipeline(VkPipelineKey key, String vertSrc, String fragSrc) {
        return getOrCreatePipeline(key, new com.jme3.renderer.vulkan.shader.ShaderStageSet(
                vertSrc, null, null, null, fragSrc,
                vertSrc != null ? vertSrc.hashCode() : 0, 0, 0, 0,
                fragSrc != null ? fragSrc.hashCode() : 0));
    }

    public VulkanPipeline getOrCreatePipeline(VkPipelineKey key,
            com.jme3.renderer.vulkan.shader.ShaderStageSet stages) {
        VulkanPipeline p = pipelineCache.get(key);
        if (p != null) {
            stats.pipelineCacheHit++;
            return p;
        }

        try {
            ShaderArtifact vertArt = stages.vert != null
                    ? shaders.getOrCreateArtifactFromRawGlsl(stages.vert,
                            VK_SHADER_STAGE_VERTEX_BIT, "pm-vert")
                    : null;
            ShaderArtifact tescArt = stages.tesc != null
                    ? shaders.getOrCreateArtifactFromRawGlsl(stages.tesc,
                            VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT, "pm-tesc")
                    : null;
            ShaderArtifact teseArt = stages.tese != null
                    ? shaders.getOrCreateArtifactFromRawGlsl(stages.tese,
                            VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT, "pm-tese")
                    : null;
            ShaderArtifact geomArt = stages.geom != null
                    ? shaders.getOrCreateArtifactFromRawGlsl(stages.geom,
                            VK_SHADER_STAGE_GEOMETRY_BIT, "pm-geom")
                    : null;
            ShaderArtifact fragArt = stages.frag != null
                    ? shaders.getOrCreateArtifactFromRawGlsl(stages.frag,
                            VK_SHADER_STAGE_FRAGMENT_BIT, "pm-frag")
                    : null;

            VkReflectionResult rr = reflectionManager.reflect(vertArt, tescArt, teseArt, geomArt, fragArt);

            int pcSize = 0;
            int pcStageFlags = 0;
            if (rr != null && rr.pushConstantRanges != null) {
                for (VkPushConstantRangeInfo pc : rr.pushConstantRanges) {
                    if (pc != null && pc.size >= pcSize) {
                        pcSize = pc.size;
                        pcStageFlags = pc.stageFlags;
                    }
                }
            }

            PipelineDescriptorBindingPlan bindingPlan = BindingPlanBuilder.buildPipelineBindingPlan(rr);
            pipelineBindingPlanCache.put(key, bindingPlan);

            pipelinePushConstantSize.put(key, pcSize);
            pipelineParamPlanCache.put(key, BindingPlanBuilder.buildParamBindingPlan(rr));
            pipelineUboLayoutCache.put(key, VkUboLayout.fromReflection(rr));
            pipelinePushConstantLayoutCache.put(key, VkPushConstantLayout.fromReflection(rr));

            VkPipelineLayoutSignature sig = VkPipelineLayoutSignature.fromReflection(rr);
            pipelineHasPushConstants.put(key,
                    (sig != null && sig.pushConstants != null && !sig.pushConstants.isEmpty()));

            long[] setLayouts = layoutFactory.buildSetLayoutsForSignature(sig);

            long chosenLayout = layoutFactory.getCachedLayout(sig);
            if (chosenLayout == 0L) {
                stats.layoutMiss++;
                stats.frameLayoutMiss++;
                chosenLayout = layoutFactory.createPipelineLayoutWithPushConstants(sig, setLayouts);
                layoutFactory.cacheLayout(sig, chosenLayout);
            } else {
                stats.layoutHit++;
                stats.frameLayoutHit++;
            }

            VulkanPipeline np = new VulkanPipeline(
                    vk, shaders, setLayouts, key, chosenLayout, stages, pcStageFlags
            );
            long createStart = System.nanoTime();
            np.init();
            stats.pipelineCreate++;
            stats.pipelineCreateNanos += System.nanoTime() - createStart;
            pipelineCache.put(key, np);

            return np;

        } catch (IOException e) {
            throw new RuntimeException("Failed to create pipeline for key", e);
        }
    }

    public VulkanPipeline getOrCreateComputePipeline(VkComputePipelineKey key, String compSrc) {
        VulkanPipeline p = computePipelineCache.get(key);
        if (p != null) {
            stats.pipelineCacheHit++;
            return p;
        }

        try {
            ShaderArtifact compArt = shaders.getOrCreateArtifactFromRawGlsl(compSrc,
                    VK_SHADER_STAGE_COMPUTE_BIT, "pm-comp");
            VkReflectionResult rr = reflectionManager.reflectCompute(compArt);

            PipelineDescriptorBindingPlan bindingPlan = BindingPlanBuilder.buildPipelineBindingPlan(rr);
            computeBindingPlanCache.put(key, bindingPlan);
            computeUboLayoutCache.put(key, VkUboLayout.fromReflection(rr));

            VkPipelineLayoutSignature sig = VkPipelineLayoutSignature.fromReflection(rr);
            long[] setLayouts = layoutFactory.buildSetLayoutsForSignature(sig);

            long chosenLayout = layoutFactory.getCachedLayout(sig);
            if (chosenLayout == 0L) {
                chosenLayout = layoutFactory.createPipelineLayoutWithPushConstants(sig, setLayouts);
                layoutFactory.cacheLayout(sig, chosenLayout);
            }

            VulkanPipeline np = new VulkanPipeline(vk, shaders, setLayouts, chosenLayout, compSrc);
            long createStart = System.nanoTime();
            np.initCompute();
            stats.pipelineCreate++;
            stats.pipelineCreateNanos += System.nanoTime() - createStart;
            computePipelineCache.put(key, np);

            return np;
        } catch (IOException e) {
            throw new RuntimeException("Failed to create compute pipeline", e);
        }
    }

    public VkVertexInputInfo getVertexLayoutInfo(int vertHash, int fragHash,
            String vertSrc, String fragSrc) {
        VkVertexInputInfo cached = vertexResolver.getCached(vertHash, fragHash);
        if (cached != null) {
            return cached;
        }

        try {
            ShaderArtifact vertArt = shaders.getOrCreateArtifactFromRawGlsl(vertSrc,
                    VK_SHADER_STAGE_VERTEX_BIT, "vl-vert");
            VkReflectionResult rr = reflectionManager.reflectVertexOnly(vertArt);

            VkVertexInputInfo info = VertexLayoutResolver.buildVertexInputInfo(rr);
            vertexResolver.cache(vertHash, fragHash, info);
            return info;
        } catch (Exception e) {
            LOGGER.warning("Failed to get vertex layout info: " + e.getMessage());
            return VkVertexInputInfo.empty();
        }
    }

    public VulkanPipeline getBasePipeline() {
        return basePipeline;
    }

    public PassKey getDefaultPassKey() {
        return defaultPassKey;
    }

    public void destroy() {
        for (VulkanPipeline p : pipelineCache.values()) {
            if (p != null) {
                p.destroy(false);
            }
        }
        pipelineCache.clear();

        for (VulkanPipeline p : computePipelineCache.values()) {
            if (p != null) {
                p.destroy(false);
            }
        }
        computePipelineCache.clear();

        layoutFactory.destroy();
        basePipeline = null;

        pipelineUboLayoutCache.clear();
        pipelineHasPushConstants.clear();
        pipelineParamPlanCache.clear();
        pipelinePushConstantSize.clear();
        pipelineBindingPlanCache.clear();

        computeBindingPlanCache.clear();
        computeUboLayoutCache.clear();
        vertexResolver.clear();
    }

    public VkUboLayout getUboLayout(VkPipelineKey key) {
        VkUboLayout l = pipelineUboLayoutCache.get(key);
        return (l != null) ? l : VkUboLayout.empty();
    }

    public VkUboLayout getComputeUboLayout(VkComputePipelineKey key) {
        return computeUboLayoutCache.getOrDefault(key, VkUboLayout.empty());
    }

    public boolean hasPushConstants(VkPipelineKey key) {
        return key != null && pipelineHasPushConstants.getOrDefault(key, false);
    }

    public ParamBindingPlan getParamBindingPlan(VkPipelineKey key) {
        return pipelineParamPlanCache.getOrDefault(key, new ParamBindingPlan());
    }

    public int getPushConstantSize(VkPipelineKey key) {
        return pipelinePushConstantSize.getOrDefault(key, 0);
    }

    /** per-object push constant 布局；没有该块时返回 {@link VkPushConstantLayout#EMPTY}。 */
    public VkPushConstantLayout getPushConstantLayout(VkPipelineKey key) {
        VkPushConstantLayout l = pipelinePushConstantLayoutCache.get(key);
        return (l != null) ? l : VkPushConstantLayout.EMPTY;
    }

    public PipelineDescriptorBindingPlan getBindingPlan(VkPipelineKey key) {
        PipelineDescriptorBindingPlan p = pipelineBindingPlanCache.get(key);
        return (p != null) ? p : PipelineDescriptorBindingPlan.empty();
    }

    public PipelineDescriptorBindingPlan getComputeBindingPlan(VkComputePipelineKey key) {
        PipelineDescriptorBindingPlan p = computeBindingPlanCache.get(key);
        return (p != null) ? p : PipelineDescriptorBindingPlan.empty();
    }

    public void setDefaultPassKey(PassKey passKey) {
        this.defaultPassKey = passKey;
    }
}
