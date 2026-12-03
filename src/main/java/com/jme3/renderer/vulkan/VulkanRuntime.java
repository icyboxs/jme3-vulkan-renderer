package com.jme3.renderer.vulkan;

import com.jme3.math.ColorRGBA;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.pipeline.VkVertexInputInfo;
import com.jme3.renderer.vulkan.pipeline.VulkanPipeline;
import com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan;
import com.jme3.renderer.vulkan.runtime.GpuTaskProfiler;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeFacade;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeFrameLoop;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeLifecycle;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeState;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats;
import com.jme3.scene.Mesh;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author icyboxs
 */
public final class VulkanRuntime {

    private static final Logger LOGGER = Logger.getLogger(VulkanRuntime.class.getName());
    static final boolean DEBUG = true;

    /**
     * cleanup 防重入标记（保证幂等/no-op 风格�?
     */
    private final AtomicBoolean cleaningUp = new AtomicBoolean(false);

    /** 时钟起点：本后端 init 开始的时间戳，同时用于统计 init → 首帧耗时。 */
    private long initStartedNanos = System.nanoTime();

    // 统一状态容�?
    final VulkanRuntimeState s;
    // 拆分组件
    private final VulkanRuntimeLifecycle lifecycle;
    private final VulkanRuntimeFacade facade;
    private final VulkanRuntimeFrameLoop frameLoop;

    public VulkanRuntimeStats getStats() {
        return s.stats;
    }

    /**
     * 自后端初始化以来经过的秒数（从 0 开始），对齐 jME 的
     * {@code Timer.getTimeInSeconds()} 语义。
     *
     * <p>所有 {@code Time} 世界参数的兜底值都必须走这里，不能再用
     * {@code System.nanoTime()*1e-9}：那是「开机时长」，实测可达 2.4e5 s，
     * float32 精度只剩 0.015 s，而且会被程序化着色器当成噪声切片坐标
     * （StarrySky 的 {@code g_Time} 直接喂进 fbm 与 {@code fract(sin(n)*758.5453)}
     * 的输入）。坐标 {@code n} 一旦超过 2^24，{@code n} 与 {@code n+1} 会舍入成
     * 同一个 float，插值/细节整体塌掉，画面变淡、星点变钝，且外观随开机时长漂移。</p>
     */
    public float getElapsedSeconds() {
        return (float) ((System.nanoTime() - initStartedNanos) * 1e-9);
    }

    /**
     * 当前物理设备的能力快照；上下文初始化完成前返回
     * {@code null}（应用可用它回显实际使用的 GPU 型号/驱动版本）。
     *
     * @return 本会话选中的物理设备信息，未初始化时为 {@code null}
     */
    public VulkanDeviceLimits getDeviceLimits() {
        // s.vk 在 VulkanRuntimeLifecycle.init 中赋值，渲染线程之外只读
        VkContext vk = s.vk;
        return vk == null ? null : vk.deviceLimits();
    }

    /**
     * 当前实际使用的物理设备名（例如
     * {@code "NVIDIA GeForce RTX 3060 Laptop GPU"}）。
     *
     * @return 设备名；上下文未初始化或设备信息不可用时返回 {@code null}
     */
    public String getDeviceName() {
        VulkanDeviceLimits limits = getDeviceLimits();
        return limits == null ? null : limits.deviceName;
    }

    public int materialSetCacheSize() {
        return facade.materialSetCacheSize();
    }

    public int meshCacheSize() {
        return facade.meshCacheSize();
    }

    public VulkanRuntime(AppSettings settings) {
        this.s = new VulkanRuntimeState(settings);
        this.lifecycle = new VulkanRuntimeLifecycle(this, s, LOGGER, DEBUG);
        this.facade = new VulkanRuntimeFacade(this, s);
        this.frameLoop = new VulkanRuntimeFrameLoop(this, s, lifecycle, cleaningUp, LOGGER);
    }

