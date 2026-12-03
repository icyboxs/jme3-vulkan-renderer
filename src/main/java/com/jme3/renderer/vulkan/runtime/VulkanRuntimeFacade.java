package com.jme3.renderer.vulkan.runtime;

import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.renderer.vulkan.pipeline.PassKey;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.reflection.ParamBindingPlan;
import com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan;
import com.jme3.renderer.vulkan.resource.VkBuffer;
import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.renderer.vulkan.resource.VkOffscreenTarget;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.renderer.vulkan.descriptor.VulkanFrameDescriptors;
import com.jme3.renderer.vulkan.shader.VulkanShaders;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.shader.Shader;

import java.util.IdentityHashMap;
import java.util.Set;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;

public final class VulkanRuntimeFacade {

    private static final Logger LOGGER = Logger.getLogger(VulkanRuntimeFacade.class.getName());

    private final VulkanRuntime owner;
    private final VulkanRuntimeState s;
    private final java.util.Map<PassKey, PassKey> passKeyCache = new java.util.HashMap<>();
    /** 已经打印过非法附件 warning 的 FrameBuffer（按对象身份比较，warn 模式用）。 */
    private final Set<FrameBuffer> warnedInvalidFrameBuffers =
            java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    public VulkanRuntimeFacade(VulkanRuntime owner, VulkanRuntimeState s) {
        this.owner = owner;
        this.s = s;
    }

    public VkMeshGpu getOrCreateMeshGpu(Mesh mesh) {        if (s.getMeshManager() == null) {
            throw new IllegalStateException("meshManager not initialized");
        }
        return s.getMeshManager().getOrCreate(mesh);
    }

    public long meshGeneration() {
        return s.getMeshManager() != null ? s.getMeshManager().generation() : 0L;
    }

    /**
     * 获取（或更新）实例化渲染的 per-instance 数据缓冲。
     */
    public VkBuffer getOrCreateInstanceBuffer(VertexBuffer vb) {
        if (s.getMeshManager() == null) {
            throw new IllegalStateException("meshManager not initialized");
        }
        return s.getMeshManager().getOrCreateInstanceBuffer(vb);
    }

    /**
     * 未由 mesh 提供的顶点属性使用的默认缓冲（配合 stride = 0 绑定）。
     */
    public VkBuffer getDefaultVertexBuffer() {
        if (s.getMeshManager() == null) {
            throw new IllegalStateException("meshManager not initialized");
        }
        return s.getMeshManager().getDefaultVertexBuffer();
    }

    public void destroyMeshGpu(Mesh mesh) {        if (s.getMeshManager() != null) {
            s.getMeshManager().destroy(mesh);
        }
    }

    public VkTexture getOrCreateVkTexture(Texture tex) {
        if (s.getRenderTargetManager() != null && s.getRenderTargetManager().isOffscreenCarrier(tex)) {
            return s.getRenderTargetManager().getOffscreenColorOrWhite(s.whiteTex);
        }

        if (s.getTextureManager() == null) {
            throw new IllegalStateException("textureManager not initialized");
        }
        return s.getTextureManager().getOrCreate(tex);
    }

    /**
     * 为指定 FrameBuffer 选择（并缓存）对应的 {@link PassKey}。
     * 主帧缓冲返回默认 PassKey；离屏目标按颜色/深度格式生成。
     */
    public PassKey getPassKey(FrameBuffer fb) {
        return getPassKey(fb, null);
    }

