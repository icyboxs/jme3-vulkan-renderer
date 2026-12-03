package com.jme3.renderer.vulkan.context;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.VulkanDeviceLimits;
import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.window.SdlWindow;

import java.nio.ByteBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.logging.Logger;

import static org.lwjgl.sdl.SDLVulkan.*;
import org.lwjgl.sdl.SDL;
import org.lwjgl.sdl.SDLError;
import static org.lwjgl.util.vma.Vma.vmaCreateAllocator;
import static org.lwjgl.util.vma.Vma.vmaDestroyAllocator;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import static org.lwjgl.vulkan.EXTDebugUtils.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;

import org.lwjgl.vulkan.KHRDynamicRendering;
import static org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeaturesKHR;

public final class VkContext {

    private static final Logger LOGGER = Logger.getLogger(VkContext.class.getName());

    private final boolean debug;
    private final boolean enableValidation;

    VkInstance instance;
    VkPhysicalDevice physicalDevice;
    VkDevice device;
    VkQueue queue;

    private long minUniformBufferOffsetAlignment = 256L;

    long surface;

    VkPhysicalDeviceMemoryProperties memProperties;

// --- 把 colorFormat 拆分为两种空间 ---
    private int colorFormatUnorm = VK_FORMAT_UNDEFINED;
    private int colorFormatSrgb = VK_FORMAT_UNDEFINED;
    /** UNORM 呈现格式对应的 colorspace（通常 SRGB_NONLINEAR）。 */
    private int colorSpaceUnorm = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
    /** SRGB 呈现格式对应的 colorspace（部分驱动上会和 UNORM 的不同）。 */
    private int colorSpaceSrgb = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;

    /**
     * Surface 能力（C5）：init() 里查询一次，instance 生命周期内静态。堆分配
     * （calloc），destroy() 释放——不能放 MemoryStack（init 的栈帧早就弹了）。
     */
    private VkSurfaceCapabilitiesKHR surfaceCaps;
    /** 驱动支持的 present mode 集合（VK_PRESENT_MODE_*_KHR 子集）。 */
    private int[] supportedPresentModes = new int[0];

    int depthFormat;

    /**
     * {@code VkFormat} → {@code optimalTilingFeatures()} 缓存（设备能力是静态的，
     * 每次建管线/建附件都查一遍没有必要）。{@code physicalDevice} 重建时清空。
     */
    private final java.util.Map<Integer, Integer> formatFeatures = new java.util.HashMap<>();

    int queueFamilyIndex = 0;

    // Validation / Debug Utils
    private long debugMessenger = VK_NULL_HANDLE;
    private VkDebugUtilsMessengerCallbackEXT debugCallback;
    private boolean debugUtilsEnabled = false;

    // 在 VkContext 类中添加字段
    private long vmaAllocator = VK_NULL_HANDLE;

    private float maxSamplerAnisotropy = 1.0f;
    private boolean samplerAnisotropyEnabled = false;
    private boolean fillModeNonSolidEnabled = false;
    private boolean wideLinesEnabled = false;
    private boolean tessellationShaderEnabled = false;
    private boolean geometryShaderEnabled = false;

    /** 设备能力快照，供 {@link com.jme3.renderer.vulkan.VulkanCaps} 声明 Caps/Limits。 */
    private VulkanDeviceLimits deviceLimits = VulkanDeviceLimits.conservativeDefaults();

    /** {@code VkPhysicalDeviceProperties.pipelineCacheUUID}，用于隔离不同驱动的管线缓存。 */
    private final byte[] pipelineCacheUuid = new byte[16];

    private long pipelineCache = VK_NULL_HANDLE;
    private com.jme3.renderer.vulkan.util.VulkanPipelineCacheStore pipelineCacheStore;
    private long pipelineCacheLoadedBytes;
    private long pipelineCacheSavedBytes;

    /** 每个 frame slot 一对时间戳查询。 */
    private static final int TIMESTAMP_SLOT_COUNT = 4;
    private long timestampQueryPool = VK_NULL_HANDLE;
    private long lastGpuFrameNanos;
    /**
     * 每个 slot 是否已经提交过一帧带时间戳的命令缓冲。
     *
     * <p>Query 必须先 {@code vkCmdResetQueryPool} 再写时间戳；而 reset 是在该 slot
     * 的帧录制时才写进命令缓冲的。首帧的 fence 是 {@code VK_FENCE_CREATE_SIGNALED_BIT}
     * 直接放行的，此时去读 query 就是读"从未 reset"的 query（VVL:
     * "query not reset"），所以每个 slot 的第一次读取必须跳过。</p>
     */
    private final boolean[] timestampSlotSubmitted = new boolean[TIMESTAMP_SLOT_COUNT];

    public VulkanDeviceLimits deviceLimits() {
        return deviceLimits;
    }

    /**
     * @return {@code VkPipelineCache} 句柄；{@code VK_NULL_HANDLE} 表示未启用持久化
     */
    public long pipelineCache() {
        return pipelineCache;
    }

    public long pipelineCacheLoadedBytes() {
        return pipelineCacheLoadedBytes;
    }

    public long pipelineCacheSavedBytes() {
        return pipelineCacheSavedBytes;
    }

    public float maxSamplerAnisotropy() {
        return maxSamplerAnisotropy;
    }

    public boolean isSamplerAnisotropyEnabled() {
        return samplerAnisotropyEnabled;
    }

    public boolean isFillModeNonSolidEnabled() {
        return fillModeNonSolidEnabled;
    }

    public boolean isWideLinesEnabled() {
        return wideLinesEnabled;
    }

    public boolean isTessellationShaderEnabled() {
        return tessellationShaderEnabled;
    }

    public boolean isGeometryShaderEnabled() {
        return geometryShaderEnabled;
    }

    // 添加获取方法
    public long vmaAllocator() {
        return vmaAllocator;
    }

    public VkContext(boolean debug) {
        this.debug = debug;
        this.enableValidation = debug || VulkanRuntimeOptions.isValidationRequested();
    }

