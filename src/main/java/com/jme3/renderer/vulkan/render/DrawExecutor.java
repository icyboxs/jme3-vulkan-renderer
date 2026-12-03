package com.jme3.renderer.vulkan.render;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.binding.DescriptorBindRequest;
import com.jme3.renderer.vulkan.binding.DescriptorBindResult;
import com.jme3.renderer.vulkan.binding.DescriptorSetBinder;
import com.jme3.renderer.vulkan.cmd.ComputeCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.pipeline.VulkanPipeline;
import com.jme3.renderer.vulkan.resource.VkBuffer;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.texture.Texture;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.*;

/**
 * 绘制执行器。负责实际执行 Vulkan 的计算（Compute）和绘图（Draw）命令指令列表。
 * 处理着库管道绑定, 描述符集(Descriptor Sets)绑定, UBO 数据更新, 以及视端口/裁剪区域设置。
 */
public final class DrawExecutor {

    private static final Logger LOGGER = Logger.getLogger(DrawExecutor.class.getName());

    /**
     * 静默失败告警去重（phase1 §3.2）：UBO 环耗尽这类失败若每帧都刷日志会淹没控制台，
     * 但一次都不打又无法归因。每个 key 只告警一次，计数仍然逐次累加。
     */
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void warnOnce(String key, String msg) {
        if (WARNED.add(key)) {
            LOGGER.warning(msg);
        }
    }

    private static final com.jme3.scene.VertexBuffer.Type[] VB_TYPES =
            com.jme3.scene.VertexBuffer.Type.values();

    private final DescriptorSetBinder descriptorSetBinder;
    /** 管理视端口(Viewport)和裁剪区域(Scissor)的状态 */
    private final ViewportScissorState viewportState = new ViewportScissorState();

    /** executeList/executeComputeList 开头取一次，循环内直接累加（C7：省掉每 draw 的 getStats()）。 */
    private com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats activeStats;

    /** 稀疏 set 绑定器（复用内部暂存数组）。 */
    private final SparseSetBinder sparseBinder = new SparseSetBinder();

    /** 复用的绑定请求（渲染线程单线程使用，避免每 draw 走对象池的同步块）。 */
    private final DescriptorBindRequest drawBindRequest = new DescriptorBindRequest();
    private final DescriptorBindRequest computeBindRequest = new DescriptorBindRequest();

    /**
     * 上一次真正下发的描述符绑定结果。
     *
     * <p>绑定器会复用同一个 {@link DescriptorBindResult} 对象并就地刷新 dynamic offset，
     * 因此“对象相同 + offset 相同”就意味着命令缓冲区里的绑定状态已经是这一 draw 需要的，
     * 可以直接跳过 {@code vkCmdBindDescriptorSets}。</p>
     */
    private DescriptorBindResult lastIssuedBind;
    private int lastIssuedBindOffset = -1;

    // 顶点/索引绑定缓存：同一 mesh + 同一管线布局连续绘制时跳过重复绑定
    private VkMeshGpu lastVertexMeshGpu;
    private VkPipelineKey lastVertexPipelineKey;
    private VkMeshGpu lastIndexMeshGpu;

    // 静态 UBO 复用：per-object 数据都在 push constant 里时，
    // 相同材质的连续绘制可以跳过 UBO 写入和描述符集绑定。
    private boolean lastStaticValid;
    private VkPipelineKey lastStaticPipelineKey;
    private int lastStaticOffset;
    private Texture lastStaticTex0;
    private Texture lastStaticLight;
    private Texture lastStaticExtra;
    /** 上一次静态 UBO 切片的完整内容，用于判断能否复用绑定。 */
    private float[] lastStaticUbo = new float[1024];
    private int lastStaticUboFloats = -1;