  public void init(long windowHandle) throws IOException {
        // 【修�?】：改用 s.vk 判断是否已经初始�?
        if (s.vk != null) {
            return;
        }
        LOGGER.fine("[VulkanRuntime] init begin with window handle: " + windowHandle);
        long initStart = System.nanoTime();
        initStartedNanos = initStart;
        lifecycle.init(windowHandle);
        s.stats.runtimeInitNanos = System.nanoTime() - initStart;
        LOGGER.fine("[VulkanRuntime] init done");
    }

    // ==========================================
    // 【修改点】：保留无参 init 兼容旧逻辑
    // ==========================================
    public void init() throws IOException {
        init(0L);
    }

   public synchronized void ensureInitialized() {
        // 【修�?】：改用 s.vk 规避二次初始�?
        if (s.vk != null) {
            return;
        }
        try {
            init(); // 这兼容了原先的调�?
        } catch (IOException e) {
            throw new RuntimeException("Failed to init VulkanRuntime", e);
        }
    }

    public VulkanPipeline getOrCreatePipeline(VkPipelineKey key, String vertSrc, String fragSrc) {
        return getOrCreatePipeline(key,
                new com.jme3.renderer.vulkan.shader.ShaderStageSet(
                        vertSrc, null, null, null, fragSrc,
                        vertSrc != null ? vertSrc.hashCode() : 0, 0, 0, 0,
                        fragSrc != null ? fragSrc.hashCode() : 0));
    }

    public VulkanPipeline getOrCreatePipeline(VkPipelineKey key,
            com.jme3.renderer.vulkan.shader.ShaderStageSet stages) {
        if (s.getPipelineManager() == null) {
            throw new IllegalStateException("pipelineManager not initialized");
        }
        return s.getPipelineManager().getOrCreatePipeline(key, stages);
    }

    public VkVertexInputInfo getVertexLayoutInfo(int vertHash, int fragHash, String vertSrc, String fragSrc) {
        if (s.getPipelineManager() == null) {
            throw new IllegalStateException("pipelineManager not initialized");
        }
        return s.getPipelineManager().getVertexLayoutInfo(vertHash, fragHash, vertSrc, fragSrc);
    }



   public boolean isInitialized() {
       
        return s.vk != null; 
    }
 
    public void requestResize(int w, int h) {
        if (w > 0 && h > 0) {
            s.settings.setWidth(w);
            s.settings.setHeight(h);
            s.reshapeRequested.set(true);
            if (LOGGER.isLoggable(Level.FINE)) {
                LOGGER.fine("[VulkanRuntime] requestResize: " + w + "x" + h);
            }
        }
    }

    /**
     * 等待 GPU 空闲（所有在飞帧完成）。上下文销毁前调用，保证随后销毁的资源
     * 不再被 GPU 引用。
     */
    public void waitIdle() {
        VkContext vk = s.vk;
        if (vk != null) {
            vk.waitIdle();
        }
    }

    public void cleanup() {
        if (!cleaningUp.compareAndSet(false, true)) {
            LOGGER.fine("[VulkanRuntime] cleanup skipped: already in progress");
            return;
        }

        try {
            LOGGER.fine("[VulkanRuntime] cleanup begin");

            if (s.vk != null) {
                int waitResult = s.vk.waitIdle();
                if (waitResult == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                    LOGGER.severe("[VulkanRuntime] device lost before cleanup; "
                            + "destroying the lost device and continuing teardown");
                }
            }

            lifecycle.cleanup();

            s.reshapeRequested.set(false);
            s.angle = 0f;
            s.lastTimeNs = 0L;

            if (VulkanRuntimeOptions.isStatsEnabled()) {
                System.out.print(s.stats.summary());
                System.out.flush();
            }

            LOGGER.fine("[VulkanRuntime] cleanup done");
        } finally {
            cleaningUp.set(false);
        }
    }

