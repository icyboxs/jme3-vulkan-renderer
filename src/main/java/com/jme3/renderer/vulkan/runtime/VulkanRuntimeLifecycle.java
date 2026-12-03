package com.jme3.renderer.vulkan.runtime;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.window.SdlWindow;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.render.VulkanCommands;
import com.jme3.renderer.vulkan.render.VulkanDescriptors;
import com.jme3.renderer.vulkan.render.VulkanFrameDriver;
import com.jme3.renderer.vulkan.pipeline.PassKey;
import com.jme3.renderer.vulkan.resource.*;
import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.resource.manager.VulkanDeferredReleaseQueue;
import com.jme3.renderer.vulkan.resource.manager.VulkanFrameBufferManager;
import com.jme3.renderer.vulkan.descriptor.VulkanMaterialDescriptors;
import com.jme3.renderer.vulkan.descriptor.VulkanFrameDescriptors;
import com.jme3.renderer.vulkan.resource.manager.VulkanMaterialManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanPipelineManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanRenderTargetManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanSamplerManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanTextureManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanBufferObjectManager;
import com.jme3.renderer.vulkan.resource.manager.VulkanFrameBufferManager;
import com.jme3.renderer.vulkan.shader.VulkanShaders;
import com.jme3.renderer.vulkan.swapchain.VulkanSwapchain;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_16_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_2_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_4_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_8_BIT;

public final class VulkanRuntimeLifecycle {

    private final VulkanRuntime owner;
    private final VulkanRuntimeState s;
    private final Logger log;
    private final boolean debug;

    public VulkanRuntimeLifecycle(VulkanRuntime owner, VulkanRuntimeState s, Logger log, boolean debug) {
        this.owner = owner;
        this.s = s;
        this.log = log;
        this.debug = s.settings.isGraphicsDebug() || VulkanRuntimeOptions.isValidationRequested();
    }

    // ==========================================
    // 【核心修改】：接收前端传递进来的原生 windowHandle
    // ==========================================
    public void init(long windowHandle) throws IOException {
        initWindow(windowHandle);
        initContextAndPassKey();
        initResources();
        initDescriptorsAndMaterials();
        initPipelineAndCommands();
        initRenderTargetsAndFrameDriver();
    }

    public void recreateSwapchain() {
        if (s.getRenderTargetManager() == null) {
            throw new IllegalStateException("renderTargetManager not initialized");
        }
        if (s.window == null) {
            return;
        }
        int fbW = s.window.fbWidth();
        int fbH = s.window.fbHeight();
        if (fbW <= 0 || fbH <= 0) {
            log.fine("[VulkanRuntime] recreateSwapchain skipped: framebuffer is zero-sized");
            s.reshapeRequested.set(true);
            return;
        }
        // C5：窗口 resize 后 surface extent 滞后于 SDL 尺寸（WSI 竞态）。用新尺寸立即重建会违反
        // VUID-VkSwapchainCreateInfoKHR-pNext-07781（imageExtent 超出驱动报告的边界）。推迟到
        // 下一帧重试，等驱动报告匹配的 extent——reshapeRequested 的既有机制保证不会丢。
        int[] bounds = s.vk.querySurfaceExtentBounds();
        if (bounds != null && (fbW < bounds[0] || fbH < bounds[1] || fbW > bounds[2] || fbH > bounds[3])) {
            log.fine("[VulkanRuntime] recreateSwapchain deferred: " + fbW + "x" + fbH
                    + " outside surface extent bounds [" + bounds[0] + ".." + bounds[2]
                    + ", " + bounds[1] + ".." + bounds[3] + "]");
            s.reshapeRequested.set(true);
            return;
        }
        log.fine("[VulkanRuntime] recreateSwapchain begin: " + fbW + "x" + fbH);
        s.getRenderTargetManager().recreate(fbW, fbH, s.mainFbSrgb);
        //Swapchain 重塑时，附带更新管线的默认格式与 MSAA 采样数
        refreshDefaultPassKey();
        if (s.getPipelineManager() != null) {
            s.getPipelineManager().setDefaultPassKey(s.defaultPassKey);
        }
        if (s.commands == null) {
            throw new IllegalStateException("commands not initialized");
        }
        VulkanSwapchain swapchain = s.getRenderTargetManager().getSwapchain();
        if (swapchain == null) {
            throw new IllegalStateException("swapchain not initialized after recreate");
        }
        s.commands.ensureForSwapchain(swapchain.getImageCount());
        // bench env-anchor 行需要实际 present mode（跨轮归因：present 成本对模式极敏感）。
        if (s.stats != null) {
            s.stats.swapchainPresentMode = swapchain.getPresentMode();
        }
        log.fine("[VulkanRuntime] recreateSwapchain done, images=" + swapchain.getImageCount()
                + ", presentMode=" + com.jme3.renderer.vulkan.context.VkContext.describePresentMode(swapchain.getPresentMode()));
    }

