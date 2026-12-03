package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.system.AppSettings;

/**
 * Reads runtime renderer options without requiring any changes to jME3 itself.
 *
 * <p>Supported property / environment variable values:</p>
 * <ul>
 *   <li>{@code -Djme3.renderer=vulkan}</li>
 *   <li>{@code JME3_RENDERER=vulkan}</li>
 * </ul>
 */
public final class VulkanRuntimeOptions {

    public static final String RENDERER_PROPERTY = "jme3.renderer";
    public static final String RENDERER_ENV = "JME3_RENDERER";
    public static final String VULKAN = "vulkan";

    /**
     * 开关：是否启用 ANGLE 式着色器适配（标准 jME3 GLSL → Vulkan GLSL）。
     * 默认启用；设为 {@code false} 时只保留手写的 {@code VK*} Vulkan 材质。
     */
    public static final String SHADER_ADAPTER_PROPERTY = "jme3.vulkan.shaderAdapter";

    /**
     * 开关：把 per-object uniform（WVP 等）放进 push constant 块，让 UBO 只保留
     * 每帧/每材质常量。默认关闭——当前基准里提交路径只占帧时间的约 1.5%，
     * 打开后测量不到收益；只有绘制数量极高、提交成为瓶颈时才值得开启
     * （{@code -Djme3.vulkan.pushConstants=true}）。
     */
    public static final String PUSH_CONSTANTS_PROPERTY = "jme3.vulkan.pushConstants";

    /**
     * 开关（Layer 3，C12）：union 块发射为 per-instance SSBO 变体并在执行期合并
     * 连续可合并的不透明 run（{@code -Djme3.vulkan.autoInstance=true}，默认关）。
     *
     * <p><b>启动期读取、进程内恒定</b>（C12 设计定稿项 5）：marker 参与
     * {@code ShaderSourceExtractor} 的输出文本，而 {@code MaterialEntry}/{@code StaticVariant}
     * 不加 marker 维度——恒定才有「同一输入恒得同一输出」。运行时切换不受支持；
     * VkContext 的设备门（{@code minStorageBufferOffsetAlignment ≤ 256}）失败时
     * 本开关被强制置 false 并打 WARNING。</p>
     */
    public static final String AUTO_INSTANCE_PROPERTY = "jme3.vulkan.autoInstance";

    /**
     * 开关（C12/§8.8）：合并执行自检。开 ⇒ 每个合并 run 写完实例槽后，把环内存里
     * 的 N 段字节与该 draw 逐 draw 形态的期望字节（{@code uboData} + 帧特判写）逐 float
     * 比对，不一致直接抛（gpuSmoke 的 {@code Exception in thread} 闸会接住）。
     * 仅调试用，禁入 bench（C12 设计定稿项 7）。
     */
    public static final String AUTO_INSTANCE_VERIFY_PROPERTY = "jme3.vulkan.debug.autoInstanceVerify";

    /** 启动期读一次（见 {@link #AUTO_INSTANCE_PROPERTY} 的恒定契约）。 */
    private static final boolean AUTO_INSTANCE_REQUESTED = readBoolean(AUTO_INSTANCE_PROPERTY, false);
    /** VkContext 设备门可把它强制拉回 false（唯一的合法变更）。 */
    private static volatile boolean autoInstanceActive = AUTO_INSTANCE_REQUESTED;
    /**
     * 开关：是否开启 Vulkan 校验层。与 {@code AppSettings.setGraphicsDebug(true)} 等价，
     * 便于在不改代码的情况下验证 demo（{@code -Djme3.vulkan.validation=true}）。
     */
    public static final String VALIDATION_PROPERTY = "jme3.vulkan.validation";

    /**
     * 开关：校验层不可用时是否直接失败而不是仅打印警告。
     * 适合 CI / GPU 冒烟（{@code -Djme3.vulkan.requireValidation=true}）。
     */
    public static final String REQUIRE_VALIDATION_PROPERTY = "jme3.vulkan.requireValidation";

    /**
     * 开关：退出时打印 {@code VulkanRuntimeStats} 汇总
     * （管线创建数/耗时、着色器编译、描述符分配、draw call、UBO 字节数等）。
     */
    public static final String STATS_PROPERTY = "jme3.vulkan.stats";

    /** 开关：是否把 {@code VkPipelineCache} 落盘到用户缓存目录，默认开启。 */
    public static final String PIPELINE_CACHE_PROPERTY = "jme3.vulkan.pipelineCache";

    /** 覆盖 {@code VkPipelineCache} 的存放目录（默认走系统缓存目录）。 */
    public static final String PIPELINE_CACHE_DIR_PROPERTY = "jme3.vulkan.pipelineCacheDir";