    public void renderFrame(float tpf, VkCommandRecorder recorder, ColorRGBA clearColor) {
        frameLoop.renderFrame(tpf, recorder, clearColor);
        if (initStartedNanos != 0L && s.stats.firstFrameNanos == 0L) {
            s.stats.firstFrameNanos = System.nanoTime() - initStartedNanos;
        }
    }

    /**
     * 只提交“目标全是离屏纹理”的待处理绘制，供 {@code readFrameBuffer()} 前同步。
     *
     * @param recorder 前端录制器
     * @return true 表示确实提交了离屏工作
     */
    public boolean flushOffscreenDraws(VkCommandRecorder recorder) {
        return frameLoop.flushOffscreenDraws(recorder);
    }

    // ===== facade delegates =====
    public void setMainFrameBufferSrgb(boolean srgb) {
        facade.setMainFrameBufferSrgb(srgb);
    }

    public boolean isMainFrameBufferSrgb() {
        return facade.isMainFrameBufferSrgb();
    }

    public void setLinearizeSrgbImages(boolean linearize) {
        facade.setLinearizeSrgbImages(linearize);
    }

    public boolean isLinearizeSrgbImages() {
        return facade.isLinearizeSrgbImages();
    }

    public void readFrameBuffer(com.jme3.texture.FrameBuffer fb, java.nio.ByteBuffer byteBuf, com.jme3.texture.Image.Format format) {
        facade.readFrameBuffer(fb, byteBuf, format);
    }

    public com.jme3.renderer.vulkan.mesh.VkMeshGpu getOrCreateMeshGpu(Mesh mesh) {
        return facade.getOrCreateMeshGpu(mesh);
    }

    public long meshGeneration() {
        return facade.meshGeneration();
    }

    public com.jme3.renderer.vulkan.resource.VkPushConstantLayout getPipelinePushConstantLayout(
            com.jme3.renderer.vulkan.pipeline.VkPipelineKey key) {
        return facade.getPipelinePushConstantLayout(key);
    }

    public com.jme3.renderer.vulkan.resource.VkBuffer getOrCreateInstanceBuffer(
            com.jme3.scene.VertexBuffer vb) {
        return facade.getOrCreateInstanceBuffer(vb);
    }

    public com.jme3.renderer.vulkan.resource.VkBuffer getDefaultVertexBuffer() {
        return facade.getDefaultVertexBuffer();
    }

