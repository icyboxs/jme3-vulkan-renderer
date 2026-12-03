package com.jme3.renderer.vulkan.runtime;


import com.jme3.renderer.vulkan.window.SdlWindow;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.render.VulkanCommands;
import com.jme3.renderer.vulkan.render.VulkanDescriptors;
import com.jme3.renderer.vulkan.render.VulkanFrameDriver;
import com.jme3.renderer.vulkan.pipeline.PassKey;
import com.jme3.renderer.vulkan.resource.manager.BufferObjectManager;
import com.jme3.renderer.vulkan.resource.manager.FrameBufferManager;
import com.jme3.renderer.vulkan.resource.manager.MaterialManager;
import com.jme3.renderer.vulkan.resource.manager.MeshManager;
import com.jme3.renderer.vulkan.resource.manager.PipelineManager;
import com.jme3.renderer.vulkan.resource.manager.RenderTargetManager;
import com.jme3.renderer.vulkan.resource.manager.SamplerManager;
import com.jme3.renderer.vulkan.resource.manager.TextureManager;
import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.resource.manager.VulkanDeferredReleaseQueue;
import com.jme3.renderer.vulkan.descriptor.VulkanFrameDescriptors;
import com.jme3.renderer.vulkan.descriptor.VulkanMaterialDescriptors;
import com.jme3.renderer.vulkan.shader.VulkanShaders;
import com.jme3.system.AppSettings;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Vulkan 运行时统一状态容器。
 *
 * <p>持有所有 Vulkan 子系统的引用（设备上下文、资源工厂、管理器、帧同步等），
 * 作为运行时各组件之间的数据共享中心。字段按功能分组排列。</p>
 *
 * <p>管理器字段通过 getter/setter 访问，以支持面向接口编程；其他公共字段直接访问。</p>
 */
public final class VulkanRuntimeState {

    public final AppSettings settings;
    public final AtomicBoolean reshapeRequested = new AtomicBoolean(false);

    public volatile boolean forceFixedUboLayout = false;

    public SdlWindow window;
    public VkContext vk;
    public VkResourceFactory rf;

    public VulkanDescriptors descriptors;
    public VulkanShaders shaders;
    public VulkanCommands commands;
    public VulkanFrameDriver frameDriver;

    public float angle = 0f;
    public long lastTimeNs = 0L;

    private MeshManager meshManager;
    public VkTexture whiteTex;
    /** 与 sampler 维度匹配的占位纹理，避免把 2D 视图绑到 samplerCube/3D/Array。 */
    public VkTexture whiteCubeTex;
    public VkTexture white3DTex;
    public VkTexture whiteArrayTex;
    private TextureManager textureManager;
    private FrameBufferManager frameBufferManager;
    public VulkanFrameDescriptors[] frameDesc;
    public VulkanMaterialDescriptors materialDesc;
    private MaterialManager materialManager;
    public PassKey defaultPassKey;
    private SamplerManager samplerManager;
    private PipelineManager pipelineManager;
    private RenderTargetManager renderTargetManager;
    private BufferObjectManager bufferObjectManager;

    public final VulkanRuntimeStats stats = new VulkanRuntimeStats();

    /**
     * 主窗口 MSAA 采样数（1 = 关闭）。由 {@code AppSettings.getSamples()} 与设备能力
     * 共同决定，默认 pass 的 {@code PassKey.samples} 必须与它一致。
     */
    public int mainSampleCount = 1;

    /** 主窗口 MSAA 附件缓存（按 frame slot；尺寸/采样数变化时重建）。 */
    public final VkTexture[] mainMsaaColor =
            new VkTexture[com.jme3.renderer.vulkan.render.VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT];
    public final VkTexture[] mainMsaaDepth =
            new VkTexture[com.jme3.renderer.vulkan.render.VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT];
    public int mainMsaaWidth;
    public int mainMsaaHeight;
    public int mainMsaaSamples;

    // jME3 引擎层统计对象，�?VKRenderer 注入，用于追踪渲染统计数�?
    public com.jme3.renderer.Statistics rendererStats;

    public VulkanDeferredReleaseQueue deferredReleaseQueue;
    public volatile int currentFrameSlot = 0;

    /**
     * per-task GPU 计时器（{@code Caps.GpuTimerQuery} 的后端实现）。
     * 设备不支持时间戳时为 {@code null}，此时不声明该 cap。
     */
    public GpuTaskProfiler taskProfiler;

    public boolean vsync = true; // 默认 true

    // --- sRGB 线性工作流控制开关 ---
    /** 主 framebuffer（swapchain）是否使用 sRGB 格式，即写屏时是否做 linear→sRGB 编码。 */
    public volatile boolean mainFbSrgb = false;
    /** 采样 sRGB 贴图时是否让硬件线性化（对应贴图的 _SRGB 格式）。 */
    public volatile boolean linearizeSrgbImages = false;

    public volatile int defaultAnisotropicFilter = 1;
    
    public VulkanRuntimeState(AppSettings settings) {
        this.settings = settings;
        this.vsync = settings.isVSync();

        // 与 jME3 的 GammaCorrection 设置同步（默认 true）。
        // jME 的 GL 后端在 LWJGL3 下把主 framebuffer 设成线性，再用 Blit.j3md 的
        // linearToSrgb 做最后编码；本后端直接使用 _SRGB swapchain，由硬件编码，
        // 两者在屏幕上等价，所以这里两个开关都跟随同一个设置。
        this.mainFbSrgb = settings.isGammaCorrection();
        this.linearizeSrgbImages = settings.isGammaCorrection();
    }

    // --- Getters (public) ---

    public MeshManager getMeshManager() {
        return meshManager;
    }

    public TextureManager getTextureManager() {
        return textureManager;
    }

    public PipelineManager getPipelineManager() {
        return pipelineManager;
    }

    public SamplerManager getSamplerManager() {
        return samplerManager;
    }

    public FrameBufferManager getFrameBufferManager() {
        return frameBufferManager;
    }

    public RenderTargetManager getRenderTargetManager() {
        return renderTargetManager;
    }

    public MaterialManager getMaterialManager() {
        return materialManager;
    }

    public BufferObjectManager getBufferObjectManager() {
        return bufferObjectManager;
    }

    // --- Setters (package-private, for lifecycle init) ---

    void setMeshManager(MeshManager mgr) {
        this.meshManager = mgr;
    }

    void setTextureManager(TextureManager mgr) {
        this.textureManager = mgr;
    }

    void setPipelineManager(PipelineManager mgr) {
        this.pipelineManager = mgr;
    }

    void setSamplerManager(SamplerManager mgr) {
        this.samplerManager = mgr;
    }

    void setFrameBufferManager(FrameBufferManager mgr) {
        this.frameBufferManager = mgr;
    }

    void setRenderTargetManager(RenderTargetManager mgr) {
        this.renderTargetManager = mgr;
    }

    void setMaterialManager(MaterialManager mgr) {
        this.materialManager = mgr;
    }

    void setBufferObjectManager(BufferObjectManager mgr) {
        this.bufferObjectManager = mgr;
    }
}