    public void cleanup() {
        cleanupManagersAndCaches();
        cleanupFrameAndTargets();
        cleanupShadersDescriptorsAndFactory();
        cleanupContextAndWindow();
    }

    // ==========================================
    // 【核心修改】：透传 windowHandle �?SdlWindow
    // ==========================================
    private void initWindow(long windowHandle) {
        // 注意：你需要去修改 SdlWindow.create 方法，给它增加一�?long windowHandle 参数�?
        // SdlWindow 不再执行 SDL_CreateWindow，而是直接包装这个传进来的 windowHandle�?
        // 只负责提�?fbWidth()、fbHeight() 等查询能力和回调挂载�?
        s.window = SdlWindow.create(windowHandle, s.settings.getWidth(), s.settings.getHeight(), s.settings.getTitle(), (fbW, fbH) -> {
            if (fbW > 0 && fbH > 0) {
                s.reshapeRequested.set(true);
                if (log.isLoggable(Level.FINE)) {
                    log.fine("[VulkanRuntime] framebuffer resize callback: " + fbW + "x" + fbH);
                }
            } else {
                log.fine("[VulkanRuntime] framebuffer resize callback: zero-sized, defer recreate");
            }
        });
        log.info("[Vulkan] window framebuffer size = " + s.window.fbWidth() + " x " + s.window.fbHeight());
    }

    private void initContextAndPassKey() {
        s.vk = new VkContext(debug);
        s.vk.init(s.window); // 这里内部应该会提�?s.window 包装�?windowHandle 去创�?Surface
        s.taskProfiler = GpuTaskProfiler.create(s.vk, VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT);
        //�?State 中的 defaultAnisotropicFilter 连接�?SamplerManager
        s.setSamplerManager(new VulkanSamplerManager(s.vk, () -> s.defaultAnisotropicFilter));
        refreshDefaultPassKey();
    }

    /**
     * 根据 {@code AppSettings.getSamples()} 与设备能力决定主窗口 MSAA 采样数，
     * 并同步 default pass 的 {@link PassKey}（管线按 samples 选择多重采样状态）。
     */
    private void refreshDefaultPassKey() {
        int samples = resolveMainSamples();
        s.mainSampleCount = samples;
        s.defaultPassKey = new PassKey(1, s.vk.getColorFormat(s.mainFbSrgb),
                s.vk.depthFormat(), toVkSampleCount(samples));
        if (s.getPipelineManager() != null) {
            s.getPipelineManager().setDefaultPassKey(s.defaultPassKey);
        }
    }

    private int resolveMainSamples() {
        int requested = s.settings.getSamples();
        if (requested <= 1) {
            return 1;
        }
        int deviceMax = s.vk.deviceLimits().maxSupportedSampleCount();
        int limit = Math.min(Math.min(requested, deviceMax), 8);
        if (limit < 2) {
            return 1;
        }
        return Math.max(2, Integer.highestOneBit(limit));
    }

    private static int toVkSampleCount(int samples) {
        switch (samples) {
            case 2:
                return VK_SAMPLE_COUNT_2_BIT;
            case 4:
                return VK_SAMPLE_COUNT_4_BIT;
            case 8:
                return VK_SAMPLE_COUNT_8_BIT;
            case 16:
                return VK_SAMPLE_COUNT_16_BIT;
            default:
                return VK_SAMPLE_COUNT_1_BIT;
        }
    }