    /** 单个 {@code VkPipelineCache} 文件的字节上限，单位 MB，默认 32。 */
    public static final String PIPELINE_CACHE_MAX_MB_PROPERTY = "jme3.vulkan.pipelineCacheMaxMb";

    /** 开关：是否把适配后 GLSL 的 SPIR-V 缓存在磁盘上，默认开启。 */
    public static final String SHADER_CACHE_PROPERTY = "jme3.vulkan.shaderCache";

    /**
     * 颜色/深度附件格式校验模式：
     * <ul>
     *   <li>{@code error}（默认）—— 遇到不可渲染的附件格式直接抛
     *       {@link IllegalArgumentException}，消息里带 FBO/纹理/着色器上下文；</li>
     *   <li>{@code warn} —— 每个 FrameBuffer 只打印一次 warning，继续建管线
     *       （Metal/MoltenVK 上仍会被 Metal 断言带崩，仅用于非 Metal 平台排查）；</li>
     *   <li>{@code off} —— 完全不校验。</li>
     * </ul>
     * BC/ETC 等压缩格式在 Vulkan 核心下没有 {@code COLOR_ATTACHMENT} 能力，
     * MoltenVK 会直接以 {@code MTLPixelFormatBC3_RGBA_sRGB is not color renderable}
     * 断言终止进程，因此默认必须失败。
     */
    public static final String PASS_FORMAT_CHECK_PROPERTY = "jme3.vulkan.passFormatCheck";

    /**
     * 开关：每生成一个新的 {@code PassKey} 打印一行颜色/深度格式，
     * 用于列出场景里全部离屏目标的格式（{@code -Djme3.vulkan.debug.formats=true}）。
     */
    public static final String DEBUG_FORMATS_PROPERTY = "jme3.vulkan.debug.formats";

    /**
     * 覆盖交给 SDL 的 Vulkan loader 路径（{@code SDL_HINT_VULKAN_LIBRARY}）。
     *
     * <p>默认不需要设置：{@code VulkanContext} 会把 LWJGL 已经解析到的共享库
     * （macOS 上就是解压到临时目录的 {@code libMoltenVK.dylib}）交给 SDL，
     * 否则 SDL 只会按 dyld 搜索路径找 MoltenVK，报
     * "Failed to load Vulkan Portability library"。当系统里装了另一份 MoltenVK /
     * loader（Homebrew、Vulkan SDK）并希望优先用它时，用本属性指定。</p>
     */
    public static final String VULKAN_LIBRARY_PROPERTY = "jme3.vulkan.vulkanLibrary";

    /**
     * 覆盖自动设备选择：值为设备索引（{@code 0}、{@code 1}…）或设备名子串
     * （大小写不敏感，支持双向包含，便于把 Windows 驱动描述名直接传进来）。
     * 未设置或匹配失败时回退「独显优先」评分。
     */
    public static final String DEVICE_PROPERTY = "jme3.vulkan.device";

    private static final boolean SHADER_ADAPTER_ENABLED =
            readBoolean(SHADER_ADAPTER_PROPERTY, true);

    private VulkanRuntimeOptions() {
    }