    public void destroyMeshGpu(Mesh mesh) {
        facade.destroyMeshGpu(mesh);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture getOrCreateVkTexture(Texture tex) {
        return facade.getOrCreateVkTexture(tex);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture getWhiteTexture(int imageViewType) {
        return facade.getWhiteTexture(imageViewType);
    }

    public int getFramebufferWidth() {
        return facade.getFramebufferWidth();
    }

    public int getFramebufferHeight() {
        return facade.getFramebufferHeight();
    }

    public long getWindowHandle() {
        return facade.getWindowHandle();
    }

    public com.jme3.renderer.vulkan.descriptor.VulkanFrameDescriptors getFrameDescriptors(int frameIndex) {
        return facade.getFrameDescriptors(frameIndex);
    }

    public long getMaterialPoolGrowCount() {
        return facade.getMaterialPoolGrowCount();
    }

    public com.jme3.renderer.vulkan.resource.VkOffscreenTarget getOffscreen() {
        return facade.getOffscreen();
    }

    public com.jme3.texture.Texture2D getOffscreenJmeTex() {
        return facade.getOffscreenJmeTex();
    }

    public com.jme3.renderer.vulkan.shader.VulkanShaders getShaders() {
        return facade.getShaders();
    }

    public long getOrCreateSampler(Texture tex) {
        return facade.getOrCreateSampler(tex);
    }

    public long chooseSamplerForTex0(Texture jmeTex0) {
        return facade.chooseSamplerForTex0(jmeTex0);
    }

    public long chooseSamplerForLight(Texture jmeLight) {
        return facade.chooseSamplerForLight(jmeLight);
    }

    public com.jme3.renderer.vulkan.pipeline.PassKey getDefaultPassKey() {
        return facade.getDefaultPassKey();
    }

    public com.jme3.renderer.vulkan.pipeline.PassKey getPassKey(com.jme3.texture.FrameBuffer fb) {
        return facade.getPassKey(fb);
    }

    public com.jme3.renderer.vulkan.pipeline.PassKey getPassKey(
            com.jme3.texture.FrameBuffer fb, com.jme3.shader.Shader shader) {
        return facade.getPassKey(fb, shader);
    }

    /** 当前设备是否允许该 VkFormat 作为颜色附件（见 {@code VulkanRuntimeFacade#getPassKey}）。 */
    public boolean supportsColorAttachment(int vkFormat) {
        return facade.supportsColorAttachment(vkFormat);
    }

    public com.jme3.renderer.vulkan.resource.VkFrameBufferGpu getOrCreateFrameBufferGpu(
            com.jme3.texture.FrameBuffer fb) {
        return facade.getOrCreateFrameBufferGpu(fb);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture createInternalTexture(int w, int h, int vkFormat) {
        return facade.createInternalTexture(w, h, vkFormat);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture createInternalDepthTexture(int w, int h, int vkFormat) {
        return facade.createInternalDepthTexture(w, h, vkFormat);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture createInternalMultisampleColor(
            int w, int h, int vkFormat, int samples) {
        return facade.createInternalMultisampleColor(w, h, vkFormat, samples);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture createInternalMultisampleDepth(
            int w, int h, int vkFormat, int samples) {
        return facade.createInternalMultisampleDepth(w, h, vkFormat, samples);
    }

    public void destroyInternalTexture(com.jme3.renderer.vulkan.resource.VkTexture tex) {
        facade.destroyInternalTexture(tex);
    }

    /** 主窗口 MSAA 采样数（1 = 关闭）。 */
    public int mainSampleCount() {
        return facade.mainSampleCount();
    }

    public com.jme3.renderer.vulkan.resource.VkTexture getOrCreateMainMsaaColor(
            int frameIndex, int width, int height, int samples) {
        return facade.getOrCreateMainMsaaColor(frameIndex, width, height, samples);
    }

    public com.jme3.renderer.vulkan.resource.VkTexture getOrCreateMainMsaaDepth(
            int frameIndex, int width, int height, int samples) {
        return facade.getOrCreateMainMsaaDepth(frameIndex, width, height, samples);
    }

    public void destroyMainMsaaResources() {
        facade.destroyMainMsaaResources();
    }

    // ===== GPU 计时（Caps.GpuTimerQuery）=====

    /**
     * per-task GPU 计时器；设备不支持时间戳时返回 {@code null}
     * （此时 {@code VKRenderer} 不声明 {@code Caps.GpuTimerQuery}）。
     */
    public GpuTaskProfiler getTaskProfiler() {
        return s.taskProfiler;
    }

    public boolean hasGpuTimestamps() {
        return s.vk != null && s.vk.hasTimestampQueries();
    }

    public void beginGpuTimestamps(org.lwjgl.vulkan.VkCommandBuffer cmd, int frameIndex) {
        if (s.vk != null) {
            s.vk.beginFrameTimestamps(cmd, frameIndex);
        }
    }

    public void endGpuTimestamps(org.lwjgl.vulkan.VkCommandBuffer cmd, int frameIndex) {
        if (s.vk != null) {
            s.vk.endFrameTimestamps(cmd, frameIndex);
        }
    }

    public void collectGpuTimestamps(int frameIndex) {
        if (s.vk == null) {
            return;
        }
        if (s.taskProfiler != null) {
            s.taskProfiler.collect(frameIndex);
        }
        long nanos = s.vk.readFrameTimestamps(frameIndex);
        if (nanos > 0L) {
            s.stats.gpuFrameNanos = nanos;
        }
    }

    /**
     * 标记该 frame slot 的时间戳命令缓冲已经提交（{@code vkQueueSubmit} 成功之后调用），
     * 之后读取该 slot 的 query 才是合法用法。
     */
    public void markGpuTimestampsSubmitted(int frameIndex) {
        if (s.vk != null) {
            s.vk.markFrameTimestampsSubmitted(frameIndex);
        }
    }

    public long lastGpuFrameNanos() {
        return s.stats.gpuFrameNanos;
    }

    public com.jme3.texture.Image.Format getPreferredDepthFormat() {
        return facade.getPreferredDepthFormat();
    }

    public com.jme3.renderer.vulkan.resource.VkUboLayout getPipelineUboLayout(VkPipelineKey key) {
        return facade.getPipelineUboLayout(key);
    }

    public int getMinUniformBufferOffsetAlignment() {
        return facade.getMinUniformBufferOffsetAlignment();
    }

    public long allocDescriptorSetOnly(int frameIndex) {
        return facade.allocDescriptorSetOnly(frameIndex);
    }

    public long allocAndWriteDummySet1(int frameIndex, int bindingInSet1) {
        return facade.allocAndWriteDummySet1(frameIndex, bindingInSet1);
    }

    public long allocDescriptorSetByLayout(int frameIndex, long setLayout) {
        return facade.allocDescriptorSetByLayout(frameIndex, setLayout);
    }

    public void writeSingleImageToSet(long dstSet, int dstBinding,
            com.jme3.renderer.vulkan.resource.VkTexture tex, long sampler) {
        facade.writeSingleImageToSet(dstSet, dstBinding, tex, sampler);
    }

    public void writeSampledImageArray(long dstSet, int dstBinding,
            com.jme3.renderer.vulkan.resource.VkTexture[] textures) {
        facade.writeSampledImageArray(dstSet, dstBinding, textures);
    }

    public com.jme3.renderer.vulkan.reflection.ParamBindingPlan getPipelineParamBindingPlan(VkPipelineKey key) {
        return facade.getPipelineParamBindingPlan(key);
    }

    public boolean pipelineHasPushConstants(VkPipelineKey key) {
        return facade.pipelineHasPushConstants(key);
    }

    public int getPipelinePushConstantSize(VkPipelineKey key) {
        return facade.getPipelinePushConstantSize(key);
    }

    public void writeSingleBufferToSet(long dstSet, int dstBinding, long buffer, long offset, long range, boolean dynamic) {
        facade.writeSingleBufferToSet(dstSet, dstBinding, buffer, offset, range, dynamic);
    }

    /** C12：实例 SSBO 的 STORAGE_BUFFER_DYNAMIC 写（见 {@code VulkanDescriptors}）。 */
    public void writeStorageBufferDynamicToSet(long dstSet, int dstBinding, long buffer, long range) {
        facade.writeStorageBufferDynamicToSet(dstSet, dstBinding, buffer, range);
    }

    public PipelineDescriptorBindingPlan getPipelineBindingPlan(VkPipelineKey key) {
        return facade.getPipelineBindingPlan(key);
    }

    public void invalidateVkTexture(com.jme3.texture.Texture tex) {
        facade.invalidateVkTexture(tex);
    }

    /**
     * 局部更新纹理矩形（jME {@code Renderer.modifyTexture}）。
     *
     * @return false 表示不支持局部更新，调用方回退整图替换
     */
    public boolean modifyTexture(com.jme3.texture.Texture tex, com.jme3.texture.Image pixels,
            int x, int y) {
        return facade.modifyTexture(tex, pixels, x, y);
    }

    public void invalidateVkTextureByImage(com.jme3.texture.Image image) {
        facade.invalidateVkTextureByImage(image);
    }

    public void invalidateAllMeshGpu() {
        facade.invalidateAllMeshGpu();
    }

    public void invalidateMeshGpuByVertexBuffer(com.jme3.scene.VertexBuffer vb) {
        facade.invalidateMeshGpuByVertexBuffer(vb);
    }

    /**
     * 取（或创建）某个 mip/array-layer 的附件视图（cube face / 2D array slice）。
     */
    public long getAttachmentView(com.jme3.renderer.vulkan.resource.VkTexture tex,
            int mipLevel, int arrayLayer) {
        return facade.getAttachmentView(tex, mipLevel, arrayLayer);
    }

    /**
     * 每次绘制前同步 jME 侧的 Mesh 变更（原地更新或 buffer 被整体替换）。
     *
     * @param mesh 即将绘制的 mesh
     * @return 缓存条目仍有效时返回该 {@link com.jme3.renderer.vulkan.mesh.VkMeshGpu}；
     *         无条目或整网格重建后返回 null。
     */
    public com.jme3.renderer.vulkan.mesh.VkMeshGpu refreshMeshBuffers(com.jme3.scene.Mesh mesh) {
        return facade.refreshMeshBuffers(mesh);
    }

    public void deleteFrameBuffer(com.jme3.texture.FrameBuffer fb) {
        facade.deleteFrameBuffer(fb);
    }

    public void setCurrentFrameSlot(int frameIndex) {
        s.currentFrameSlot = frameIndex;
    }

    public int getCurrentFrameSlot() {
        return s.currentFrameSlot;
    }

    public void onFrameSlotBegin(int frameIndex) {
        if (s.deferredReleaseQueue != null) {
            s.deferredReleaseQueue.flushForFrame(frameIndex);
        }

        // 【显存泄漏修复】：重置当前帧槽位的 DescriptorPool�?
        if (s.frameDesc != null && frameIndex >= 0 && frameIndex < s.frameDesc.length) {
            if (s.frameDesc[frameIndex] != null) {
                s.frameDesc[frameIndex].beginFrame();
            }
        }
    }

    // �?facade delegates 区域新增�?
    public void setDefaultAnisotropicFilter(int level) {
        facade.setDefaultAnisotropicFilter(level);
    }

    public int getDefaultAnisotropicFilter() {
        return facade.getDefaultAnisotropicFilter();
    }

    public void updateBufferObjectData(com.jme3.shader.bufferobject.BufferObject bo) {
        facade.updateBufferObjectData(bo);
    }

    public void deleteBufferObject(com.jme3.shader.bufferobject.BufferObject bo) {
        facade.deleteBufferObject(bo);
    }

    public com.jme3.renderer.vulkan.resource.VkBuffer getOrCreateBufferObject(com.jme3.shader.bufferobject.BufferObject bo) {
        return facade.getOrCreateBufferObject(bo);
    }

    public void writeStorageBufferToSet(long dstSet, int dstBinding, long buffer, long offset, long range) {
        facade.writeStorageBufferToSet(dstSet, dstBinding, buffer, offset, range);
    }

    public void writeStorageImageToSet(long dstSet, int dstBinding, com.jme3.renderer.vulkan.resource.VkTexture tex) {
        facade.writeStorageImageToSet(dstSet, dstBinding, tex);
    }

    public com.jme3.renderer.vulkan.pipeline.VulkanPipeline getOrCreateComputePipeline(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key, String compSrc) {
        return facade.getOrCreateComputePipeline(key, compSrc);
    }

    public com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan getComputeBindingPlan(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key) {
        return facade.getComputeBindingPlan(key);
    }

    public com.jme3.renderer.vulkan.resource.VkUboLayout getPipelineUboLayoutForCompute(com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey key) {
        return facade.getPipelineUboLayoutForCompute(key);
    }

    public com.jme3.renderer.vulkan.resource.manager.BufferObjectManager getBufferObjectManager() {
        return s.getBufferObjectManager();
    }
}