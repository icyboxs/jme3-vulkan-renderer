package com.jme3.renderer.vulkan;

import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;

import java.util.EnumMap;
import java.util.EnumSet;

/**
 * Vulkan 后端对外声明的能力集合。
 *
 * <p>独立成类以便在无 GPU 环境下做单元测试（{@code VKRenderer.initialize()} 需要真实设备）。</p>
 *
 * <p>GLSL 语言能力覆盖 jME3 标准材质实际使用的全部版本：</p>
 * <ul>
 *   <li>{@code Unshaded}/{@code Lighting} 声明 {@code GLSL310 GLSL300 GLSL150 GLSL100}；</li>
 *   <li>{@code PBRLighting} 声明 {@code GLSL300 GLSL150 GLSL110}；</li>
 *   <li>{@code Sky} 声明 {@code GLSL300 GLSL150 GLSL100}。</li>
 * </ul>
 * 这些语言标签只影响 TechniqueDef 的选择，实际源码统一由
 * {@link com.jme3.renderer.vulkan.shader.VulkanShaderAdapter} 转换为 Vulkan GLSL 450。
 *
 * <p>数值型 {@link Limits} 全部来自 {@link VulkanDeviceLimits}（即设备的
 * {@code VkPhysicalDeviceLimits}），不再写死在源码里。少数 jME 语义与 Vulkan
 * 不完全等价的项做了一次换算或夹逼，理由见各处注释。</p>
 */
public final class VulkanCaps {

    /**
     * 声明的采样数上限。离屏 MSAA 路径（多重采样附件 + vkCmdResolveImage）在
     * 4x/8x 上验证过；设备能力更高时也只声明到这个数，避免承诺未验证的路径。
     */
    private static final int MAX_VALIDATED_SAMPLES = 8;

    /**
     * jME 的 {@code *TextureUnits}/{@code *Blocks} 是 OpenGL 语义的"绑定数量"，
     * Vulkan 的 {@code maxPerStageDescriptor*} 常见值是 1048576（等于不限制）。
     * 这里夹逼到 32，避免把"无限制"当成真实上界暴露给材质系统。
     */
    private static final int MAX_MEANINGFUL_DESCRIPTORS = 32;

    /** UBO 字节数换算成 vec4 数量的合理区间。 */
    private static final int MIN_UNIFORM_VECTORS = 256;
    private static final int MAX_UNIFORM_VECTORS = 16384;

    private VulkanCaps() {
    }

    /**
     * 保守声明（无设备信息时使用，例如离线单测）。
     *
     * @param caps   目标能力集合
     * @param limits 目标限制表
     */
    public static void populate(EnumSet<Caps> caps, EnumMap<Limits, Integer> limits) {
        populate(caps, limits, VulkanDeviceLimits.conservativeDefaults());
    }

    /**
     * 按真实设备能力声明。
     *
     * @param caps   目标能力集合
     * @param limits 目标限制表
     * @param device 设备能力快照
     */
    public static void populate(EnumSet<Caps> caps, EnumMap<Limits, Integer> limits,
            VulkanDeviceLimits device) {
        populate(caps, limits, device, 1);
    }