    /**
     * @return the requested renderer option, or {@code null} if none was provided
     */
    public static String getRequestedRenderer() {
        String value = System.getProperty(RENDERER_PROPERTY);
        if (value == null || value.isEmpty()) {
            value = System.getenv(RENDERER_ENV);
        }
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * @return true if the current process was asked to use the Vulkan backend
     */
    public static boolean isVulkanRequested() {
        String value = getRequestedRenderer();
        if (value == null) {
            return false;
        }
        return VULKAN.equalsIgnoreCase(value)
                || "vk".equalsIgnoreCase(value)
                || value.toUpperCase().contains("VULKANCONTEXT");
    }

    /**
     * @return true 表示启用标准 jME3 材质（GLSL）适配流水线
     */
    public static boolean isShaderAdapterEnabled() {
        return SHADER_ADAPTER_ENABLED;
    }

    /**
     * @return true 表示把 per-object uniform 放进 push constant（{@code jme3.vulkan.pushConstants}，默认关闭）
     */
    public static boolean isPushConstantsEnabled() {
        return readBoolean(PUSH_CONSTANTS_PROPERTY, false);
    }

    /**
     * @return true 表示启用 Layer 3 实例化合并（启动期值 AND 设备门通过）。
     *         恒定契约见 {@link #AUTO_INSTANCE_PROPERTY}。
     */
    public static boolean isAutoInstanceEnabled() {
        return autoInstanceActive;
    }

    /** 设备门失败时由 VkContext 调用；一旦置 false 不会再被拉回 true（进程内恒定）。 */
    public static void forceDisableAutoInstance() {
        autoInstanceActive = false;
    }

    /** @return true 表示合并执行自检开启（{@code jme3.vulkan.debug.autoInstanceVerify}，默认关）。 */
    public static boolean isAutoInstanceVerifyEnabled() {
        return autoInstanceActive && readBoolean(AUTO_INSTANCE_VERIFY_PROPERTY, false);
    }

    /**
     * @return true 表示应开启 Vulkan 校验层（属性 {@code jme3.vulkan.validation}）
     */
    public static boolean isValidationRequested() {
        return readBoolean(VALIDATION_PROPERTY, false);
    }

    /**
     * @return true 表示校验层不可用时必须失败（属性 {@code jme3.vulkan.requireValidation}）
     */
    public static boolean isValidationRequired() {
        return readBoolean(REQUIRE_VALIDATION_PROPERTY, false);
    }

    /**
     * @return true 表示退出时打印运行时统计汇总（属性 {@code jme3.vulkan.stats}）
     */
    public static boolean isStatsEnabled() {
        return readBoolean(STATS_PROPERTY, false);
    }

    /**
     * @return true 表示把 {@code VkPipelineCache} 落盘（属性 {@code jme3.vulkan.pipelineCache}，默认开）
     */
    public static boolean isPipelineCacheEnabled() {
        return readBoolean(PIPELINE_CACHE_PROPERTY, true);
    }

    /**
     * @return true 表示把适配后 GLSL 的 SPIR-V 落盘（属性 {@code jme3.vulkan.shaderCache}，默认开）
     */
    public static boolean isShaderCacheEnabled() {
        return readBoolean(SHADER_CACHE_PROPERTY, true);
    }

    /**
     * @return false 表示 {@code jme3.vulkan.passFormatCheck=off}，附件格式校验整体关闭
     */
    public static boolean isPassFormatCheckEnabled() {
        String value = readString(PASS_FORMAT_CHECK_PROPERTY);
        return value == null || !"off".equalsIgnoreCase(value.trim());
    }

    /**
     * @return false 表示 {@code jme3.vulkan.passFormatCheck=warn}，只 warning 不抛异常
     */
    public static boolean isPassFormatCheckStrict() {
        String value = readString(PASS_FORMAT_CHECK_PROPERTY);
        return value == null || !"warn".equalsIgnoreCase(value.trim());
    }

    /**
     * @return true 表示打印每个新 PassKey 的附件格式（属性 {@code jme3.vulkan.debug.formats}）
     */
    public static boolean isFormatDebugEnabled() {
        return readBoolean(DEBUG_FORMATS_PROPERTY, false);
    }

    /**
     * @return 自定义 Vulkan loader / MoltenVK 路径，未设置时返回 {@code null}
     *         （此时 {@code VulkanContext} 使用 LWJGL 解析到的共享库路径）
     */
    public static String vulkanLibraryPath() {
        return readString(VULKAN_LIBRARY_PROPERTY);
    }

    /**
     * @return 自定义缓存目录，未设置时返回 {@code null}（使用系统缓存目录）
     */
    public static String pipelineCacheDirectory() {
        return readString(PIPELINE_CACHE_DIR_PROPERTY);
    }

    /**
     * @return 单个缓存文件的字节上限，默认 32 MB
     */
    public static int pipelineCacheMaxBytes() {
        String value = readString(PIPELINE_CACHE_MAX_MB_PROPERTY);
        int megabytes = 32;
        if (value != null) {
            try {
                megabytes = Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                megabytes = 32;
            }
        }
        return Math.max(1, megabytes) * 1024 * 1024;
    }

    /**
     * @return 显式指定的物理设备（索引或名称子串），未设置时返回 {@code null}
     *         （{@code -Djme3.vulkan.device=1} / {@code JME3_VULKAN_DEVICE=RTX 3060}）
     */
    public static String requestedDevice() {
        return readString(DEVICE_PROPERTY);
    }

    private static String readString(String key) {
        String value = System.getProperty(key);
        if (value == null || value.isEmpty()) {
            value = System.getenv(key.replace('.', '_').toUpperCase());
        }
        return value == null || value.isEmpty() ? null : value;
    }

    private static boolean readBoolean(String key, boolean defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isEmpty()) {
            value = System.getenv(key.replace('.', '_').toUpperCase());
        }
        if (value == null || value.isEmpty()) {
            return defaultValue;
        }
        String normalized = value.trim().toLowerCase();
        return !("false".equals(normalized) || "0".equals(normalized) || "off".equals(normalized)
                || "no".equals(normalized));
    }

    /**
     * Applies the runtime option to the supplied settings.
     *
     * <p>Call this before {@code Application.start()}. This is only needed when
     * launching the application's own {@code main} class; when using
     * {@link VulkanLauncher} the system delegate takes care of it.</p>
     *
     * @param settings the application settings to update
     */
    public static void apply(AppSettings settings) {
        if (settings != null && isVulkanRequested()) {
            settings.setCustomRenderer(VulkanContext.class);
        }
    }
}
