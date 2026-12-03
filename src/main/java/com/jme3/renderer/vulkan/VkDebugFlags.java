package com.jme3.renderer.vulkan;

/**
 * Vulkan backend debug feature flags.
 *
 * 约定：
 * - 默认全部 false（生产/常规开发更安全）
 * - 临时开关集中维护，避免散落在各个 manager
 * @author icyboxs
 */
public final class VkDebugFlags {

    private VkDebugFlags() {
    }

    /** 关闭 material cache：每次 draw 都分配/写 descriptor set（高开销，仅用于诊断） */
    public static final boolean DISABLE_MATERIAL_CACHE = false;

    /**
     * 静态管线状态缓存校验（{@code -Djme3.vulkan.debug.pipelineCacheVerify=true}）。
     *
     * <p>命中值签名快路径时，额外走一遍完整的
     * {@link com.jme3.renderer.vulkan.pipeline.VkPipelineKey} 构建并断言结果一致。
     * 仅用于回归测试（{@code gpuSmoke}）：开启后每 draw 都会重新建 key，性能明显下降。</p>
     */
    public static final boolean PIPELINE_CACHE_VERIFY =
            Boolean.getBoolean("jme3.vulkan.debug.pipelineCacheVerify");

    /** 强制覆盖 reflection write plan（用于验证错绑场景） */
    public static final boolean OVERRIDE_WRITE_PLAN = false;

    /** 反射兼容路径（hash-only）是否输出详细日志 */
    public static final boolean REFLECTION_COMPAT_VERBOSE_LOG = false;
    
    /** 开关：是否在控制台打印完整 shader 源码（带行号） */
    public static final boolean SHADER_PRINT_SOURCE = false;

    /** 开关：是否仅在编译失败时打印（true=失败才打印，false=编译前也打印） */
    public static final boolean SHADER_PRINT_ONLY_ON_ERROR = true;

    /** 开关：编译前做 #if/#endif 配平检查 */
    public static final boolean SHADER_CHECK_PP_BALANCE = false;

    /** 开关：追踪 Vulkan 资源的生命周期、延迟销毁以及帧调度时序日志 */
    public static final boolean TRACE_VULKAN_LIFECYCLE = false;

    // ==================== UBO 调试日志 ====================

    /** UBO 调试总开关：打印每条 draw call 的 UBO 布局、binding 偏移、数据写入详情 */
    public static final boolean UBO_DEBUG_LOG = false;

    /** UBO 调试：最大记录帧数，超过后自动停止 */
    public static final int UBO_DEBUG_MAX_FRAMES = 5;

    /** UBO 调试：是否输出 uboData 浮点十六进制转储 */
    public static final boolean UBO_DEBUG_HEXDUMP = false;

    /** VkContext 初始化阶段日志：物理设备信息、格式选择、VMA 等 */
    public static final boolean VK_CONTEXT_INIT_LOG = false;
}