    /**
     * 为指定 FrameBuffer 选择（并缓存）对应的 {@link PassKey}，并在缓存 miss 时校验
     * 每个附件格式确实可以作为渲染目标。
     *
     * <p>BC/ETC 等块压缩格式没有 {@code COLOR_ATTACHMENT} 能力。如果应用把 DDS
     * 纹理直接挂到 {@code FrameBuffer} 上，Metal/MoltenVK 会以
     * {@code MTLPixelFormatBC3_RGBA_sRGB is not color renderable} 断言终止进程；
     * 这里改为抛出带 FBO / 纹理 / 着色器上下文的异常（可用
     * {@code -Djme3.vulkan.passFormatCheck=warn|off} 降级）。</p>
     *
     * @param shader 当前绘制使用的着色器（仅用于诊断信息，可为 {@code null}）
     */
    public PassKey getPassKey(FrameBuffer fb, Shader shader) {
        if (fb == null) {
            return s.defaultPassKey;
        }
        int colorCount = fb.getNumColorBuffers();

        int[] colorFormats = new int[Math.max(0, colorCount)];
        for (int i = 0; i < colorFormats.length; i++) {
            FrameBuffer.RenderBuffer color = fb.getColorBuffer(i);
            if (color != null && color.getFormat() != null) {
                colorFormats[i] = VkFormats.color(color.getFormat(), fb.isSrgb());
            } else {
                colorFormats[i] = s.defaultPassKey.getColorFormat(0);
            }
        }

        FrameBuffer.RenderBuffer depth = fb.getDepthBuffer();
        int depthFormat = (depth != null && depth.getFormat() != null)
                ? VkFormats.depth(depth.getFormat())
                : VK_FORMAT_UNDEFINED;

        PassKey probe = new PassKey(colorFormats, depthFormat, sampleFlags(fb.getSamples()));
        PassKey cached = passKeyCache.get(probe);
        if (cached != null) {
            return cached;
        }

        validatePassKeyFormats(fb, colorFormats, depthFormat, shader);
        passKeyCache.put(probe, probe);
        if (VulkanRuntimeOptions.isFormatDebugEnabled()) {
            LOGGER.info("[Vulkan] pass key " + probe + " <- " + describeFramebuffer(fb));
        }
        return probe;
    }

    /**
     * 当前设备是否允许该 {@code VkFormat} 作为颜色附件。{@code VkContext} 未就绪时
     * 返回 {@code true}（初始化阶段不做校验）。
     */
    public boolean supportsColorAttachment(int vkFormat) {
        return s.vk == null || s.vk.supportsColorAttachment(vkFormat);
    }

    /**
     * 校验一个 {@code PassKey} 的颜色/深度附件格式；{@code error} 模式下直接抛异常。
     */
    private void validatePassKeyFormats(FrameBuffer fb, int[] colorFormats, int depthFormat, Shader shader) {
        if (!VulkanRuntimeOptions.isPassFormatCheckEnabled() || s.vk == null) {
            return;
        }
        boolean strict = VulkanRuntimeOptions.isPassFormatCheckStrict();
        for (int i = 0; i < colorFormats.length; i++) {
            if (colorFormats[i] == VK_FORMAT_UNDEFINED || s.vk.supportsColorAttachment(colorFormats[i])) {
                continue;
            }
            String message = describeInvalidColorAttachment(fb, i, colorFormats[i], shader);
            if (strict) {
                throw new IllegalArgumentException(message);
            }
            if (warnedInvalidFrameBuffers.add(fb)) {
                LOGGER.warning(message);
            }
        }
        if (depthFormat != VK_FORMAT_UNDEFINED && !s.vk.supportsDepthStencilAttachment(depthFormat)) {
            String message = "FrameBuffer depth attachment " + VkFormats.vkFormatName(depthFormat)
                    + " lacks VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT.\n  "
                    + describeFramebuffer(fb);
            if (strict) {
                throw new IllegalArgumentException(message);
            }
            if (warnedInvalidFrameBuffers.add(fb)) {
                LOGGER.warning(message);
            }
        }
    }