    public void init(SdlWindow window) {
        try (MemoryStack stack = MemoryStack.stackPush()) {

            PointerBuffer requiredExtensions = org.lwjgl.sdl.SDLVulkan.SDL_Vulkan_GetInstanceExtensions();
            if (requiredExtensions == null) {
                throw new RuntimeException("SDL_Vulkan_GetInstanceExtensions failed: " + SDLError.SDL_GetError());
            }

            // ===== Instance: validation + debug utils =====
            // enableValidation 由 settings.isGraphicsDebug() 或 -Djme3.vulkan.validation=true 打开
            boolean useValidationLayer = false;
            if (enableValidation) {
                if (!isValidationLayerAvailable()) {
                    String message = "Validation layer VK_LAYER_KHRONOS_validation is not available. "
                            + "Install the Vulkan SDK (or the validation layer component) to get "
                            + "validation coverage.";
                    if (VulkanRuntimeOptions.isValidationRequired()) {
                        throw new IllegalStateException(message
                                + " Reason: -Djme3.vulkan.requireValidation=true");
                    }
                    LOGGER.warning(message);
                } else {
                    useValidationLayer = true;
                    LOGGER.info("[Vulkan] Validation layer enabled: VK_LAYER_KHRONOS_validation");
                }
            }

            boolean useDebugUtils = false;
            if (enableValidation) {
                if (!isInstanceExtensionSupported(VK_EXT_DEBUG_UTILS_EXTENSION_NAME)) {
                    String message = "Instance extension " + VK_EXT_DEBUG_UTILS_EXTENSION_NAME
                            + " is not available; Vulkan debug messenger disabled.";
                    if (VulkanRuntimeOptions.isValidationRequired()) {
                        throw new IllegalStateException(message
                                + " Reason: -Djme3.vulkan.requireValidation=true");
                    }
                    LOGGER.warning(message);
                } else {
                    useDebugUtils = true;
                }
            }
            debugUtilsEnabled = useDebugUtils;

            int extraExtCount = useDebugUtils ? 1 : 0;
            PointerBuffer instExt = stack.mallocPointer(requiredExtensions.remaining() + extraExtCount);
            instExt.put(requiredExtensions);
            if (useDebugUtils) {
                instExt.put(stack.UTF8(VK_EXT_DEBUG_UTILS_EXTENSION_NAME));
            }
            instExt.flip();

            PointerBuffer enabledLayers = null;

            if (useValidationLayer) {
                // 1. 先在栈上分配一个 UTF8 字符串，并获取它的地址
                ByteBuffer layerName = stack.UTF8("VK_LAYER_KHRONOS_validation");
                // 2. 在栈上分配一个包含该地址的 PointerBuffer
                enabledLayers = stack.mallocPointer(1);
                enabledLayers.put(layerName);
                enabledLayers.flip();
            }
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("JME_Vulkan"))
                    .pEngineName(stack.UTF8("jMonkeyEngine"))
                    .apiVersion(VK_API_VERSION_1_2);

            VkInstanceCreateInfo instCI = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(appInfo)
                    .ppEnabledExtensionNames(instExt);

            if (enabledLayers != null) {
                instCI.ppEnabledLayerNames(enabledLayers);
            }

            PointerBuffer pInst = stack.mallocPointer(1);
            int err = vkCreateInstance(instCI, null, pInst);

            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateInstance failed: " + err);
            }
            instance = new VkInstance(pInst.get(0), instCI);