    /**
     * 创建与 sampler 维度匹配的占位纹理。
     *
     * <p>PBR 等标准材质会无条件声明 {@code samplerCube}/{@code sampler3D}，
     * 如果统一用 2D 白图占位，会因 image view 类型与 SPIR-V 采样器类型不匹配而触发
     * Vulkan 校验错误。</p>
     */
    private void createWhiteFallbacks() {
        ByteBuffer white = memAlloc(4);
        try {
            white.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
            java.util.List<ByteBuffer> faces = new java.util.ArrayList<>(6);
            for (int i = 0; i < 6; i++) {
                faces.add(white.duplicate());
            }
            s.whiteCubeTex = s.rf.createTextureFromSlices(faces, 1, 1, 1,
                    VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_VIEW_TYPE_CUBE, null, 1);

            s.white3DTex = s.rf.createTextureFromSlices(
                    java.util.Collections.singletonList(white.duplicate()), 1, 1, 1,
                    VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_VIEW_TYPE_3D, null, 1);

            s.whiteArrayTex = s.rf.createTextureFromSlices(
                    java.util.Collections.singletonList(white.duplicate()), 1, 1, 1,
                    VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_VIEW_TYPE_2D_ARRAY, null, 1);
        } finally {
            memFree(white);
        }
    }

    private void initResources() {
        s.rf = new VkResourceFactory(s.vk);
        if (s.deferredReleaseQueue == null) {
            s.deferredReleaseQueue = new VulkanDeferredReleaseQueue();
        }
        s.setMeshManager(new VulkanMeshManager(
                s.rf,
                s.deferredReleaseQueue,
                owner::getCurrentFrameSlot
        ));
        ByteBuffer white = memAlloc(4);
        try {
            white.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
            // 【编译修复】：末尾传入 false，表示纯白占位贴图不需要做 ABGR 翻转
            s.whiteTex = s.rf.createTexture2DFromBuffer(white, 1, 1, VK_FORMAT_R8G8B8A8_UNORM);
        } finally {
            memFree(white);
        }
        createWhiteFallbacks();
        s.setTextureManager(new VulkanTextureManager(
                s.rf,
                s.whiteTex,
                s.deferredReleaseQueue,
                owner::getCurrentFrameSlot,
                () -> s.linearizeSrgbImages, // [新增] 传入动态开�?
                () -> { if (s.rendererStats != null) s.rendererStats.onNewTexture(); } // jME3 统计回调
        ));
        s.setFrameBufferManager(new VulkanFrameBufferManager(
                s.rf,
                s.deferredReleaseQueue,
                owner::getCurrentFrameSlot,
                () -> { if (s.rendererStats != null) s.rendererStats.onNewFrameBuffer(); } // jME3 统计回调
        ));

        // ===============================================
        // 实例�?SSBO 显存管理�?
        // ===============================================
        s.setBufferObjectManager(new VulkanBufferObjectManager(
                s.rf,
                s.deferredReleaseQueue,
                owner::getCurrentFrameSlot
        ));
    }

    private void initDescriptorsAndMaterials() {
        s.descriptors = new VulkanDescriptors(s.vk, s.rf, VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT, s.stats);
        s.descriptors.init(s.whiteTex);
        s.descriptors.setPerDrawAlignment(owner.getMinUniformBufferOffsetAlignment());
        s.materialDesc = new VulkanMaterialDescriptors(s.vk, 4096, s.stats);
        s.materialDesc.init();
        s.setMaterialManager(new VulkanMaterialManager(
                s.materialDesc, s.stats,
                owner::getOrCreateSampler, owner::getOrCreateVkTexture, owner::getOffscreenJmeTex,
                () -> s.whiteTex, VkDebugFlags.DISABLE_MATERIAL_CACHE
        ));
        int frames = VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT;
        int maxSetsPerFrame = 16384;
        int maxSamplersPerFrame = maxSetsPerFrame * 8;
        s.frameDesc = new VulkanFrameDescriptors[frames];
        for (int i = 0; i < frames; i++) {
            s.frameDesc[i] = new VulkanFrameDescriptors(s.vk, maxSetsPerFrame, maxSamplersPerFrame, s.stats);
            s.frameDesc[i].init();
        }
    }

    private void initPipelineAndCommands() throws IOException {
        s.shaders = new VulkanShaders(s.vk, s.stats);
        // 连接 jME3 统计回调：新 shader 创建时通知 Statistics
        s.shaders.setOnNewShaderCallback(
                () -> { if (s.rendererStats != null) s.rendererStats.onNewShader(); }
        );
        s.setPipelineManager(new VulkanPipelineManager(
                s.vk, s.shaders, s.defaultPassKey, s.stats
        ));
        s.getPipelineManager().init();
        s.commands = new VulkanCommands(s.vk);
        s.commands.init();
    }