    /**
     * 构造一条自解释的错误信息：谁（FBO）在哪个附件上用了什么纹理、哪个着色器。
     */
    private String describeInvalidColorAttachment(FrameBuffer fb, int index, int vkFormat, Shader shader) {
        FrameBuffer.RenderBuffer rb = fb.getColorBuffer(index);
        Image.Format jmeFormat = rb != null ? rb.getFormat() : null;
        StringBuilder sb = new StringBuilder(512);
        sb.append("FrameBuffer color attachment ").append(index).append(" (")
                .append(jmeFormat).append(" / ").append(VkFormats.vkFormatName(vkFormat))
                .append(") cannot be used as a render target.");
        if (VkFormats.isBlockCompressed(vkFormat)) {
            sb.append("\n  reason: block-compressed BC/ETC formats are sampled-only in Vulkan core");
        } else {
            sb.append("\n  reason: this device reports no VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT for it");
        }
        sb.append("\n  ").append(describeFramebuffer(fb));

        Texture tex = rb != null ? rb.getTexture() : null;
        if (tex != null) {
            sb.append("\n  texture=").append(tex.getName() != null ? tex.getName() : "<unnamed render target>")
                    .append(" type=").append(tex.getType())
                    .append(" key=").append(tex.getKey());
            Image img = tex.getImage();
            if (img != null) {
                sb.append("\n  image: format=").append(img.getFormat())
                        .append(" colorSpace=").append(img.getColorSpace())
                        .append(" empty=").append(isEmptyImage(img));
            }
        }

        String shaderNames = describeShader(shader);
        if (shaderNames != null) {
            sb.append("\n  shader=").append(shaderNames);
        }
        sb.append("\n  fix: render into an uncompressed color target (RGBA8/RGBA16F/RGBA32F); "
                + "DDS/BC textures can only be sampled");
        return sb.toString();
    }

    private static String describeFramebuffer(FrameBuffer fb) {
        return "fb=" + fb.getWidth() + "x" + fb.getHeight()
                + " samples=" + fb.getSamples()
                + " colorCount=" + fb.getNumColorBuffers()
                + " id=0x" + Integer.toHexString(System.identityHashCode(fb));
    }

    private static boolean isEmptyImage(Image img) {
        java.util.List<java.nio.ByteBuffer> data = img.getData();
        return data == null || data.isEmpty() || data.get(0) == null;
    }

