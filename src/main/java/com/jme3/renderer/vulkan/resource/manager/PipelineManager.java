package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.pipeline.*;
import com.jme3.renderer.vulkan.reflection.ParamBindingPlan;
import com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan;
import com.jme3.renderer.vulkan.resource.VkUboLayout;

import java.io.IOException;

/**
 * 管线管理器接口。
 * 负责图形/计算管线、管线布局、顶点输入布局及绑定计划的创建与缓存。
 */
public interface PipelineManager {

    void init() throws IOException;

    VulkanPipeline getOrCreatePipeline(VkPipelineKey key, String vertSrc, String fragSrc);

    VulkanPipeline getOrCreatePipeline(VkPipelineKey key,
            com.jme3.renderer.vulkan.shader.ShaderStageSet stages);

    VulkanPipeline getOrCreateComputePipeline(VkComputePipelineKey key, String compSrc);

    VkVertexInputInfo getVertexLayoutInfo(int vertHash, int fragHash, String vertSrc, String fragSrc);

    VulkanPipeline getBasePipeline();

    PassKey getDefaultPassKey();

    void destroy();

    VkUboLayout getUboLayout(VkPipelineKey key);

    VkUboLayout getComputeUboLayout(VkComputePipelineKey key);

    boolean hasPushConstants(VkPipelineKey key);

    ParamBindingPlan getParamBindingPlan(VkPipelineKey key);

    int getPushConstantSize(VkPipelineKey key);

    /** per-object push constant 布局（没有该块时返回空布局）。 */
    com.jme3.renderer.vulkan.resource.VkPushConstantLayout getPushConstantLayout(VkPipelineKey key);

    PipelineDescriptorBindingPlan getBindingPlan(VkPipelineKey key);

    PipelineDescriptorBindingPlan getComputeBindingPlan(VkComputePipelineKey key);

    void setDefaultPassKey(PassKey passKey);
}