    /**
     * 按真实设备能力声明，并带上主窗口 MSAA 采样数（1 = 未启用）。
     *
     * @param caps            目标能力集合
     * @param limits          目标限制表
     * @param device          设备能力快照
     * @param mainSampleCount 主窗口实际使用的采样数；&gt; 1 时声明 {@link Caps#Multisample}
     */
    public static void populate(EnumSet<Caps> caps, EnumMap<Limits, Integer> limits,
            VulkanDeviceLimits device, int mainSampleCount) {
        if (device == null) {
            device = VulkanDeviceLimits.conservativeDefaults();
        }
        caps.clear();
        limits.clear();

        safeAdd(caps, Caps.GLSL100);
        safeAdd(caps, Caps.GLSL110);
        safeAdd(caps, Caps.GLSL120);
        safeAdd(caps, Caps.GLSL130);
        safeAdd(caps, Caps.GLSL140);
        safeAdd(caps, Caps.GLSL150);
        safeAdd(caps, Caps.GLSL300);
        safeAdd(caps, Caps.GLSL310);
        safeAdd(caps, Caps.GLSL330);
        safeAdd(caps, Caps.GLSL400);
        safeAdd(caps, Caps.GLSL410);
        safeAdd(caps, Caps.GLSL420);
        safeAdd(caps, Caps.GLSL430);
        safeAdd(caps, Caps.GLSL440);
        safeAdd(caps, Caps.GLSL450);

        if (device.tessellationShader) {
            safeAdd(caps, Caps.TesselationShader);
        }
        if (device.geometryShader) {
            safeAdd(caps, Caps.GeometryShader);
        }

        safeAdd(caps, Caps.VertexBufferArray);
        safeAdd(caps, Caps.MeshInstancing);
        safeAdd(caps, Caps.FrameBuffer);
        safeAdd(caps, Caps.FrameBufferMRT);
        safeAdd(caps, Caps.FrameBufferBlit);
        safeAdd(caps, Caps.NonPowerOfTwoTextures);
        safeAdd(caps, Caps.TextureCompressionS3TC);
        safeAdd(caps, Caps.TextureCompressionRGTC);
        safeAdd(caps, Caps.TextureCompressionBPTC);
        safeAdd(caps, Caps.TextureCompressionETC1);
        safeAdd(caps, Caps.TextureCompressionETC2);
        safeAdd(caps, Caps.TextureArray);
        safeAdd(caps, Caps.FloatTexture);
        safeAdd(caps, Caps.HalfFloatTexture);
        safeAdd(caps, Caps.IntegerTexture);
        safeAdd(caps, Caps.PackedFloatTexture);
        safeAdd(caps, Caps.SharedExponentTexture);
        safeAdd(caps, Caps.DepthTexture);
        safeAdd(caps, Caps.Depth24);
        safeAdd(caps, Caps.Depth32);
        safeAdd(caps, Caps.FloatDepthBuffer);
        safeAdd(caps, Caps.PackedDepthStencilBuffer);
        safeAdd(caps, Caps.TextureShadowCompare);
        safeAdd(caps, Caps.SeamlessCubemap);
        safeAdd(caps, Caps.Srgb);
        safeAdd(caps, Caps.UniformBufferObject);
        safeAdd(caps, Caps.ShaderStorageBufferObject);
        safeAdd(caps, Caps.IntegerIndexBuffer);

        // 各向异性过滤取决于设备特性（VkContext 只在支持时启用 samplerAnisotropy）
        if (device.maxSamplerAnisotropy > 1f) {
            safeAdd(caps, Caps.TextureFilterAnisotropic);
        }

        int samples = Math.min(device.maxSupportedSampleCount(), MAX_VALIDATED_SAMPLES);
        if (samples > 1) {
            safeAdd(caps, Caps.FrameBufferMultisample);
        }
        // 主窗口 MSAA：只有 default pass 真的以多重采样渲染时才声明
        if (mainSampleCount > 1) {
            safeAdd(caps, Caps.Multisample);
        }

        safePut(limits, Limits.TextureSize, device.maxImageDimension2D);
        safePut(limits, Limits.CubemapSize, device.maxImageDimensionCube);
        safePut(limits, Limits.RenderBufferSize,
                Math.min(device.maxFramebufferWidth, device.maxFramebufferHeight));

        int textureUnits = clamp(device.maxPerStageDescriptorSamplers, 1, MAX_MEANINGFUL_DESCRIPTORS);
        safePut(limits, Limits.VertexTextureUnits, textureUnits);
        safePut(limits, Limits.FragmentTextureUnits, textureUnits);

        // GL 的 uniform vector 上限在 Vulkan 里对应 UBO 的最大字节数（vec4 = 16 字节）。
        int uniformVectors = clamp(device.maxUniformBufferRange / 16,
                MIN_UNIFORM_VECTORS, MAX_UNIFORM_VECTORS);
        safePut(limits, Limits.VertexUniformVectors, uniformVectors);
        safePut(limits, Limits.FragmentUniformVectors, uniformVectors);

        safePut(limits, Limits.VertexAttributes, device.maxVertexInputAttributes);
        safePut(limits, Limits.FrameBufferSamples, samples);
        safePut(limits, Limits.ColorTextureSamples, samples);
        safePut(limits, Limits.DepthTextureSamples, samples);
        safePut(limits, Limits.FrameBufferAttachments, device.maxColorAttachments);
        safePut(limits, Limits.FrameBufferMrtAttachments, device.maxColorAttachments);
        safePut(limits, Limits.TextureAnisotropy,
                Math.max(1, Math.round(device.maxSamplerAnisotropy)));

        safePut(limits, Limits.UniformBufferObjectMaxBlockSize, device.maxUniformBufferRange);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxBlockSize, device.maxStorageBufferRange);

        int uniformBlocks = clamp(device.maxPerStageDescriptorUniformBuffers, 1, MAX_MEANINGFUL_DESCRIPTORS);
        safePut(limits, Limits.UniformBufferObjectMaxVertexBlocks, uniformBlocks);
        safePut(limits, Limits.UniformBufferObjectMaxFragmentBlocks, uniformBlocks);

        int storageBlocks = clamp(device.maxPerStageDescriptorStorageBuffers, 1, MAX_MEANINGFUL_DESCRIPTORS);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxVertexBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxFragmentBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxGeometryBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxTessControlBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxTessEvaluationBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxComputeBlocks, storageBlocks);
        safePut(limits, Limits.ShaderStorageBufferObjectMaxCombineBlocks, storageBlocks);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void safeAdd(EnumSet<Caps> caps, Caps cap) {
        if (cap != null) {
            caps.add(cap);
        }
    }

    private static void safePut(EnumMap<Limits, Integer> limits, Limits limit, int value) {
        if (limit != null) {
            limits.put(limit, value);
        }
    }
}