    private void initRenderTargetsAndFrameDriver() {
        s.setRenderTargetManager(new VulkanRenderTargetManager(s.vk, s.rf, s.settings.isVSync()));
        s.getRenderTargetManager().init(s.window.fbWidth(), s.window.fbHeight(), s.mainFbSrgb);
        s.commands.ensureForSwapchain(s.getRenderTargetManager().getSwapchain().getImageCount());
        s.frameDriver = new VulkanFrameDriver(s.vk);
        s.frameDriver.init();

        s.lastTimeNs = System.nanoTime();
    }

    private void cleanupManagersAndCaches() {
        if (s.getTextureManager() != null) {
            s.getTextureManager().destroyCachedTextures();
            s.setTextureManager(null);
        }
        if (s.getMaterialManager() != null) {
            s.getMaterialManager().destroy();
            s.setMaterialManager(null);
        }
        if (s.materialDesc != null) {
            s.materialDesc.destroy();
            s.materialDesc = null;
        }
        if (s.getPipelineManager() != null) {
            s.getPipelineManager().destroy();
            s.setPipelineManager(null);
        }
        if (s.getMeshManager() != null) {
            s.getMeshManager().destroyAll();
            s.setMeshManager(null);
        }
        if (s.frameDesc != null) {
            for (VulkanFrameDescriptors fd : s.frameDesc) {
                if (fd != null) {
                    fd.destroy();
                }
            }
            s.frameDesc = null;
        }
        if (s.getFrameBufferManager() != null) {
            s.getFrameBufferManager().destroyAll();
            s.setFrameBufferManager(null);
        }
        if (s.getBufferObjectManager() != null) {
            s.getBufferObjectManager().destroyAll();
            s.setBufferObjectManager(null);
        }
        if (s.deferredReleaseQueue != null) {
            // destroyAll() 内部可能继续向队列投递资源，所以必须在最后统一 flush。
            s.deferredReleaseQueue.flushAll();
            s.deferredReleaseQueue = null;
        }
    }

    private void cleanupFrameAndTargets() {
        if (s.frameDriver != null) {
            s.frameDriver.destroy();
            s.frameDriver = null;
        }
        owner.destroyMainMsaaResources();
        if (s.commands != null) {
            s.commands.destroy();
            s.commands = null;
        }
        if (s.getRenderTargetManager() != null) {
            s.getRenderTargetManager().cleanup();
            s.setRenderTargetManager(null);
        }
    }

    private void cleanupShadersDescriptorsAndFactory() {
        if (s.shaders != null) {
            s.shaders.destroy();
            s.shaders = null;
        }
        if (s.descriptors != null) {
            s.descriptors.destroy();
            s.descriptors = null;
        }
        if (s.rf != null && s.whiteTex != null) {
            s.rf.destroyTexture(s.whiteTex);
            s.whiteTex = null;
        }
        if (s.rf != null && s.whiteCubeTex != null) {
            s.rf.destroyTexture(s.whiteCubeTex);
            s.whiteCubeTex = null;
        }
        if (s.rf != null && s.white3DTex != null) {
            s.rf.destroyTexture(s.white3DTex);
            s.white3DTex = null;
        }
        if (s.rf != null && s.whiteArrayTex != null) {
            s.rf.destroyTexture(s.whiteArrayTex);
            s.whiteArrayTex = null;
        }
        if (s.rf != null) {
            s.rf.destroy();
            s.rf = null;
        }
        if (s.getSamplerManager() != null) {
            s.getSamplerManager().destroy();
            s.setSamplerManager(null);
        }
    }

    private void cleanupContextAndWindow() {
        if (s.taskProfiler != null) {
            s.taskProfiler.destroy();
            s.taskProfiler = null;
        }
        if (s.vk != null) {
            VkContext vk = s.vk;
            vk.destroy();
            if (s.stats != null) {
                s.stats.pipelineCacheLoadedBytes = vk.pipelineCacheLoadedBytes();
                s.stats.pipelineCacheSavedBytes = vk.pipelineCacheSavedBytes();
            }
            s.vk = null;
        }
        if (s.window != null) {
            s.window = null; // 直接置空即可，销毁已交由 LwjglVulkanContext
        }
    }

    private VkContext vk() {
        return s.vk;
    }
}