    /**
     * 比较本次 draw 的 UBO 数据与上一次真正写入切片的数据。
     *
     * <p>只有字节完全相同才允许复用描述符绑定：材质参数、颜色、时间等任何变化
     * 都会让比较失败，从而走正常的“写入 + 绑定”路径，避免出现串色/串材质。</p>
     */
    private boolean sameStaticUbo(DrawCmd dc) {
        int n = dc.uboUsedFloats;
        if (n != lastStaticUboFloats || n <= 0 || n > dc.uboData.length) {
            return false;
        }
        float[] a = dc.uboData;
        float[] b = lastStaticUbo;
        for (int i = 0; i < n; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 构造 {@link DrawExecutor}。
     * 
     * @param descriptorSetBinder 用于管理描述符集绑定
     */
    public DrawExecutor(DescriptorSetBinder descriptorSetBinder) {
        this.descriptorSetBinder = descriptorSetBinder;
    }

    /**
     * 开始处理新帧。
     * 
     * @param frameIndex 当前帧索引
     */
    /**
     * 新命令缓冲区起始时重置视口和裁剪状态缓存。
     * Vulkan 要求每个命令缓冲区独立设置动态状态（视口、裁剪），
     * 不能从上一帧的命令缓冲区继承。
     */
    public void beginFrame(int frameIndex) {
        if (descriptorSetBinder != null) {
            descriptorSetBinder.beginFrame(frameIndex);
        }
        viewportState.reset();
        lastVertexMeshGpu = null;
        lastVertexPipelineKey = null;
        lastIndexMeshGpu = null;
        lastStaticValid = false;
        lastIssuedBind = null;
        lastIssuedBindOffset = -1;
    }

    /**
     * 清理执行器的资源并重复状态。
     */
    public void cleanup() {
        if (descriptorSetBinder != null) {
            descriptorSetBinder.cleanup();
        }
        activeStats = null;
        viewportState.reset();
        lastVertexMeshGpu = null;
        lastVertexPipelineKey = null;
        lastIndexMeshGpu = null;
    }

    /** getTexture() 反射句柄缓存（C7）：compute 路径每图一次，按类只解析一次。 */
    private static final java.lang.invoke.MethodHandle NO_GET_TEXTURE =
            java.lang.invoke.MethodHandles.constant(Object.class, null);

    private static final ClassValue<java.lang.invoke.MethodHandle> GET_TEXTURE_HANDLE = new ClassValue<>() {
        @Override
        protected java.lang.invoke.MethodHandle computeValue(Class<?> type) {
            try {
                return java.lang.invoke.MethodHandles.lookup().unreflect(type.getMethod("getTexture"));
            } catch (Exception e) {
                return NO_GET_TEXTURE;
            }
        }
    };

    /**
     * 尝试提取 {@link Texture} 对象，支持传入直接是 Texture 或包含 getTexture 方法的。
     *
     * @param ti 目标对象
     * @return {@link Texture} 或者 null（失败时一次性 WARNING，不再静默）
     */
    private Texture extractTexture(Object ti) {
        if (ti == null) {
            return null;
        }
        if (ti instanceof Texture) {
            return (Texture) ti;
        }
        try {
            Object out = GET_TEXTURE_HANDLE.get(ti.getClass()).invoke(ti);
            if (out instanceof Texture) {
                return (Texture) out;
            }
            warnOnce("extract-texture-type", "[vulkan] extractTexture: " + ti.getClass().getName()
                    + ".getTexture() returned " + (out == null ? "null" : out.getClass().getName())
                    + ", not a Texture — image dropped");
        } catch (Throwable t) {
            warnOnce("extract-texture-fail", "[vulkan] extractTexture failed for "
                    + ti.getClass().getName() + ": " + t);
        }
        return null;
    }

    /**
     * 执行计算命令列表。
     * 
     * @param cmd 命令缓冲区
     * @param rootStack 内存栈
     * @param frameIndex 当前帧索引
     * @param frame 当前帧信息 (runtime, descriptors 等)
     * @param commandList 计算指令列表
     */
    public void executeComputeList(VkCommandBuffer cmd, MemoryStack rootStack, int frameIndex,
            VulkanFrameInfo frame, java.util.List<ComputeCmd> commandList) {
        if (commandList == null || commandList.isEmpty()) {
            return;
        }
        VulkanPipeline lastPipeline = null;
        VkComputePipelineKey lastPipelineKey = null;
        // 时间基准必须从后端启动算起（等价 jME Timer.getTimeInSeconds()）。
        // 用 System.nanoTime()*1e-9 会得到「开机时长」（可达 1e5~1e6 s），float32 精度
        // 只剩 0.015 s 以上，程序化着色器（StarrySky/CRT/Aurora…）的噪声坐标会精度塌陷。
        float timeSeconds = frame.runtime.getElapsedSeconds();
        activeStats = frame.runtime.getStats();

        for (int ci = 0; ci < commandList.size(); ci++) {
            ComputeCmd cc = commandList.get(ci);
            if (!cc.isRenderable()) {
                continue;
            }

            try (MemoryStack frameStack = rootStack.push()) {
                // 如果管道变更，执行绑定逻辑
                if (lastPipelineKey == null || !lastPipelineKey.equals(cc.pipelineKey)) {
                    VulkanPipeline pipeline = frame.runtime.getOrCreateComputePipeline(cc.pipelineKey, cc.finalCompSrc);
                    if (pipeline == null || pipeline.getComputePipeline() == 0L) {
                        continue;
                    }

                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.getComputePipeline());
                    lastPipeline = pipeline;
                    lastPipelineKey = cc.pipelineKey;
                }

                // 准备并处理图像资源（确保布局正确）
                for (int i = 0; i < 16; i++) {
                    if (cc.images[i] != null) {
                        Texture jmeTex = extractTexture(cc.images[i]);
                        if (jmeTex != null) {
                            VkTexture tex = frame.runtime.getOrCreateVkTexture(jmeTex);
                            // 将图像布局为 GENERAL，方便 Compute Shader 读/写入
                            if (tex != null && tex.imageLayout != VK_IMAGE_LAYOUT_GENERAL) {
                                transitionImage(cmd, frameStack, tex.image, tex.imageLayout, VK_IMAGE_LAYOUT_GENERAL,
                                        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT,
                                        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT,
                                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                                tex.imageLayout = VK_IMAGE_LAYOUT_GENERAL;
                            }
                        }
                    }
                }

                // 准备并绑定描述符集（复用执行器内的实例，避免每 draw 走池的同步块）
                DescriptorBindRequest bindReq = computeBindRequest;
                try {
                    bindReq.setupCompute(frameIndex, lastPipeline, cc, 0);

                    // 处理 UBO (Uniform Buffer Object) 每绘制数据的分配和更新
                    VkUboLayout drawLayout = frame.runtime.getPipelineUboLayoutForCompute(cc.pipelineKey);
                    if (drawLayout != null && drawLayout.sliceSize > 0) {
                        int dynOff;
                        try {
                            dynOff = frame.descriptors.allocPerDraw(frameIndex, drawLayout.sliceSize);
                            cc.uboDynamicOffset = dynOff;
                        } catch (IllegalStateException e) {
                            // 缓冲区不足，停止当前命令列表处理。控制流不变；
                            // 把本条与之后所有未执行的 compute 全部计入（phase1 §3.2）。
                            int dropped = commandList.size() - ci;
                            com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats s = frame.runtime.getStats();
                            if (s != null) {
                                s.drawsDroppedUboOverflow += dropped;
                            }
                            warnOnce("ubo-overflow-compute",
                                    "[vulkan] per-draw UBO ring exhausted in compute list: frame=" + frameIndex
                                            + ", processed=" + ci + ", dropped=" + dropped
                                            + " (incl. current), sliceSize=" + drawLayout.sliceSize
                                            + " B, ring capacity=" + VulkanDescriptors.PER_FRAME_MAX_DRAWS
                                            + " slices/frame — 环太小还是单帧 compute 太多，看这两个数区分");
                            break;
                        }
                        frame.descriptors.writePerDraw(frameIndex, dynOff, cc.uboData,
                                frame.width, frame.height, timeSeconds, drawLayout, false);
                        bindReq.perDrawUboHandle = frame.descriptors.getUbo().handle;
                        bindReq.perDrawUboRange = drawLayout.sliceSize;
                        bindReq.uboLayout = drawLayout;
                        bindReq.dynamicOffset = dynOff;
                    }

                    DescriptorBindResult bindRes = descriptorSetBinder.bindForCompute(bindReq);

                    if (bindRes.sets != null && bindRes.sets.length > 0) {
                        LongBuffer pSets = frameStack.mallocLong(bindRes.sets.length);
                        for (long s : bindRes.sets) {
                            pSets.put(s);
                        }
                        pSets.flip();

                        IntBuffer pDyn = null;
                        if (bindRes.dynamicOffsets != null && bindRes.dynamicOffsets.length > 0) {
                            pDyn = frameStack.mallocInt(bindRes.dynamicOffsets.length);
                            for (int d : bindRes.dynamicOffsets) {
                                pDyn.put(d);
                            }
                            pDyn.flip();
                        }
                        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                lastPipeline.getPipelineLayout(), bindRes.firstSet, pSets, pDyn);
                    }

                    // Dispatch compute 工作组
                    vkCmdDispatch(cmd, cc.groupX, cc.groupY, cc.groupZ);

                    // 任务结束，将图像布局回到 SHADER_READ_ONLY_OPTIMAL
                    for (int i = 0; i < 16; i++) {
                        if (cc.images[i] != null) {
                            Texture jmeTex = extractTexture(cc.images[i]);
                            if (jmeTex != null) {
                                VkTexture tex = frame.runtime.getOrCreateVkTexture(jmeTex);
                                if (tex != null && tex.imageLayout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                                    transitionImage(cmd, frameStack, tex.image, tex.imageLayout,
                                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                                            VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT,
                                            VK_ACCESS_SHADER_READ_BIT,
                                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                            VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
                                    tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                                }
                            }
                        }
                    }

                } finally {
                    bindReq.recycle();
                }
            }
        }

        // 确保所有计算写入完成，以便后续阶段可以安全读取/写入这些数据 (Pipeline Barrier)
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, stack)
                    .sType$Default()
                    .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT
                            | VK_ACCESS_UNIFORM_READ_BIT | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT
                            | VK_ACCESS_INDEX_READ_BIT);

            int dstStageMask = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                    | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                    | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, dstStageMask, 0, mb, null, null);
        }
    }

    /**
     * 进行图像内存屏ier (Memory Barrier) 用于布局转换。
     */
    private void transitionImage(VkCommandBuffer cmd, MemoryStack stack, long image,
            int oldLayout, int newLayout, int srcAccessMask, int dstAccessMask,
            int srcStageMask, int dstStageMask) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                .sType$Default().oldLayout(oldLayout).newLayout(newLayout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0)
                .levelCount(1).baseArrayLayer(0).layerCount(1);
        barrier.srcAccessMask(srcAccessMask).dstAccessMask(dstAccessMask);
        vkCmdPipelineBarrier(cmd, srcStageMask, dstStageMask, 0, null, null, barrier);
    }

    /**
     * 执行绘制命令列表。
     * 
     * @param cmd 命令缓冲区
     * @param rootStack 内存栈
     * @param frameIndex 当前帧索引
     * @param frame 当前帧信息 (runtime, descriptors 等)
     * @param commandList 绘制指令列表
     */
    public void executeList(VkCommandBuffer cmd, MemoryStack rootStack, int frameIndex,
            VulkanFrameInfo frame, java.util.List<DrawCmd> commandList,
            int targetWidth, int targetHeight) {
        VulkanPipeline lastPipeline = null;
        VkPipelineKey lastPipelineKey = null;
        // 时间基准必须从后端启动算起（等价 jME Timer.getTimeInSeconds()）。
        // 用 System.nanoTime()*1e-9 会得到「开机时长」（可达 1e5~1e6 s），float32 精度
        // 只剩 0.015 s 以上，程序化着色器（StarrySky/CRT/Aurora…）的噪声坐标会精度塌陷。
        float timeSeconds = frame.runtime.getElapsedSeconds();

        int fbW = targetWidth > 0 ? targetWidth : frame.width;
        int fbH = targetHeight > 0 ? targetHeight : frame.height;

        com.jme3.renderer.vulkan.runtime.GpuTaskProfiler taskProfiler = frame.runtime.getTaskProfiler();
        activeStats = frame.runtime.getStats();

        // C12：合并执行门（启动期恒定）与自检（每次 executeList 读，允许会话内开关）。
        final boolean mergeAllowed = VulkanRuntimeOptions.isAutoInstanceEnabled();
        final boolean mergeVerify = VulkanRuntimeOptions.isAutoInstanceVerifyEnabled();

        for (int di = 0; di < commandList.size(); di++) {
            DrawCmd dc = commandList.get(di);
            if (taskProfiler != null && dc.profileBegin) {
                taskProfiler.writeBegin(cmd, frameIndex, dc.profileTaskId);
            }
            if (!dc.isRenderable()) {
                endTaskProfile(taskProfiler, cmd, frameIndex, dc);
                continue;
            }

            try (MemoryStack frameStack = rootStack.push()) {
                // 1. 应用视端口和裁剪区域状态
                viewportState.applyViewport(cmd, frameStack, dc, fbW, fbH);
                viewportState.applyScissor(cmd, frameStack, dc, fbW, fbH);

                // 2. 管理图形管道 (Graphics Pipeline) 的绑定与更新
                VulkanPipeline pipeline = dc.pipeline;
                if (pipeline == null) {
                    pipeline = frame.runtime.getOrCreatePipeline(
                            dc.pipelineKey, dc.shaderStages);
                }
                if (pipeline == null || pipeline.getGraphicsPipeline() == 0L) {
                    endTaskProfile(taskProfiler, cmd, frameIndex, dc);
                    continue;
                }
                if (lastPipelineKey == null || !lastPipelineKey.equals(dc.pipelineKey)) {
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.getGraphicsPipeline());
                    lastPipeline = pipeline;
                    lastPipelineKey = dc.pipelineKey;
                }

                // 2.5 C12：合并 run 尝试（设计定稿项 6）。三条硬前提：
                //   a) 门是常量级 plan 标志（unionIsInstanceSsbo）——native/compute/非变体管线恒不入；
                //   b) 谓词组（AutoInstanceMergeRule §8.4 全 14 条）在排序后的执行序上给出 run；
                //   c) 环一次连续预留成功——失败只回退逐 draw（cachePressure 计数，非错误丢弃）。
                // 合并组的 per-object 数据 = 各成员已有的 dc.uboData（按变体布局打包，
                // 数据源规则 C12 定稿项 1），第 k 条写入槽 base+k×stride ⇒ shader 的
                // vkInstData[gl_InstanceIndex] 逐实例索引与之逐字节对齐（stride = std140
                // ArrayStride = sliceSize，由 C10 的 pad 保证，ShaderPipelineTest 钉死）。
                if (mergeAllowed && dc.bindingPlan != null && dc.bindingPlan.unionIsInstanceSsbo()) {
                    long run = com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.findMergeRun(
                            commandList, di,
                            com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
                    if (run != com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.NO_RUN) {
                        int runEnd = (int) run;
                        int instances = runEnd - di;
                        VkUboLayout runLayout = dc.uboLayout != null
                                ? dc.uboLayout : VkUboLayout.empty();
                        int stride = frame.descriptors.alignedSlice(runLayout.sliceSize);
                        // 视图余量封顶（C12 验证层修正）：n×stride ≤ R 才允许合并成一条
                        // instanceCount=n 的 draw；超限按 R/stride 截短 run（余下部分自然
                        // 由后续循环续块/逐 draw）。cap 内时 min() 不改变任何读数。
                        int viewCap = frame.descriptors.maxMergeInstances(stride);
                        if (instances > viewCap) {
                            instances = viewCap;
                            runEnd = di + instances;
                            // 截短后不足 minGroupSize(3) ⇒ 放弃本组，走逐 draw（续块由
                            // 后续起点重新判定）。
                            if (instances < com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule
                                    .DEFAULT_MIN_GROUP_SIZE) {
                                run = com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.NO_RUN;
                            }
                        }
                        int base = -1;
                        if (run != com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.NO_RUN) {
                            try {
                                base = frame.descriptors.allocPerDrawRange(frameIndex,
                                        runLayout.sliceSize, instances);
                            } catch (IllegalStateException overflow) {
                                base = -1;
                                if (activeStats != null) {
                                    activeStats.autoInstanceRangeFallback++;
                                }
                            }
                        } else if (activeStats != null) {
                            // 视图余量把 run 截到不足 minGroupSize ⇒ 整组退回逐 draw。
                            activeStats.autoInstanceRangeFallback++;
                        }
                        if (base >= 0) {
                            for (int k = 0; k < instances; k++) {
                                DrawCmd member = commandList.get(di + k);
                                frame.descriptors.writePerDraw(frameIndex, base + k * stride,
                                        member.uboData, fbW, fbH, timeSeconds,
                                        runLayout, member.timeFromJme);
                            }
                            if (mergeVerify) {
                                verifyMergedSlots(frame, commandList, di, runEnd, base, stride,
                                        runLayout, fbW, fbH, timeSeconds);
                            }

                            // 组边界即绑定边界：per-draw 的静态复用链对合并组不可用（C12 定稿项 6）。
                            lastStaticValid = false;

                            DescriptorBindRequest bindReq = drawBindRequest;
                            bindReq.setup(frameIndex, lastPipeline, dc, 0L, base);
                            bindReq.perDrawUboHandle = frame.descriptors.getUbo().handle;
                            bindReq.perDrawUboRange = stride;
                            bindReq.uboLayout = runLayout;
                            DescriptorBindResult bindRes = descriptorSetBinder.bindForDraw(bindReq);
                            if (bindRes != lastIssuedBind || base != lastIssuedBindOffset) {
                                if (bindRes.setIndices == null || bindRes.setIndices.length == 0) {
                                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                            lastPipeline.getPipelineLayout(), bindRes.firstSet,
                                            frameStack.longs(bindRes.sets),
                                            frameStack.ints(bindRes.dynamicOffsets));
                                } else {
                                    sparseBinder.bind(cmd, frameStack,
                                            lastPipeline.getPipelineLayout(), bindRes,
                                            lastPipeline.getDescriptorSetLayoutCount(),
                                            VK_PIPELINE_BIND_POINT_GRAPHICS);
                                }
                                lastIssuedBind = bindRes;
                                lastIssuedBindOffset = base;
                            }

                            if (activeStats != null) {
                                activeStats.autoMergedGroups++;
                                activeStats.autoMergedDraws += instances;
                            }

                            drawMesh(cmd, frameStack, frame, dc, instances);
                            // profileEnd 只能落在 run 末成员（同 task 谓词 13 + 录制序，
                            // 中段成员不可能是 task 的最后一条 draw）。
                            endTaskProfile(taskProfiler, cmd, frameIndex,
                                    commandList.get(runEnd - 1));

                            di = runEnd - 1; // for 循环的 di++ 落到 runEnd
                            continue;
                        }
                    }
                }

                // 3. 每个绘制指令对应的 UBO 数据 (Per-Draw Data)
                //    per-object 数据走 push constant 时，UBO 只剩每帧/每材质常量，
                //    连续同材质的绘制可以直接复用上一次的切片与描述符集绑定。
                VkUboLayout drawLayout = dc.uboLayout != null ? dc.uboLayout : VkUboLayout.empty();
                boolean reuseBind = dc.uboIsStatic && lastStaticValid
                        && dc.customImageCount == 0
                        && lastStaticPipelineKey == dc.pipelineKey
                        && lastStaticTex0 == dc.jmeTex0Snapshot
                        && lastStaticLight == dc.jmeLightSnapshot
                        && lastStaticExtra == dc.jmeExtraSnapshot
                        && sameStaticUbo(dc);

                if (reuseBind) {
                    dc.uboDynamicOffset = lastStaticOffset;
                } else {
                    int dynOff;
                    try {
                        dynOff = frame.descriptors.allocPerDraw(frameIndex, drawLayout.sliceSize);
                        dc.uboDynamicOffset = dynOff;
                    } catch (IllegalStateException e) {
                        endTaskProfile(taskProfiler, cmd, frameIndex, dc);
                        // 缓冲区不足，停止当前绘制列表处理。控制流不变；本条与之后
                        // 所有未执行的 draw 一并计入（phase1 §3.2）。
                        int dropped = commandList.size() - di;
                        com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats s = frame.runtime.getStats();
                        if (s != null) {
                            s.drawsDroppedUboOverflow += dropped;
                        }
                        warnOnce("ubo-overflow-graphics",
                                "[vulkan] per-draw UBO ring exhausted in draw pass: frame=" + frameIndex
                                        + ", pass processed=" + di + ", dropped=" + dropped
                                        + " (incl. current), sliceSize=" + drawLayout.sliceSize
                                        + " B, ring capacity=" + VulkanDescriptors.PER_FRAME_MAX_DRAWS
                                        + " slices/frame — 环太小还是单帧 draw 太多，看这两个数区分。"
                                        + "被丢的 draw 不会出现在画面里。");
                        break;
                    }

                    frame.descriptors.writePerDraw(frameIndex, dynOff, dc.uboData,
                            fbW, fbH, timeSeconds, drawLayout, dc.timeFromJme);
                }

                // 4. 推入常量 (Push Constants)：per-object 数据
                if (dc.pcFloats > 0) {
                    java.nio.ByteBuffer pc = dc.pcView != null ? dc.pcView : dc.pcBuffer;
                    pc.position(0).limit(dc.pcFloats * 4);
                    int pcStageFlags = pipeline.getPushConstantStageFlags();
                    if (pcStageFlags == 0) {
                        pcStageFlags = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
                    }
                    vkCmdPushConstants(cmd, pipeline.getPipelineLayout(),
                            pcStageFlags, 0, pc);
                } else {
                    int pcSize = dc.pushConstantSize;
                    if (pcSize > 0) {
                        ByteBuffer pcBuffer = frameStack.malloc(pcSize);
                        pcBuffer.putFloat(0, timeSeconds); // Time constant
                        if (pcSize >= 8) {
                            pcBuffer.putFloat(4, (float) fbW);
                        }
                        if (pcSize >= 12) {
                            pcBuffer.putFloat(8, (float) fbH);
                        }
                        if (pcSize >= 16) {
                            pcBuffer.putFloat(12, 1.0f);
                        }

                        int pcStageFlags = pipeline.getPushConstantStageFlags();
                        if (pcStageFlags == 0) {
                            pcStageFlags = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
                        }
                        vkCmdPushConstants(cmd, pipeline.getPipelineLayout(),
                                pcStageFlags, 0, pcBuffer);
                    }
                }

                // 5. Bind Descriptor Sets (描述符集绑定)
                if (!reuseBind) {
                    DescriptorBindRequest bindReq = drawBindRequest;
                    bindReq.setup(frameIndex, lastPipeline, dc, 0L, dc.uboDynamicOffset);
                    bindReq.perDrawUboHandle = frame.descriptors.getUbo().handle;
                    bindReq.perDrawUboRange = drawLayout.sliceSize;
                    bindReq.uboLayout = drawLayout;

                    DescriptorBindResult bindRes = descriptorSetBinder.bindForDraw(bindReq);

                    // 同一批次内 set 句柄与 dynamic offset 都没变时，Vulkan 的绑定状态
                    // 已经是正确值，无需重复下发。
                    if (bindRes != lastIssuedBind || dc.uboDynamicOffset != lastIssuedBindOffset) {
                        if (bindRes.setIndices == null || bindRes.setIndices.length == 0) {
                            // 普通绑定方式
                            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    lastPipeline.getPipelineLayout(), bindRes.firstSet,
                                    frameStack.longs(bindRes.sets), frameStack.ints(bindRes.dynamicOffsets));
                        } else {
                            // 如果使用了 Sparse Sets (稀层/零着描述符集)，使用特定的绑定器
                            sparseBinder.bind(cmd, frameStack,
                                    lastPipeline.getPipelineLayout(), bindRes,
                                    lastPipeline.getDescriptorSetLayoutCount(),
                                    VK_PIPELINE_BIND_POINT_GRAPHICS);
                        }
                        lastIssuedBind = bindRes;
                        lastIssuedBindOffset = dc.uboDynamicOffset;
                    }
                    lastStaticValid = false;

                    if (dc.uboIsStatic) {
                        lastStaticValid = true;
                        lastStaticPipelineKey = dc.pipelineKey;
                        lastStaticOffset = dc.uboDynamicOffset;
                        lastStaticTex0 = dc.jmeTex0Snapshot;
                        lastStaticLight = dc.jmeLightSnapshot;
                        lastStaticExtra = dc.jmeExtraSnapshot;
                        int n = Math.min(dc.uboUsedFloats, dc.uboData.length);
                        if (lastStaticUbo.length < n) {
                            lastStaticUbo = new float[Math.max(n, dc.uboData.length)];
                        }
                        System.arraycopy(dc.uboData, 0, lastStaticUbo, 0, n);
                        lastStaticUboFloats = n;
                    } else {
                        lastStaticValid = false;
                    }
                }

                // 6. 执行网(Mesh) 的绘制操作 (Vertex/Index Buffer binding & Draw call)
                drawMesh(cmd, frameStack, frame, dc);
                endTaskProfile(taskProfiler, cmd, frameIndex, dc);
            }
        }
    }

    /**
     * 结束一个 profiler task 的时间区间（仅当该 draw 是它在录制顺序中的最后一个）。
     */
    private static void endTaskProfile(com.jme3.renderer.vulkan.runtime.GpuTaskProfiler profiler,
            VkCommandBuffer cmd, int frameIndex, DrawCmd dc) {
        if (profiler != null && dc.profileEnd) {
            profiler.writeEnd(cmd, frameIndex, dc.profileTaskId);
        }
    }

    /**
     * 在 {@link DrawCmd#instanceData} 中定位 {@code Type.InstanceData} 缓冲。
     */
    private static com.jme3.scene.VertexBuffer findInstanceBuffer(DrawCmd dc) {
        if (dc.instanceData == null || dc.instanceData.length == 0) {
            return null;
        }
        for (com.jme3.scene.VertexBuffer vb : dc.instanceData) {
            if (vb != null
                    && vb.getBufferType() == com.jme3.scene.VertexBuffer.Type.InstanceData) {
                return vb;
            }
        }
        return dc.instanceData[0];
    }

    /**
     * 将 Mesh 数据并绑定 VertexBuffers / IndexBuffer 随后调用绘制命令。
     */
    private boolean drawMesh(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame, DrawCmd dc) {
        return drawMesh(cmd, stack, frame, dc, Math.max(1, dc.instanceCount));
    }

    /**
     * C12：{@code instanceCountOverride} 版——合并 run 传 N（一次
     * {@code vkCmdDrawIndexed(ic, N)}，逐实例数据在 [base, base+N×stride)）。
     */
    private boolean drawMesh(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame,
            DrawCmd dc, int instanceCountOverride) {
        VkMeshGpu gpu = dc.meshGpu != null ? dc.meshGpu : frame.runtime.getOrCreateMeshGpu(dc.mesh);
        if (gpu == null) {
            return false;
        }

        int[] activeTypes = null;
        int attrCount = 0;

        // 绑定所有的活跃 Vertex Buffers（同 mesh + 同管线时跳过）
        if (gpu != lastVertexMeshGpu || dc.pipelineKey != lastVertexPipelineKey) {
            activeTypes = dc.pipelineKey.activeTypes();
            attrCount = activeTypes.length;
        }
        if (attrCount > 0) {
            LongBuffer handles = stack.mallocLong(attrCount);
            LongBuffer offsets = stack.mallocLong(attrCount);
            for (int i = 0; i < attrCount; i++) {
                int typeOrdinal = activeTypes[i];
                com.jme3.scene.VertexBuffer.Type type = VB_TYPES[typeOrdinal];
                VkBuffer buf = gpu.vbos.get(type);
                if (buf == null && type == com.jme3.scene.VertexBuffer.Type.InstanceData) {
                    buf = frame.runtime.getOrCreateInstanceBuffer(findInstanceBuffer(dc));
                }
                if (buf == null) {
                    // 着色器声明但 mesh 未提供的属性（如没有切线的 mesh 的 inTangent）：
                    // 管线用 stride = 0 绑定，这里提供一个 64 字节的 0 缓冲。
                    buf = frame.runtime.getDefaultVertexBuffer();
                }
                if (buf == null) {
                    return false;
                }
                handles.put(i, buf.handle);
                offsets.put(i, 0L);
            }
            vkCmdBindVertexBuffers(cmd, 0, handles, offsets);
            lastVertexMeshGpu = gpu;
            lastVertexPipelineKey = dc.pipelineKey;
        }

        // 处理 Index Buffer (如果是索引绘图)
        if (gpu.ibo != null) {
            if (gpu.indexCount <= 0) {
                return false;
            }
                if (gpu != lastIndexMeshGpu) {
                    vkCmdBindIndexBuffer(cmd, gpu.ibo.handle, 0, gpu.vkIndexType);
                    lastIndexMeshGpu = gpu;
                }
                vkCmdDrawIndexed(cmd, gpu.indexCount, instanceCountOverride, 0, 0, 0);
                countDraw();
            } else {
                // 直接进行 Vertex Buffer 绘图
                if (gpu.vertexCount <= 0) {
                    return false;
                }
                vkCmdDraw(cmd, gpu.vertexCount, instanceCountOverride, 0, 0);
                countDraw();
            }
        return true;
    }
    /** stats 在 executeList/executeComputeList 开头取一次（C7），这里直接累加。 */
    private void countDraw() {
        if (activeStats != null) {
            activeStats.drawCalls++;
            activeStats.frameDrawCalls++;
        }
    }

    /**
     * C12 / 计划 §8.8：合并组自检（CPU 侧，零 GPU 往返）。把环内存里刚写好的
     * N 段实例槽逐 float 比对回该 draw 逐 draw 形态的期望字节——期望值 =
     * {@code member.uboData[0..floatCount)} 叠加 {@code writePerDraw} 的帧特判写
     * （g_Resolution 的 fbW/fbH、非 jME 时间的 g_Time），任何 stride/顺序/覆盖类
     * 错误都在这里变成异常而不是错误像素（gpuSmoke 的 {@code Exception in thread}
     * 闸接住）。逐 draw 通路本身不受影响——这是合并通路独有的断言。
     */
    private void verifyMergedSlots(VulkanFrameInfo frame, java.util.List<DrawCmd> list,
            int from, int end, int base, int stride, VkUboLayout layout,
            int fbW, int fbH, float timeSeconds) {
        java.nio.FloatBuffer ring = frame.descriptors.mappedFloats();
        if (ring == null) {
            return;
        }
        int resFloat = layout.offResolution >= 0 ? layout.offResolution / 4 : -1;
        int timeFloat = layout.offTime >= 0 ? layout.offTime / 4 : -1;
        for (int k = 0; k < end - from; k++) {
            DrawCmd member = list.get(from + k);
            float[] src = member.uboData;
            int floatCount = Math.min(stride / 4, src.length);
            int slotBase = (base + k * stride) / 4;
            for (int i = 0; i < floatCount; i++) {
                float expected = src[i];
                if (i == resFloat && resFloat >= 0) {
                    expected = (float) fbW;
                } else if (resFloat >= 0 && i == resFloat + 1) {
                    expected = (float) fbH;
                } else if (i == timeFloat && !member.timeFromJme) {
                    expected = timeSeconds;
                }
                int gotBits = Float.floatToRawIntBits(ring.get(slotBase + i));
                int expBits = Float.floatToRawIntBits(expected);
                if (gotBits != expBits) {
                    throw new IllegalStateException("[autoInstanceVerify] merged slot byte mismatch:"
                            + " run@" + from + ".." + end + " instance=" + k
                            + " float=" + i + " (offset " + (i * 4) + "B in slice)"
                            + " ring=0x" + Integer.toHexString(gotBits)
                            + " expected=0x" + Integer.toHexString(expBits)
                            + " sliceSize=" + stride + " base=" + base
                            + " — merged instance data diverged from the per-draw form;"
                            + " a merge predicate or the stride/pad math is wrong.");
                }
            }
        }
    }
}