            if (useDebugUtils) {
                createDebugMessenger();
                if (debugMessenger != VK_NULL_HANDLE) {
                    if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                        LOGGER.info("[Vulkan] Debug utils messenger enabled.");
                    }
                } else {
                    if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                        LOGGER.warning("[Vulkan] Debug utils messenger NOT created.");
                    }
                }
            }

            // ===== Surface =====
            LongBuffer pSurf = stack.mallocLong(1);
            // 【核心修复2】：从包装器 SdlWindow 中提取 windowHandle 指针
            if (!SDL_Vulkan_CreateSurface(window.getWindowHandle(), instance, null, pSurf)) {
                throw new RuntimeException("SDL_Vulkan_CreateSurface failed: " + SDLError.SDL_GetError());
            }
            surface = pSurf.get(0);

            // ===== Physical device =====
            IntBuffer pDevCount = stack.ints(0);
            int e1 = vkEnumeratePhysicalDevices(instance, pDevCount, null);
            if (e1 != VK_SUCCESS) {
                throw new RuntimeException("vkEnumeratePhysicalDevices(count) failed: " + e1);
            }
            if (pDevCount.get(0) == 0) {
                throw new RuntimeException("No Vulkan physical devices found");
            }

            // ===== Physical device selection =====
            int devCount = pDevCount.get(0);
            PointerBuffer pDevs = stack.mallocPointer(devCount);
            int e2 = vkEnumeratePhysicalDevices(instance, pDevCount, pDevs);
            if (e2 != VK_SUCCESS) {
                throw new RuntimeException("vkEnumeratePhysicalDevices(list) failed: " + e2);
            }

            // 按 GPU 类型评分选择最优设备（独立显卡 > 集成显卡 > 其他）
            physicalDevice = VkDeviceSelector.selectPhysicalDevice(instance, surface, pDevs, devCount);
            formatFeatures.clear();

            // 设备扩展硬检查（关键）
            VkDeviceSelector.requireDeviceExtension(physicalDevice, VK_KHR_SWAPCHAIN_EXTENSION_NAME);
            VkDeviceSelector.requireDeviceExtension(physicalDevice, KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);

            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc();
            vkGetPhysicalDeviceProperties(physicalDevice, props);
            VkPhysicalDeviceLimits deviceLimitsStruct = props.limits();
            minUniformBufferOffsetAlignment = deviceLimitsStruct.minUniformBufferOffsetAlignment();
            // per-object uniform 走 push constant：上限取设备值，但不超过 256（够放下 mat4+mat3）。
            // 默认关闭：当前基准里提交路径只占 ~1.5%，打开后测量不到收益。
            int pushConstantBudget = com.jme3.renderer.vulkan.VulkanRuntimeOptions.isPushConstantsEnabled()
                    ? Math.min(256, deviceLimitsStruct.maxPushConstantsSize())
                    : 0;
            com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.setMaxPushConstantBytes(pushConstantBudget);
            //查询硬件允许的最大各向异性过滤倍数
            maxSamplerAnisotropy = deviceLimitsStruct.maxSamplerAnisotropy();

            VkPhysicalDeviceFeatures supportedFeatures = VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(physicalDevice, supportedFeatures);
            tessellationShaderEnabled = supportedFeatures.tessellationShader();
            geometryShaderEnabled = supportedFeatures.geometryShader();

            deviceLimits = VulkanDeviceLimits.builder()
                    .device(props.deviceNameString(), props.vendorID(), props.deviceID(),
                            props.apiVersion(), props.driverVersion())
                    .imageDimensions(deviceLimitsStruct.maxImageDimension2D(),
                            deviceLimitsStruct.maxImageDimension3D(),
                            deviceLimitsStruct.maxImageDimensionCube())
                    .maxImageArrayLayers(deviceLimitsStruct.maxImageArrayLayers())
                    .maxColorAttachments(deviceLimitsStruct.maxColorAttachments())
                    .maxFramebufferSize(deviceLimitsStruct.maxFramebufferWidth(),
                            deviceLimitsStruct.maxFramebufferHeight())
                    .bufferRanges(deviceLimitsStruct.maxUniformBufferRange(),
                            clampUnsignedToInt(deviceLimitsStruct.maxStorageBufferRange()))
                    .vertexInputs(deviceLimitsStruct.maxVertexInputAttributes(),
                            deviceLimitsStruct.maxVertexInputBindings())
                    .maxVertexOutputComponents(deviceLimitsStruct.maxVertexOutputComponents())
                    .descriptorsPerStage(deviceLimitsStruct.maxPerStageDescriptorSamplers(),
                            deviceLimitsStruct.maxPerStageDescriptorUniformBuffers(),
                            deviceLimitsStruct.maxPerStageDescriptorStorageBuffers())
                    .maxPushConstantsSize(deviceLimitsStruct.maxPushConstantsSize())
                    .framebufferSampleCounts(deviceLimitsStruct.framebufferColorSampleCounts(),
                            deviceLimitsStruct.framebufferDepthSampleCounts())
                    .maxSamplerAnisotropy(deviceLimitsStruct.maxSamplerAnisotropy())
                    .minBufferOffsetAlignment(
                            (int) deviceLimitsStruct.minUniformBufferOffsetAlignment(),
                            (int) deviceLimitsStruct.minStorageBufferOffsetAlignment())
                    .timestamps(deviceLimitsStruct.timestampPeriod(),
                            deviceLimitsStruct.timestampComputeAndGraphics() ? 64 : 0)
                    .shaderStages(tessellationShaderEnabled, geometryShaderEnabled)
                    .maxTessellationPatchSize(deviceLimitsStruct.maxTessellationPatchSize())
                    .build();
            // Layer 3（C8 spike）：flat-instance varying 的预算判断对着真数。Vulkan 对 VS 输出
            // 只约束**分量数**（maxVertexOutputComponents，规格没有 maxVertexOutputAttributes）；
            // 输入 attribute 与输出 varying 是两个独立 interface 空间、不共用 location——输出
            // location 数只是隐式受 maxVertexOutputComponents/4（每 location ≤ 4 分量）限制，并
            // 与 FS 侧 maxFragmentInputComponents 配对；输入侧上限才是 maxVertexInputAttributes。
            // 所以这里打的就是分量预算。device limits 独立成行，不混进 surface caps
            //（那是 VkSurfaceCapabilitiesKHR 的家）。
            LOGGER.info("[Vulkan] device limits: maxVertexOutputComponents=" + deviceLimits.maxVertexOutputComponents);
            // C10: the flat-instance varying budget gate in VulkanShaderNormalizer reads the
            // real number (fallback default 64 only applies before device creation).
            com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.setMaxVertexOutputComponents(
                    deviceLimits.maxVertexOutputComponents);
            // C12 设备门：合并路径的动态偏移全部落在 256B 对齐的环槽上；若设备要求更大的
            // storage 对齐，autoInstance 必须整体关闭（启动 WARNING，不静默）。
            if (com.jme3.renderer.vulkan.VulkanRuntimeOptions.isAutoInstanceEnabled()
                    && deviceLimitsStruct.minStorageBufferOffsetAlignment() > 256L) {
                com.jme3.renderer.vulkan.VulkanRuntimeOptions.forceDisableAutoInstance();
                LOGGER.warning("[Vulkan] autoInstance disabled: minStorageBufferOffsetAlignment="
                        + deviceLimitsStruct.minStorageBufferOffsetAlignment()
                        + " > per-draw ring alignment 256");
            }
            ByteBuffer cacheUuid = props.pipelineCacheUUID();
            for (int i = 0; i < pipelineCacheUuid.length; i++) {
                pipelineCacheUuid[i] = cacheUuid.get(i);
            }
            props.free();

            VkPhysicalDeviceFeatures enabledFeatures = VkPhysicalDeviceFeatures.calloc(stack);
            if (supportedFeatures.samplerAnisotropy()) {
                enabledFeatures.samplerAnisotropy(true);
                samplerAnisotropyEnabled = true;
            }
            // wireframe 需要 fillModeNonSolid；lineWidth > 1 需要 wideLines。
            fillModeNonSolidEnabled = supportedFeatures.fillModeNonSolid();
            wideLinesEnabled = supportedFeatures.wideLines();
            if (fillModeNonSolidEnabled) {
                enabledFeatures.fillModeNonSolid(true);
            }
            if (wideLinesEnabled) {
                enabledFeatures.wideLines(true);
            }
            if (tessellationShaderEnabled) {
                enabledFeatures.tessellationShader(true);
            }
            if (geometryShaderEnabled) {
                enabledFeatures.geometryShader(true);
            }

            queueFamilyIndex = VkDeviceSelector.findQueueFamilyIndex(physicalDevice, surface);
            if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                LOGGER.info("[Vulkan] Queue family index: " + queueFamilyIndex);
            }

            // ===== Logical device =====
            VkDeviceQueueCreateInfo.Buffer qCI = VkDeviceQueueCreateInfo.calloc(1, stack);
            qCI.get(0)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(queueFamilyIndex)
                    .pQueuePriorities(stack.floats(1.0f));

            PointerBuffer devExt = stack.pointers(
                    stack.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME),
                    stack.UTF8(KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME)
            );

            VkPhysicalDeviceDynamicRenderingFeaturesKHR dyn
                    = VkPhysicalDeviceDynamicRenderingFeaturesKHR.calloc(stack)
                            .sType(KHRDynamicRendering.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES_KHR)
                            .dynamicRendering(true);

            VkDeviceCreateInfo dCI = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pNext(dyn.address())
                    .pQueueCreateInfos(qCI)
                    .ppEnabledExtensionNames(devExt)
                    .pEnabledFeatures(enabledFeatures);

            PointerBuffer pDev = stack.mallocPointer(1);
            int dErr = vkCreateDevice(physicalDevice, dCI, null, pDev);
            if (dErr != VK_SUCCESS) {
                throw new RuntimeException("vkCreateDevice failed: " + dErr);
            }
            device = new VkDevice(pDev.get(0), physicalDevice, dCI);

            // VkPipelineCache：越早创建，后续所有管线创建都能受益
            initPipelineCache();
            initTimestampQueries();

            // 逻辑设备创建成功后才分配 memProperties，避免异常路径下的原生内存泄漏
            memProperties = VkPhysicalDeviceMemoryProperties.calloc();
            vkGetPhysicalDeviceMemoryProperties(physicalDevice, memProperties);

            PointerBuffer pQ = stack.mallocPointer(1);
            vkGetDeviceQueue(device, queueFamilyIndex, 0, pQ);
            queue = new VkQueue(pQ.get(0), device);

            // Dynamic Rendering 函数指针检查（兼容旧版 LWJGL）
            long fpBeginRendering = vkGetDeviceProcAddr(device, "vkCmdBeginRenderingKHR");
            long fpEndRendering = vkGetDeviceProcAddr(device, "vkCmdEndRenderingKHR");

            // 某些实现可能暴露 core 1.3 名称，再补查一次
            if (fpBeginRendering == 0L) {
                fpBeginRendering = vkGetDeviceProcAddr(device, "vkCmdBeginRendering");
            }
            if (fpEndRendering == 0L) {
                fpEndRendering = vkGetDeviceProcAddr(device, "vkCmdEndRendering");
            }

            if (fpBeginRendering == 0L || fpEndRendering == 0L) {
                throw new IllegalStateException(
                        "Dynamic Rendering function pointers not loaded: begin=" + fpBeginRendering
                        + ", end=" + fpEndRendering
                        + " (checked KHR and core names)"
                );
            }

            if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                LOGGER.info("[Vulkan] DynamicRendering function pointers loaded: begin="
                        + fpBeginRendering + ", end=" + fpEndRendering);
            }

            // ===== Surface format =====
            IntBuffer pFCount = stack.ints(0);
            int sf0 = vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice, surface, pFCount, null);
            if (sf0 != VK_SUCCESS) {
                throw new RuntimeException("vkGetPhysicalDeviceSurfaceFormatsKHR(count) failed: " + sf0);
            }

            int formatCount = pFCount.get(0);
            if (formatCount == 0) {
                throw new RuntimeException("No surface formats available");
            }

            VkSurfaceFormatKHR.Buffer surfFormats = VkSurfaceFormatKHR.calloc(formatCount, stack);
            int sf1 = vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice, surface, pFCount, surfFormats);
            if (sf1 != VK_SUCCESS) {
                throw new RuntimeException("vkGetPhysicalDeviceSurfaceFormatsKHR(list) failed: " + sf1);
            }

            // 探测物理设备支持的 UNORM 和 SRGB 格式
            colorFormatUnorm = VK_FORMAT_B8G8R8A8_UNORM;
            colorFormatSrgb = VK_FORMAT_B8G8R8A8_SRGB;

            if (formatCount == 1 && surfFormats.get(0).format() == VK_FORMAT_UNDEFINED) {
                // UNDEFINED 表示显卡支持任意格式，使用上方默认值
                // colorSpace 取第一个格式的（通常为 SRGB_NONLINEAR）
                colorSpaceUnorm = surfFormats.get(0).colorSpace();
                colorSpaceSrgb = surfFormats.get(0).colorSpace();
            } else {
                boolean foundUnorm = false;
                boolean foundSrgb = false;
                // 记录实际选用格式的索引，用于匹配对应的 colorSpace
                int unormIndex = 0;
                int srgbIndex = 0;
                for (int i = 0; i < formatCount; i++) {
                    int fmt = surfFormats.get(i).format();
                    if (!foundUnorm && (fmt == VK_FORMAT_B8G8R8A8_UNORM || fmt == VK_FORMAT_R8G8B8A8_UNORM)) {
                        colorFormatUnorm = fmt;
                        foundUnorm = true;
                        unormIndex = i;
                    }
                    if (!foundSrgb && (fmt == VK_FORMAT_B8G8R8A8_SRGB || fmt == VK_FORMAT_R8G8B8A8_SRGB)) {
                        colorFormatSrgb = fmt;
                        foundSrgb = true;
                        srgbIndex = i;
                    }
                }
                // 兜底：不支持对应格式时取第一个
                if (!foundUnorm) {
                    colorFormatUnorm = surfFormats.get(0).format();
                }
                if (!foundSrgb) {
                    colorFormatSrgb = colorFormatUnorm;
                }
                colorSpaceUnorm = surfFormats.get(foundUnorm ? unormIndex : 0).colorSpace();
                colorSpaceSrgb = foundSrgb
                        ? surfFormats.get(srgbIndex).colorSpace()
                        : colorSpaceUnorm;
            }

            // 主窗口呈现格式是伽马校正链路的关键：_SRGB 由硬件负责 linear→sRGB 编码，
            // 缺少它时画面会整体偏暗。这里把实际选中的格式与 colorspace 打出来，
            // 方便通过日志（含 gpuSmoke 的日志）确认走的是哪条路径。
            LOGGER.info("[Vulkan] present format: unorm=" + describeFormat(colorFormatUnorm)
                    + ", srgb=" + describeFormat(colorFormatSrgb));
            if (colorFormatSrgb == colorFormatUnorm) {
                LOGGER.warning("[Vulkan] surface has no *_SRGB format; gamma-corrected output "
                        + "is unavailable and the image will look darker than the GL backend. "
                        + "present=" + describeFormat(colorFormatUnorm));
            }

            // ===== Surface 能力与 present modes（C5）=====
            // 查询点放在设备创建之后、init() 内：surface caps 在 instance 生命周期内静态，
            // recreate()（resize 会反复调）不得再查。堆分配，destroy() 释放。
            surfaceCaps = VkSurfaceCapabilitiesKHR.calloc();
            int scErr = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physicalDevice, surface, surfaceCaps);
            if (scErr != VK_SUCCESS) {
                throw new RuntimeException("vkGetPhysicalDeviceSurfaceCapabilitiesKHR failed: " + scErr);
            }

            IntBuffer pModeCount = stack.ints(0);
            int pm0 = vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice, surface, pModeCount, null);
            if (pm0 != VK_SUCCESS) {
                throw new RuntimeException("vkGetPhysicalDeviceSurfacePresentModesKHR(count) failed: " + pm0);
            }
            int modeCount = pModeCount.get(0);
            if (modeCount <= 0) {
                // 病态但合法：驱动报 0 个模式。不能 mallocInt(1) 读未初始化内存（会凭空
                // "支持"某个随机 mode），按 spec 兜底为仅 FIFO。
                LOGGER.warning("[Vulkan] driver reported zero present modes; assuming FIFO only");
                supportedPresentModes = new int[]{VK_PRESENT_MODE_FIFO_KHR};
            } else {
                IntBuffer pModes = stack.mallocInt(modeCount);
                int pm1 = vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice, surface, pModeCount, pModes);
                if (pm1 != VK_SUCCESS) {
                    throw new RuntimeException("vkGetPhysicalDeviceSurfacePresentModesKHR(list) failed: " + pm1);
                }
                supportedPresentModes = new int[modeCount];
                for (int i = 0; i < modeCount; i++) {
                    supportedPresentModes[i] = pModes.get(i);
                }
            }

            // 启动日志：swapchain 合规四要素 + present mode 全集（C5 §4.3）。
            LOGGER.info("[Vulkan] surface caps: minImageCount=" + surfaceCaps.minImageCount()
                    + ", maxImageCount=" + (surfaceCaps.maxImageCount() == 0 ? "unbounded" : surfaceCaps.maxImageCount())
                    + ", currentTransform=0x" + Integer.toHexString(surfaceCaps.currentTransform())
                    + (surfaceCaps.currentTransform() != VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                            ? "  <-- NON-IDENTITY: imageExtent/viewport logic not adapted yet, see C5 plan §4.2" : "")
                    + ", supportedUsageFlags=0x" + Long.toHexString(surfaceCaps.supportedUsageFlags())
                    + ", presentModes=[" + describeModes(supportedPresentModes) + "]");

            // 按优先级逐个查询 GPU 是否支持，确保兼容桌面/移动各类硬件
            depthFormat = VkDeviceSelector.selectDepthFormat(physicalDevice);
            // ==== [新增] 初始化 VMA Allocator ====
            VmaVulkanFunctions vulkanFunctions = VmaVulkanFunctions.calloc(stack)
                    .set(instance, device);

            VmaAllocatorCreateInfo allocatorInfo = VmaAllocatorCreateInfo.calloc(stack)
                    .physicalDevice(physicalDevice)
                    .device(device)
                    .instance(instance)
                    .pVulkanFunctions(vulkanFunctions)
                    .vulkanApiVersion(VK_API_VERSION_1_2);

            PointerBuffer pAllocator = stack.mallocPointer(1);
            int vmaErr = vmaCreateAllocator(allocatorInfo, pAllocator);
            if (vmaErr != VK_SUCCESS) {
                throw new RuntimeException("Failed to create VMA allocator: " + vmaErr);
            }
            vmaAllocator = pAllocator.get(0);
            if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                LOGGER.info("[Vulkan] VMA Allocator initialized.");
            }
        }
    }

    /**
     * 等待设备空闲。
     *
     * @return {@code vkDeviceWaitIdle} 的 {@code VkResult}；设备已丢失时返回
     *         {@link VK10#VK_ERROR_DEVICE_LOST}，调用方应跳过后续 destroy。
     */
    public int waitIdle() {
        if (device == null) {
            return VK_SUCCESS;
        }
        int err = vkDeviceWaitIdle(device);
        if (err != VK_SUCCESS) {
            LOGGER.warning("[Vulkan] vkDeviceWaitIdle failed: " + err
                    + " (device=" + deviceLimits.deviceName + ")");
        }
        return err;
    }

    /**
     * 创建 {@code VkPipelineCache}，并从用户缓存目录载入上次的 blob。
     * 任何失败都降级为「不持久化」，不影响渲染。
     */
    private void initPipelineCache() {
        try {
            pipelineCacheStore = com.jme3.renderer.vulkan.util.VulkanPipelineCacheStore.open(
                    deviceLimits.vendorId, deviceLimits.deviceId, pipelineCacheUuid);
        } catch (RuntimeException e) {
            LOGGER.warning("VkPipelineCache store unavailable: " + e.getMessage());
            pipelineCacheStore = null;
        }
        if (pipelineCacheStore == null) {
            return;
        }

        byte[] initialData = pipelineCacheStore.load();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo ci = VkPipelineCacheCreateInfo.calloc(stack)
                    .sType$Default();
            ByteBuffer initial = null;
            if (initialData != null) {
                initial = ByteBuffer.allocateDirect(initialData.length);
                initial.put(initialData).flip();
                ci.pInitialData(initial);
            }
            LongBuffer pCache = stack.mallocLong(1);
            int err = vkCreatePipelineCache(device, ci, null, pCache);
            if (err != VK_SUCCESS) {
                LOGGER.warning("vkCreatePipelineCache failed (" + err
                        + "); pipelines will be recompiled without a cache.");
                pipelineCacheStore.close();
                pipelineCacheStore = null;
                return;
            }
            pipelineCache = pCache.get(0);
            pipelineCacheLoadedBytes = initialData == null ? 0 : initialData.length;
            LOGGER.info("[Vulkan] VkPipelineCache ready (loaded " + pipelineCacheLoadedBytes
                    + " bytes from " + pipelineCacheStore.file() + ")");
        }
    }

    /**
     * 把 {@code VkPipelineCache} 写盘并销毁。
     */
    private void destroyPipelineCache() {
        if (pipelineCache != VK_NULL_HANDLE) {
            if (device != null && pipelineCacheStore != null) {
                savePipelineCache();
            }
            if (device != null) {
                vkDestroyPipelineCache(device, pipelineCache, null);
            }
            pipelineCache = VK_NULL_HANDLE;
        }
        if (pipelineCacheStore != null) {
            pipelineCacheStore.close();
            pipelineCacheStore = null;
        }
    }

    private void savePipelineCache() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pSize = stack.mallocPointer(1);
            int err = vkGetPipelineCacheData(device, pipelineCache, pSize, null);
            if (err != VK_SUCCESS || pSize.get(0) <= 0L) {
                return;
            }
            int cacheBytes = (int) pSize.get(0);
            ByteBuffer data = ByteBuffer.allocateDirect(cacheBytes);
            err = vkGetPipelineCacheData(device, pipelineCache, pSize, data);
            if (err != VK_SUCCESS) {
                LOGGER.warning("vkGetPipelineCacheData failed (" + err + ").");
                return;
            }
            // LWJGL 直接写 native 地址，不推进 ByteBuffer 的 position，这里显式给出窗口
            data.position(0);
            data.limit(cacheBytes);
            pipelineCacheStore.save(data);
            pipelineCacheSavedBytes = pipelineCacheStore.savedBytes();
        }
    }

    /**
     * 创建 {@code VkQueryPool}（每个 frame slot 一对时间戳查询），供
     * {@code Caps.GpuTimerQuery} 使用。设备不支持 timestamp 时静默跳过。
     */
    private void initTimestampQueries() {
        if (deviceLimits.timestampValidBits <= 0 || deviceLimits.timestampPeriod <= 0f) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkQueryPoolCreateInfo ci = VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP)
                    .queryCount(TIMESTAMP_SLOT_COUNT * 2);
            LongBuffer pPool = stack.mallocLong(1);
            int err = vkCreateQueryPool(device, ci, null, pPool);
            if (err != VK_SUCCESS) {
                LOGGER.warning("vkCreateQueryPool failed (" + err
                        + "); Caps.GpuTimerQuery will not be declared.");
                return;
            }
            timestampQueryPool = pPool.get(0);
            // 新建的 query 全部处于"未 reset"状态，清掉旧池遗留的提交标记。
            java.util.Arrays.fill(timestampSlotSubmitted, false);
            LOGGER.info("[Vulkan] Timestamp queries ready (period=" + deviceLimits.timestampPeriod
                    + " ns, bits=" + deviceLimits.timestampValidBits + ")");
        }
    }

    public boolean hasTimestampQueries() {
        return timestampQueryPool != VK_NULL_HANDLE;
    }

    /**
     * 在录制开始时重置本 slot 的两个查询并写入起始时间戳。
     */
    public void beginFrameTimestamps(org.lwjgl.vulkan.VkCommandBuffer cmd, int slot) {
        if (!hasTimestampQueries()) {
            return;
        }
        int base = timestampBase(slot);
        vkCmdResetQueryPool(cmd, timestampQueryPool, base, 2);
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, timestampQueryPool, base);
    }

    /**
     * 在录制结束前写入结束时间戳。
     */
    public void endFrameTimestamps(org.lwjgl.vulkan.VkCommandBuffer cmd, int slot) {
        if (!hasTimestampQueries()) {
            return;
        }
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                timestampQueryPool, timestampBase(slot) + 1);
    }

    /**
     * 记录某 slot 的时间戳命令缓冲已经提交。
     *
     * <p>必须在 {@code vkQueueSubmit} 返回成功之后调用：这样该 slot 的下一次
     * {@link #readFrameTimestamps(int)}（发生在等待该 slot 的 fence 之后）读到的
     * query 一定已经 reset + 写入并执行完成。</p>
     */
    public void markFrameTimestampsSubmitted(int slot) {
        if (!hasTimestampQueries()) {
            return;
        }
        timestampSlotSubmitted[Math.floorMod(slot, TIMESTAMP_SLOT_COUNT)] = true;
    }

    /**
     * 读取某 slot 上一次已完成的 GPU 帧耗时；数据未就绪时返回 0。
     *
     * <p>该 slot 还没有提交过带时间戳的帧时直接返回 0：此时 query 尚未
     * {@code vkCmdResetQueryPool}，读取它属于 API 误用（validation layer 会报
     * "query not reset"），首次出现的时机就是启动后的前两帧。</p>
     */
    public long readFrameTimestamps(int slot) {
        if (!hasTimestampQueries()) {
            return 0L;
        }
        if (!timestampSlotSubmitted[Math.floorMod(slot, TIMESTAMP_SLOT_COUNT)]) {
            return 0L;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer data = stack.mallocLong(2);
            int err = vkGetQueryPoolResults(device, timestampQueryPool, timestampBase(slot), 2,
                    data, 8L, VK_QUERY_RESULT_64_BIT);
            if (err != VK_SUCCESS) {
                return 0L;
            }
            long delta = data.get(1) - data.get(0);
            if (delta <= 0L) {
                return 0L;
            }
            long nanos = (long) (delta * deviceLimits.timestampPeriod);
            lastGpuFrameNanos = nanos;
            return nanos;
        }
    }

    public long lastGpuFrameNanos() {
        return lastGpuFrameNanos;
    }

    private static int timestampBase(int slot) {
        return Math.floorMod(slot, TIMESTAMP_SLOT_COUNT) * 2;
    }

    public void destroy() {
        // 先把管线缓存落盘，再销毁设备
        destroyPipelineCache();

        if (timestampQueryPool != VK_NULL_HANDLE && device != null) {
            vkDestroyQueryPool(device, timestampQueryPool, null);
            timestampQueryPool = VK_NULL_HANDLE;
            java.util.Arrays.fill(timestampSlotSubmitted, false);
        }

        // [新增] 销毁 VMA Allocator
        if (vmaAllocator != VK_NULL_HANDLE) {
            vmaDestroyAllocator(vmaAllocator);
            vmaAllocator = VK_NULL_HANDLE;
        }
        if (device != null) {
            vkDestroyDevice(device, null);
            device = null;
        }

        if (debugMessenger != VK_NULL_HANDLE && instance != null) {
            vkDestroyDebugUtilsMessengerEXT(instance, debugMessenger, null);
            debugMessenger = VK_NULL_HANDLE;
        }

        if (debugCallback != null) {
            debugCallback.free();
            debugCallback = null;
        }

        if (surface != 0 && instance != null) {
            vkDestroySurfaceKHR(instance, surface, null);
            surface = 0;
        }

        if (instance != null) {
            vkDestroyInstance(instance, null);
            instance = null;
        }

        if (memProperties != null) {
            memProperties.free();
            memProperties = null;
        }

        if (surfaceCaps != null) {
            surfaceCaps.free();
            surfaceCaps = null;
        }
    }

    public VkDevice device() {
        return device;
    }

    public VkPhysicalDevice physicalDevice() {
        return physicalDevice;
    }

    public VkInstance instance() {
        return instance;
    }

    public VkQueue queue() {
        return queue;
    }

    public long surface() {
        return surface;
    }

    public int queueFamilyIndex() {
        return queueFamilyIndex;
    }

    public int getColorFormat(boolean srgb) {
        return srgb ? colorFormatSrgb : colorFormatUnorm;
    }

    /** 呈现格式对应的 colorspace，与 {@link #getColorFormat(boolean)} 保持一致。 */
    public int colorSpace(boolean srgb) {
        return srgb ? colorSpaceSrgb : colorSpaceUnorm;
    }

    /** Surface 能力（init() 查询一次）；未初始化时为 null。 */
    public VkSurfaceCapabilitiesKHR surfaceCaps() {
        return surfaceCaps;
    }

    /**
     * 现查 surface extent 边界（仅 resize 路径使用）。
     *
     * <p>窗口 resize 后，init() 缓存的 caps 是<b>旧尺寸</b>：SDL 可能已报告新大小、
     * 而驱动的 currentExtent/minImageExtent/maxImageExtent 还没跟上（WSI 竞态）。
     * 此时立即用新尺寸重建交换链会违反 VUID-VkSwapchainCreateInfoKHR-pNext-07781。
     * resize 是低频路径，现查一次的成本可忽略。</p>
     *
     * @return {@code {minW, minH, maxW, maxH}}；surface 未就绪或查询失败返回 null
     */
    public int[] querySurfaceExtentBounds() {
        if (surface == 0 || physicalDevice == null) {
            return null;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.calloc(stack);
            int err = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physicalDevice, surface, caps);
            if (err != VK_SUCCESS) {
                return null;
            }
            return new int[]{caps.minImageExtent().width(), caps.minImageExtent().height(),
                    caps.maxImageExtent().width(), caps.maxImageExtent().height()};
        }
    }

    /** 驱动支持的 present mode 集合。 */
    public int[] supportedPresentModes() {
        return supportedPresentModes;
    }

    private static boolean hasMode(int[] modes, int wanted) {
        for (int m : modes) {
            if (m == wanted) {
                return true;
            }
        }
        return false;
    }

    /**
     * 选择 present mode（C5）。优先级：
     * <ol>
     *   <li>{@code -Djme3.vulkan.present=fifo|mailbox|immediate} 显式覆盖（A/B 用；
     *       请求的模式不受支持时 WARNING 并回落到默认链）；</li>
     *   <li>vsync → {@code FIFO}（spec 保证所有实现都支持）；</li>
     *   <li>非 vsync → {@code IMMEDIATE}，不支持则 {@code MAILBOX}，再不行 {@code FIFO}。</li>
     * </ol>
     */
    public int choosePresentMode(boolean vsync) {
        String override = System.getProperty("jme3.vulkan.present");
        if (override != null) {
            int wanted;
            switch (override.toLowerCase(java.util.Locale.ROOT)) {
                case "fifo":
                    wanted = VK_PRESENT_MODE_FIFO_KHR;
                    break;
                case "mailbox":
                    wanted = VK_PRESENT_MODE_MAILBOX_KHR;
                    break;
                case "immediate":
                    wanted = VK_PRESENT_MODE_IMMEDIATE_KHR;
                    break;
                default:
                    LOGGER.warning("[Vulkan] unknown -Djme3.vulkan.present='" + override
                            + "' (expected fifo|mailbox|immediate); ignoring");
                    return choosePresentModeDefault(vsync);
            }
            if (hasMode(supportedPresentModes, wanted)) {
                return wanted;
            }
            LOGGER.warning("[Vulkan] requested present mode " + describePresentMode(wanted)
                    + " is not supported by this driver (supported: "
                    + describeModes(supportedPresentModes) + "); falling back to default chain");
        }
        return choosePresentModeDefault(vsync);
    }

    private int choosePresentModeDefault(boolean vsync) {
        if (vsync) {
            return VK_PRESENT_MODE_FIFO_KHR;
        }
        if (hasMode(supportedPresentModes, VK_PRESENT_MODE_IMMEDIATE_KHR)) {
            return VK_PRESENT_MODE_IMMEDIATE_KHR;
        }
        if (hasMode(supportedPresentModes, VK_PRESENT_MODE_MAILBOX_KHR)) {
            LOGGER.warning("[Vulkan] IMMEDIATE not supported; using MAILBOX for non-vsync");
            return VK_PRESENT_MODE_MAILBOX_KHR;
        }
        return VK_PRESENT_MODE_FIFO_KHR;
    }

    /** present mode → 可读名（bench env-anchor 行与启动日志共用）。 */
    public static String describePresentMode(int mode) {
        switch (mode) {
            case VK_PRESENT_MODE_IMMEDIATE_KHR:
                return "IMMEDIATE";
            case VK_PRESENT_MODE_MAILBOX_KHR:
                return "MAILBOX";
            default:
                // FIFO 与罕见的 FIFO_RELAXED(3) 都归入这一支，仅用于日志。
                return mode == 3 ? "FIFO_RELAXED" : "FIFO";
        }
    }

    private static String describeModes(int[] modes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < modes.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(describePresentMode(modes[i]));
        }
        return sb.toString();
    }

    /** 仅用于日志的可读格式名。 */
    private static String describeFormat(int format) {
        switch (format) {
            case VK_FORMAT_B8G8R8A8_UNORM:
                return "B8G8R8A8_UNORM";
            case VK_FORMAT_B8G8R8A8_SRGB:
                return "B8G8R8A8_SRGB";
            case VK_FORMAT_R8G8B8A8_UNORM:
                return "R8G8B8A8_UNORM";
            case VK_FORMAT_R8G8B8A8_SRGB:
                return "R8G8B8A8_SRGB";
            default:
                return "vkFormat(0x" + Integer.toHexString(format) + ")";
        }
    }

    public int depthFormat() {
        return depthFormat;
    }

    /**
     * 查询（并缓存）某个 {@code VkFormat} 的 {@code optimalTilingFeatures}。
     */
    private int optimalTilingFeatures(int vkFormat) {
        Integer cached = formatFeatures.get(vkFormat);
        if (cached != null) {
            return cached;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(physicalDevice, vkFormat, properties);
            int features = properties.optimalTilingFeatures();
            formatFeatures.put(vkFormat, features);
            return features;
        }
    }

    /**
     * 该格式能否作为颜色附件（{@code VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT}）。
     *
     * <p>BC/ETC 等块压缩格式在这里一律返回 {@code false}；因此把 DDS 纹理直接
     * 挂到 {@code FrameBuffer} 上会在建管线前被
     * {@code VulkanRuntimeFacade} 拦下，而不是让 Metal 断言终止进程。</p>
     */
    public boolean supportsColorAttachment(int vkFormat) {
        return (optimalTilingFeatures(vkFormat) & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0;
    }

    /**
     * 该格式能否作为深度（模板）附件。
     */
    public boolean supportsDepthStencilAttachment(int vkFormat) {
        return (optimalTilingFeatures(vkFormat) & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0;
    }

    public VkPhysicalDeviceMemoryProperties memProperties() {
        return memProperties;
    }

    public long minUniformBufferOffsetAlignment() {
        return minUniformBufferOffsetAlignment;
    }

    private boolean isValidationLayerAvailable() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.ints(0);
            int err = vkEnumerateInstanceLayerProperties(pCount, null);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkEnumerateInstanceLayerProperties failed: " + err);
            }

            VkLayerProperties.Buffer props = VkLayerProperties.calloc(pCount.get(0), stack);
            err = vkEnumerateInstanceLayerProperties(pCount, props);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkEnumerateInstanceLayerProperties(2) failed: " + err);
            }

            for (int i = 0; i < props.capacity(); i++) {
                if ("VK_LAYER_KHRONOS_validation".equals(props.get(i).layerNameString())) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Vulkan 的 {@code maxStorageBufferRange} 是 uint32，驱动常上报 {@code 0xFFFFFFFF}，
     * 直接当 int 用会变成 -1。这里按无符号解释并夹到 int 正区间。
     */
    private static int clampUnsignedToInt(int value) {
        long unsigned = Integer.toUnsignedLong(value);
        return (int) Math.max(1L, Math.min((long) Integer.MAX_VALUE, unsigned));
    }

    private boolean isInstanceExtensionSupported(String extensionName) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.ints(0);
            int err = vkEnumerateInstanceExtensionProperties((String) null, pCount, null);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkEnumerateInstanceExtensionProperties failed: " + err);
            }

            VkExtensionProperties.Buffer props = VkExtensionProperties.calloc(pCount.get(0), stack);
            err = vkEnumerateInstanceExtensionProperties((String) null, pCount, props);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkEnumerateInstanceExtensionProperties(2) failed: " + err);
            }

            for (int i = 0; i < props.capacity(); i++) {
                if (extensionName.equals(props.get(i).extensionNameString())) {
                    return true;
                }
            }
            return false;
        }
    }

    private void createDebugMessenger() {
        if (!debugUtilsEnabled || instance == null) {
            return;
        }

        long fpCreate = vkGetInstanceProcAddr(instance, "vkCreateDebugUtilsMessengerEXT");
        if (fpCreate == 0L) {
            if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                LOGGER.warning("[Vulkan] vkCreateDebugUtilsMessengerEXT not found. Skip debug messenger.");
            }
            return;
        }

        if (debugCallback == null) {
            debugCallback = VkDebugUtilsMessengerCallbackEXT.create(
                    (messageSeverity, messageTypes, pCallbackData, pUserData) -> {
                        VkDebugUtilsMessengerCallbackDataEXT data
                        = VkDebugUtilsMessengerCallbackDataEXT.create(pCallbackData);
                        String msg = data.pMessageString();

                        if ((messageSeverity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) {
                            LOGGER.severe("[VK-VALIDATION][ERROR] " + msg);
                        } else if ((messageSeverity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) != 0) {
                            LOGGER.warning("[VK-VALIDATION][WARN ] " + msg);
                        } else {
                            LOGGER.fine("[VK-VALIDATION][INFO ] " + msg);
                        }
                        return VK_FALSE;
                    }
            );
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDebugUtilsMessengerCreateInfoEXT ci = VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                    .pNext(0L)
                    .flags(0)
                    .messageSeverity(
                            VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT
                            | VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT
                    )
                    .messageType(
                            VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT
                    )
                    .pfnUserCallback(debugCallback)
                    .pUserData(0L);

            LongBuffer pMessenger = stack.mallocLong(1);
            int err = vkCreateDebugUtilsMessengerEXT(instance, ci, null, pMessenger);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateDebugUtilsMessengerEXT failed: " + err);
            }
            debugMessenger = pMessenger.get(0);
        }
    }
}