    private static String describeShader(Shader shader) {
        if (shader == null) {
            return null;
        }
        java.util.Collection<Shader.ShaderSource> sources = shader.getSources();
        if (sources == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(64);
        for (Shader.ShaderSource source : sources) {
            String name = source != null ? source.getName() : null;
            if (name == null || name.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(name);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /**
     * jME3 采样数 → Vulkan {@code VkSampleCountFlagBits}（限制在 1/2/4/8/16）。
     */
    private static int sampleFlags(int samples) {
        switch (samples) {
            case 2:
                return org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_2_BIT;
            case 4:
                return org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_4_BIT;
            case 8:
                return org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_8_BIT;
            case 16:
                return org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_16_BIT;
            default:
                return org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
        }
    }

    /**
     * 获取（或创建）jME3 FrameBuffer 对应的 Vulkan 资源容器。
     */
    public com.jme3.renderer.vulkan.resource.VkFrameBufferGpu getOrCreateFrameBufferGpu(FrameBuffer fb) {
        if (s.getFrameBufferManager() == null) {
            throw new IllegalStateException("frameBufferManager not initialized");
        }
        return s.getFrameBufferManager().getOrCreate(fb);
    }

    /**
     * 创建后端内部使用的颜色纹理（用于没有 jME3 Texture 的颜色附件）。
     */
    public VkTexture createInternalTexture(int w, int h, int vkFormat) {
        return s.rf.createEmptyTexture2D(w, h, vkFormat);
    }

    /**
     * 创建后端内部使用的深度纹理（用于没有 jME3 Texture 的深度附件）。
     */
    public VkTexture createInternalDepthTexture(int w, int h, int vkFormat) {
        return s.rf.createDepthTexture(w, h, vkFormat);
    }

    /**
     * 创建 MSAA 颜色附件（仅渲染，不直接采样）。
     */
    public VkTexture createInternalMultisampleColor(int w, int h, int vkFormat, int samples) {
        return s.rf.createMultisampleColor(w, h, vkFormat, samples);
    }

    /**
     * 创建 MSAA 深度附件（仅渲染）。
     */
    public VkTexture createInternalMultisampleDepth(int w, int h, int vkFormat, int samples) {
        return s.rf.createMultisampleDepth(w, h, vkFormat, samples);
    }

    /**
     * 销毁后端内部纹理（MSAA 附件、内部颜色/深度附件）。
     */
    public void destroyInternalTexture(VkTexture tex) {
        s.rf.destroyTexture(tex);
    }

    // ==================================================================
    // 主窗口 MSAA 附件
    // ==================================================================

    public int mainSampleCount() {
        return s.mainSampleCount;
    }

    /**
     * 取主窗口 MSAA 颜色附件（每个 frame slot 一个）。尺寸或采样数变化时整体重建。
     */
    public VkTexture getOrCreateMainMsaaColor(int frameIndex, int width, int height, int samples) {
        ensureMainMsaaLayout(width, height, samples);
        int slot = clampSlot(frameIndex);
        VkTexture tex = s.mainMsaaColor[slot];
        if (tex == null) {
            tex = s.rf.createMultisampleColor(width, height,
                    s.vk.getColorFormat(s.mainFbSrgb), samples);
            s.mainMsaaColor[slot] = tex;
        }
        return tex;
    }

    /**
     * 取主窗口 MSAA 深度附件（每个 frame slot 一个）。
     */
    public VkTexture getOrCreateMainMsaaDepth(int frameIndex, int width, int height, int samples) {
        ensureMainMsaaLayout(width, height, samples);
        int slot = clampSlot(frameIndex);
        VkTexture tex = s.mainMsaaDepth[slot];
        if (tex == null) {
            tex = s.rf.createMultisampleDepth(width, height, s.vk.depthFormat(), samples);
            s.mainMsaaDepth[slot] = tex;
        }
        return tex;
    }

    /**
     * 释放主窗口 MSAA 附件（swapchain 重建/关闭时调用）。
     */
    public void destroyMainMsaaResources() {
        for (int i = 0; i < s.mainMsaaColor.length; i++) {
            if (s.mainMsaaColor[i] != null) {
                s.rf.destroyTexture(s.mainMsaaColor[i]);
                s.mainMsaaColor[i] = null;
            }
            if (s.mainMsaaDepth[i] != null) {
                s.rf.destroyTexture(s.mainMsaaDepth[i]);
                s.mainMsaaDepth[i] = null;
            }
        }
        s.mainMsaaWidth = 0;
        s.mainMsaaHeight = 0;
        s.mainMsaaSamples = 0;
    }

    private void ensureMainMsaaLayout(int width, int height, int samples) {
        if (width == s.mainMsaaWidth && height == s.mainMsaaHeight && samples == s.mainMsaaSamples) {
            return;
        }
        destroyMainMsaaResources();
        s.mainMsaaWidth = width;
        s.mainMsaaHeight = height;
        s.mainMsaaSamples = samples;
    }

    private int clampSlot(int frameIndex) {
        int slots = s.mainMsaaColor.length;
        return (frameIndex >= 0 && frameIndex < slots) ? frameIndex : 0;
    }

    /**
     * 当前设备优选深度格式对应的 jME3 {@link Image.Format}。
     */
    public Image.Format getPreferredDepthFormat() {
        return VkFormats.jmeDepthFormat(s.vk != null ? s.vk.depthFormat() : 0);
    }

    /**
     * 返回与 sampler 维度匹配的白色占位纹理。
     *
     * @param imageViewType Vulkan 图像视图类型（VK_IMAGE_VIEW_TYPE_*）
     */
    public VkTexture getWhiteTexture(int imageViewType) {
        switch (imageViewType) {
            case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE:
            case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE_ARRAY:
                return s.whiteCubeTex != null ? s.whiteCubeTex : s.whiteTex;
            case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D:
                return s.white3DTex != null ? s.white3DTex : s.whiteTex;
            case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY:
            case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_1D_ARRAY:
                return s.whiteArrayTex != null ? s.whiteArrayTex : s.whiteTex;
            default:
                return s.whiteTex;
        }
    }

    public void invalidateVkTexture(Texture tex) {
        if (s.getTextureManager() != null) {
            s.getTextureManager().invalidate(tex);
        }
    }

    /**
     * 局部更新纹理矩形（jME {@code Renderer.modifyTexture}）。
     *
     * @return false 表示后端不支持局部更新，调用方回退整图替换
     */
    public boolean modifyTexture(Texture tex, Image pixels, int x, int y) {
        if (s.getTextureManager() == null) {
            return false;
        }
        return s.getTextureManager().modifyTexture(tex, pixels, x, y);
    }

    public void invalidateVkTextureByImage(Image image) {
        if (s.getTextureManager() != null) {
            s.getTextureManager().invalidateByImage(image);
        }
    }

    public void invalidateAllMeshGpu() {
        if (s.getMeshManager() != null) {
            s.getMeshManager().destroyAll();
        }
    }

    public int getFramebufferWidth() {
        return s.window != null ? s.window.fbWidth() : s.settings.getWidth();
    }

    public int getFramebufferHeight() {
        return s.window != null ? s.window.fbHeight() : s.settings.getHeight();
    }

    public long getWindowHandle() {
        return s.window != null ? s.window.getWindowHandle() : 0L;
    }

    public VulkanFrameDescriptors getFrameDescriptors(int frameIndex) {
        if (s.frameDesc == null) {
            throw new IllegalStateException("frameDesc not initialized");
        }
        if (frameIndex < 0 || frameIndex >= s.frameDesc.length) {
            throw new IllegalArgumentException(
                    "frameIndex out of range: " + frameIndex + ", valid=[0," + (s.frameDesc.length - 1) + "]"
            );
        }
        VulkanFrameDescriptors fd = s.frameDesc[frameIndex];
        if (fd == null) {
            throw new IllegalStateException("frameDesc[" + frameIndex + "] is null");
        }
        return fd;
    }

    public int materialSetCacheSize() {
        return s.getMaterialManager() != null ? s.getMaterialManager().cacheSize() : 0;
    }

    public int meshCacheSize() {
        com.jme3.renderer.vulkan.resource.manager.MeshManager manager = s.getMeshManager();
        return manager != null ? manager.meshCacheSize() : 0;
    }

    public long getMaterialPoolGrowCount() {
        return s.getMaterialManager() != null ? s.getMaterialManager().getMaterialPoolGrowCount() : 0L;
    }

    public VkOffscreenTarget getOffscreen() {
        return s.getRenderTargetManager() != null ? s.getRenderTargetManager().getOffscreen() : null;
    }

    public com.jme3.texture.Texture2D getOffscreenJmeTex() {
        return s.getRenderTargetManager() != null ? s.getRenderTargetManager().getOffscreenJmeTex() : null;
    }

    public VulkanShaders getShaders() {
        return s.shaders;
    }

    public long getOrCreateSampler(Texture tex) {
        if (s.getSamplerManager() == null) {
            throw new IllegalStateException("samplerManager not initialized");
        }
        return s.getSamplerManager().getOrCreateSampler(tex);
    }

    public long chooseSamplerForTex0(Texture jmeTex0) {
        if (jmeTex0 == null) {
            return (s.whiteTex != null) ? s.whiteTex.sampler : 0L;
        }
        return getOrCreateSampler(jmeTex0);
    }

    public long chooseSamplerForLight(Texture jmeLight) {
        if (jmeLight == null) {
            return (s.whiteTex != null) ? s.whiteTex.sampler : 0L;
        }
        return getOrCreateSampler(jmeLight);
    }

    public PassKey getDefaultPassKey() {
        if (s.defaultPassKey == null) {
            throw new IllegalStateException("defaultPassKey not initialized");
        }
        return s.defaultPassKey;
    }

    public VkUboLayout getPipelineUboLayout(VkPipelineKey key) {
        if (s.forceFixedUboLayout || s.getPipelineManager() == null) {
            return VkUboLayout.empty();
        }
        return s.getPipelineManager().getUboLayout(key);
    }

    public int getMinUniformBufferOffsetAlignment() {
        if (s.vk == null) {
            return 256;
        }
        long v = s.vk.minUniformBufferOffsetAlignment();
        if (v <= 0L || v > Integer.MAX_VALUE) {
            return 256;
        }
        return (int) v;
    }

    public long allocDescriptorSetOnly(int frameIndex) {
        throw new UnsupportedOperationException("allocDescriptorSetOnly disabled in single-set baseline");
    }

    public long allocAndWriteDummySet1(int frameIndex, int bindingInSet1) {
        throw new UnsupportedOperationException("allocAndWriteDummySet1 disabled in single-set baseline");
    }

    public long allocDescriptorSetByLayout(int frameIndex, long setLayout) {
        if (s.frameDesc == null) {
            throw new IllegalStateException("frameDesc not initialized");
        }
        if (frameIndex < 0 || frameIndex >= s.frameDesc.length) {
            throw new IllegalArgumentException("frameIndex out of range");
        }
        return s.frameDesc[frameIndex].allocSet(setLayout);
    }

    public void writeSingleImageToSet(long dstSet, int dstBinding, VkTexture tex, long sampler) {
        if (s.descriptors == null) {
            throw new IllegalStateException("descriptors not initialized");
        }
        s.descriptors.writeSingleSampledImage(dstSet, dstBinding, tex, sampler);
    }

    /**
     * 写入采样器数组（{@code uniform sampler2D m_Tex[N]}）。
     */
    public void writeSampledImageArray(long dstSet, int dstBinding, VkTexture[] textures) {
        if (s.descriptors == null) {
            throw new IllegalStateException("descriptors not initialized");
        }
        s.descriptors.writeSampledImageArray(dstSet, dstBinding, textures);
    }

    public ParamBindingPlan getPipelineParamBindingPlan(VkPipelineKey key) {
        if (s.getPipelineManager() == null) {
            return new ParamBindingPlan();
        }
        return s.getPipelineManager().getParamBindingPlan(key);
    }

    public boolean pipelineHasPushConstants(VkPipelineKey key) {
        return s.getPipelineManager() != null && s.getPipelineManager().hasPushConstants(key);
    }

    public int getPipelinePushConstantSize(VkPipelineKey key) {
        return s.getPipelineManager() != null ? s.getPipelineManager().getPushConstantSize(key) : 0;
    }

    public com.jme3.renderer.vulkan.resource.VkPushConstantLayout getPipelinePushConstantLayout(VkPipelineKey key) {
        return s.getPipelineManager() != null
                ? s.getPipelineManager().getPushConstantLayout(key)
                : com.jme3.renderer.vulkan.resource.VkPushConstantLayout.EMPTY;
    }

    public void writeSingleBufferToSet(long dstSet, int dstBinding, long buffer, long offset, long range, boolean dynamic) {
        if (s.descriptors == null) {
            throw new IllegalStateException("descriptors not initialized");
        }
        s.descriptors.writeSingleBufferToSet(dstSet, dstBinding, buffer, offset, range, dynamic);
    }

    /** C12：实例 SSBO 的 STORAGE_BUFFER_DYNAMIC 写（range 传 VK_WHOLE_SIZE）。 */
    public void writeStorageBufferDynamicToSet(long dstSet, int dstBinding, long buffer, long range) {
        if (s.descriptors == null) {
            throw new IllegalStateException("descriptors not initialized");
        }
        s.descriptors.writeStorageBufferDynamicToSet(dstSet, dstBinding, buffer, range);
    }

    public PipelineDescriptorBindingPlan getPipelineBindingPlan(VkPipelineKey key) {
        if (s.getPipelineManager() == null) {
            return PipelineDescriptorBindingPlan.empty();
        }
        return s.getPipelineManager().getBindingPlan(key);
    }

    public void invalidateMeshGpuByVertexBuffer(VertexBuffer vb) {
        if (s.getMeshManager() != null) {
            s.getMeshManager().destroyByVertexBuffer(vb);
        }
    }

    /**
     * 取（或创建）某个 mip/array-layer 的附件视图（cube face / 2D array slice）。
     */
    public long getAttachmentView(com.jme3.renderer.vulkan.resource.VkTexture tex,
            int mipLevel, int arrayLayer) {
        if (s.rf == null || tex == null) {
            return 0L;
        }
        return s.rf.getAttachmentView(tex, mipLevel, arrayLayer);
    }

    /**
     * 每次绘制前同步 Mesh 变更（原地更新 / buffer 整体替换，例如地形 LOD 索引）。
     *
     * @return 缓存条目仍有效时返回该 {@link VkMeshGpu}；无条目或整网格重建后返回 null。
     */
    public VkMeshGpu refreshMeshBuffers(com.jme3.scene.Mesh mesh) {
        if (s.getMeshManager() != null) {
            return s.getMeshManager().refresh(mesh);
        }
        return null;
    }

    public void deleteFrameBuffer(com.jme3.texture.FrameBuffer fb) {
        if (s.getFrameBufferManager() != null) {
            s.getFrameBufferManager().deleteFrameBuffer(fb);
        }
    }

    public void readFrameBuffer(com.jme3.texture.FrameBuffer fb, java.nio.ByteBuffer byteBuf, com.jme3.texture.Image.Format format) {
        if (s.vk == null || s.rf == null || byteBuf == null) {
            return;
        }

        // 强行同步：确�?GPU 已经完成所有绘制任务，以便截出最新画�?
        org.lwjgl.vulkan.VK10.vkDeviceWaitIdle(s.vk.device());

        long srcImage = 0;
        int srcLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
        int width = 0, height = 0;
        int srcLayer = 0;
        int srcMip = 0;
        boolean isVulkanBGRA = false;

        if (fb == null) {
            // [模式A] 读取主屏�?Swapchain 图像
            com.jme3.renderer.vulkan.swapchain.VulkanSwapchain sc = s.getRenderTargetManager().getSwapchain();
            if (sc == null) {
                return;
            }

            int idx = s.frameDriver != null ? s.frameDriver.getLastImageIndex() : 0;
            srcImage = sc.getImage(idx);
            srcLayout = sc.getImageLayout(idx);
            if (srcLayout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED) {
                srcLayout = org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
            }
            width = sc.getWidth();
            height = sc.getHeight();

            int vkFormat = sc.getColorFormat();
            isVulkanBGRA = (vkFormat == org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM || vkFormat == org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB);
        } else {
            // [模式B] 读取离线 FBO
            com.jme3.texture.FrameBuffer.RenderBuffer rb = fb.getColorTarget();
            if (rb == null || rb.getTexture() == null) {
                return;
            }

            com.jme3.renderer.vulkan.resource.VkTexture vkTex = getOrCreateVkTexture(rb.getTexture());
            if (vkTex == null || vkTex.image == 0) {
                return;
            }

            srcImage = vkTex.image;
            srcLayout = vkTex.imageLayout != org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                    ? vkTex.imageLayout
                    : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            srcMip = Math.max(0, rb.getLevel());
            srcLayer = readbackLayer(rb);
            width = Math.max(1, vkTex.width >> srcMip);
            height = Math.max(1, vkTex.height >> srcMip);
            isVulkanBGRA = false; // 用户创建的 FBO 一般都是原生 RGBA8
        }

        if (srcImage == 0 || width <= 0 || height <= 0) {
            return;
        }

        s.rf.downloadImagePixels(srcImage, srcLayout, width, height, byteBuf, format,
                isVulkanBGRA, srcLayer, srcMip);
    }

    /**
     * 回读时使用的 array layer：cube face 与 2D array slice 都编码在 layer 里。
     */
    private static int readbackLayer(com.jme3.texture.FrameBuffer.RenderBuffer rb) {
        if (rb == null) {
            return 0;
        }
        com.jme3.texture.Texture tex = rb.getTexture();
        if (tex != null && tex.getType() == com.jme3.texture.Texture.Type.CubeMap) {
            return Math.max(0, rb.getFace());
        }
        return Math.max(0, rb.getLayer());
    }

    public void setMainFrameBufferSrgb(boolean srgb) {
        if (s.mainFbSrgb == srgb) {
            return;
        }
        // 只有“实际呈现格式”变了才值得重建 swapchain 与整批管线；
        // 例如 surface 不支持 *_SRGB 时，两个开关映射到同一个 UNORM 格式。
        boolean formatChanged = true;
        if (s.vk != null) {
            formatChanged = s.vk.getColorFormat(s.mainFbSrgb) != s.vk.getColorFormat(srgb);
        }
        s.mainFbSrgb = srgb;
        if (!formatChanged) {
            return;
        }
        if (s.getRenderTargetManager() != null) {
            // 触发 Swapchain 与主屏幕渲染格式重建
            s.reshapeRequested.set(true);
        }

        if (s.vk != null) {
            // 1. 刷新 PassKey 的全局颜色格式，否则后续新创建的 Pipeline 会崩
            s.defaultPassKey = new com.jme3.renderer.vulkan.pipeline.PassKey(1, s.vk.getColorFormat(srgb), s.vk.depthFormat(), org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT);

            // 2. 强行销毁旧有的 Graphics Pipeline (管线无法适应改变了格式后的 RenderPass)
            if (s.getPipelineManager() != null) {
                s.getPipelineManager().setDefaultPassKey(s.defaultPassKey);
                s.getPipelineManager().destroy();
                try {
                    s.getPipelineManager().init(); // 重新拉起基础管线
                } catch (java.io.IOException e) {
                    throw new RuntimeException("Failed to reinitialize pipelines for SRGB change", e);
                }
            }
        }
    }

    public boolean isMainFrameBufferSrgb() {
        return s.mainFbSrgb;
    }

    public void setLinearizeSrgbImages(boolean linearize) {
        if (s.linearizeSrgbImages != linearize) {
            s.linearizeSrgbImages = linearize;
            // 如果在运行时突然切换线性化开关，需要废弃当前所有已缓存�?Vulkan 纹理，迫使它们按新格式重新上�?
            if (s.getTextureManager() != null) {
                s.getTextureManager().destroyCachedTextures();
            }
        }
    }

    public boolean isLinearizeSrgbImages() {
        return s.linearizeSrgbImages;
    }

    // 在类的末尾新增：
    public void setDefaultAnisotropicFilter(int level) {
        // 限制最低为 1
        s.defaultAnisotropicFilter = Math.max(1, level);
    }

    public int getDefaultAnisotropicFilter() {
        return s.defaultAnisotropicFilter;
    }

    // 补充这些代理方法到原类中
    public com.jme3.renderer.vulkan.resource.VkBuffer getOrCreateBufferObject(com.jme3.shader.bufferobject.BufferObject bo) {
        if (s.getBufferObjectManager() == null) {
            return null;
        }
        return s.getBufferObjectManager().getOrCreate(bo);
    }

    public void updateBufferObjectData(com.jme3.shader.bufferobject.BufferObject bo) {
        if (s.getBufferObjectManager() != null) {
            s.getBufferObjectManager().updateData(bo);
        }
    }

    public void deleteBufferObject(com.jme3.shader.bufferobject.BufferObject bo) {
        if (s.getBufferObjectManager() != null) {
            s.getBufferObjectManager().destroy(bo);
        }
    }

    public void writeStorageBufferToSet(long dstSet, int dstBinding, long buffer, long offset, long range) {
        if (s.descriptors != null) {
            s.descriptors.writeSingleStorageBufferToSet(dstSet, dstBinding, buffer, offset, range);
        }
    }

    public void writeStorageImageToSet(long dstSet, int dstBinding, com.jme3.renderer.vulkan.resource.VkTexture tex) {
        if (s.descriptors != null) {
            s.descriptors.writeSingleStorageImageToSet(dstSet, dstBinding, tex);
        }
    }

    public com.jme3.renderer.vulkan.pipeline.VulkanPipeline getOrCreateComputePipeline(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key, String compSrc) {
        return s.getPipelineManager().getOrCreateComputePipeline(key, compSrc);
    }

    public com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan getComputeBindingPlan(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key) {
        return s.getPipelineManager().getComputeBindingPlan(key);
    }

    public com.jme3.renderer.vulkan.resource.VkUboLayout getPipelineUboLayoutForCompute(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key) {
        return s.getPipelineManager().getComputeUboLayout(key);
    }
}
