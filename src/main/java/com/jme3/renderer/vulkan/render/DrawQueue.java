package com.jme3.renderer.vulkan.render;

import com.jme3.renderer.vulkan.cmd.ComputeCmd;
import com.jme3.renderer.vulkan.cmd.CopyCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.cmd.MaterialBatchKey;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.texture.Texture;

import java.util.ArrayList;
import java.util.List;

/**
 * 帧内绘制/计算/拷贝命令队列。
 *
 * <p>绘制命令按提交顺序保留，并在 {@link #precomputeAndSort} 中按
 * <b>渲染目标（FrameBuffer/null）</b>切分为多个 {@link RenderPass}。
 * 每个 Pass 内部再分为不透明（按管线/材质排序）与透明/GUI（保持提交顺序）两组。</p>
 */
public final class DrawQueue {

    private static final int MAX_QUEUED_DRAWS = 200_000;
    /** copy 队列硬上限（超出即静默丢弃，现在会计入 {@link #copiesDropped()}）。 */
    private static final int MAX_QUEUED_COPIES = 64;

    // ===== 静默丢弃计数（phase1 §3.3）=====
    // DrawQueue 拿不到 stats 实例，用静态计数 + 静态读取，风格与
    // VulkanMeshManager.indexUploadCount() 一致；VulkanRuntimeStats.summary() 直接读。
    private static final java.util.concurrent.atomic.AtomicLong DRAWS_DROPPED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong COPIES_DROPPED =
            new java.util.concurrent.atomic.AtomicLong();

    /** @return 因队列上限被丢弃的 draw/compute 命令累计数（VKRenderer 早退 + enqueue 拒绝两处）。 */
    public static long drawsDropped() {
        return DRAWS_DROPPED.get();
    }

    /** @return 因 copy 队列上限（{@value #MAX_QUEUED_COPIES}）被丢弃的 copy 命令累计数。 */
    public static long copiesDropped() {
        return COPIES_DROPPED.get();
    }

    /**
     * 计一次"队列满丢 draw"。
     *
     * <p>{@code VKRenderer.renderMesh}/{@code dispatchCompute} 的 {@code isFull()} 早退
     * 发生在 {@link #enqueue} 之前，若不从这里补计，真实丢点将永远不可见。</p>
     */
    public static void noteDrawDrop() {
        DRAWS_DROPPED.incrementAndGet();
    }

    /**
     * 一个渲染目标上的连续绘制集合。
     *
     * <p>C7：实例经 {@link DrawQueue} 的池复用（字段因此非 final）。{@link #reset}
     * 必须给<b>每个</b>字段赋值并清空两个列表——漏掉任何一个都会把上一帧的状态
     * 泄漏进新的 pass。排序不变式不受池化影响：{@code List.sort} 是稳定 TimSort，
     * 比较器与元素序列都不变（parity 为硬验证）。</p>
     */
    public static final class RenderPass {
        /** null 表示主帧缓冲（Swapchain）。 */
        public com.jme3.texture.FrameBuffer target;
        public int width;
        public int height;
        public boolean clearColor;
        public boolean clearDepth;
        public boolean clearStencil;
        public com.jme3.math.ColorRGBA backgroundColor;

        /** 颜色附件 0 的 mip / array-layer（cube face 也编码在 layer 里）。 */
        public int colorLayer;
        public int colorLevel;
        /** 深度附件的 mip / array-layer。 */
        public int depthLayer;
        public int depthLevel;

        public final ArrayList<DrawCmd> opaque = new ArrayList<>();
        public final ArrayList<DrawCmd> transparent = new ArrayList<>();

        RenderPass() {
        }

        /** 复用池化实例：全字段赋值 + 清空两个列表。 */
        void reset(com.jme3.texture.FrameBuffer target, int width, int height,
                boolean clearColor, boolean clearDepth, boolean clearStencil,
                com.jme3.math.ColorRGBA backgroundColor,
                int colorLayer, int colorLevel, int depthLayer, int depthLevel) {
            this.target = target;
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
            this.clearColor = clearColor;
            this.clearDepth = clearDepth;
            this.clearStencil = clearStencil;
            this.backgroundColor = backgroundColor;
            this.colorLayer = colorLayer;
            this.colorLevel = colorLevel;
            this.depthLayer = depthLayer;
            this.depthLevel = depthLevel;
            opaque.clear();
            transparent.clear();
        }

        public boolean isEmpty() {
            return opaque.isEmpty() && transparent.isEmpty();
        }
    }

    private final ArrayList<DrawCmd> draws = new ArrayList<>(8192);
    private final ArrayList<RenderPass> passes = new ArrayList<>(8);
    /** RenderPass 池（C7）：clear() 归还，precomputeAndSort 复用。 */
    private final java.util.ArrayDeque<RenderPass> passPool = new java.util.ArrayDeque<>();
    private final ArrayList<CopyCmd> copyList = new ArrayList<>(32);
    private final ArrayList<ComputeCmd> computeList = new ArrayList<>(128);

    /**
     * 当前正在进行的 profiler task（-1 = 未在剖析）。
     *
     * <p>{@code Renderer.startProfiling(taskId)} 设置它，随后入队的
     * {@link DrawCmd} 都会带上这个 id；录制阶段按 id 找出首/末个 draw 并写
     * GPU 时间戳（见 {@code GpuTaskProfiler}）。</p>
     */
    private int activeProfileTask = -1;

    /**
     * 本帧被 {@code startProfiling} 声明过的 task id（无论最终有没有 draw）。
     *
     * <p>只有 draw 的 task 才会写时间戳；把“声明过但没 draw”的 id 也登记下来，
     * 采集时就能给它们一个 0 值结果，jME 的 id 池才会正常回收，不会每帧耗尽后
     * 重复分配同一批 id。</p>
     */
    private final java.util.BitSet declaredProfileTasks = new java.util.BitSet();

    public void setActiveProfileTask(int taskId) {
        this.activeProfileTask = taskId >= 0 ? taskId : -1;
        if (activeProfileTask >= 0) {
            declaredProfileTasks.set(activeProfileTask);
        }
    }

    public int getActiveProfileTask() {
        return activeProfileTask;
    }

    /** 本帧声明过的 task id 集合（只读用途）。 */
    public java.util.BitSet getDeclaredProfileTasks() {
        return declaredProfileTasks;
    }

    /** 帧录制结束后清空本帧的 task 声明。 */
    public void clearDeclaredProfileTasks() {
        declaredProfileTasks.clear();
    }

    public void enqueueCopy(CopyCmd cmd) {
        if (cmd == null) {
            return;
        }
        if (copyList.size() >= MAX_QUEUED_COPIES) {
            COPIES_DROPPED.incrementAndGet();
            return; // 与原实现一致：拒绝入队，控制流不变，只让它可见
        }
        copyList.add(cmd);
    }

    public java.util.List<CopyCmd> getCopyCommands() {
        return copyList;
    }

    public void enqueueCompute(ComputeCmd cmd) {
        if (cmd == null) {
            return;
        }
        if (isFull()) {
            DRAWS_DROPPED.incrementAndGet();
            return;
        }
        computeList.add(cmd);
    }

    public java.util.List<ComputeCmd> getComputeCommands() {
        return computeList;
    }

    public boolean isFull() {
        return (draws.size() + computeList.size()) >= MAX_QUEUED_DRAWS;
    }

    /** @return true 表示没有任何待录制的工作（draw / copy / compute）。 */
    public boolean isEmpty() {
        return draws.isEmpty() && copyList.isEmpty() && computeList.isEmpty();
    }

    /**
     * 待录制队列是否只包含离屏目标的工作。
     *
     * <p>只有满足这个条件时，才能在缺少 swapchain 图像的情况下单独录制并提交
     * （{@code readFrameBuffer()} 前的同步）。compute 命令的目标无法从
     * {@link ComputeCmd} 直接判断，涉及主帧缓冲的 copy 也依赖 swapchain 图像，
     * 因此这两类一律视为“不能独立提交”。</p>
     */
    public boolean isOffscreenOnly() {
        if (!computeList.isEmpty()) {
            return false;
        }
        for (int i = 0; i < draws.size(); i++) {
            DrawCmd dc = draws.get(i);
            if (dc.isRenderable() && dc.frameBuffer == null) {
                return false;
            }
        }
        for (int i = 0; i < copyList.size(); i++) {
            CopyCmd c = copyList.get(i);
            if (c.src == null || c.dst == null) {
                return false;
            }
        }
        return true;
    }

    public void enqueue(DrawCmd dc) {
        if (dc == null) {
            return;
        }
        if (isFull()) {
            DRAWS_DROPPED.incrementAndGet();
            return; // 与原实现一致：拒绝入队，控制流不变，只让它可见
        }
        dc.submissionIndex = draws.size();
        dc.profileTaskId = activeProfileTask;
        draws.add(dc);
    }

    public void clear() {
        for (int i = 0; i < draws.size(); i++) draws.get(i).recycle();
        for (int i = 0; i < copyList.size(); i++) copyList.get(i).recycle();
        for (int i = 0; i < computeList.size(); i++) computeList.get(i).recycle();
        draws.clear();
        // RenderPass 归还池（C7）：列表内容在下一帧 reset() 时清空。
        for (int i = 0; i < passes.size(); i++) {
            passPool.addLast(passes.get(i));
        }
        passes.clear();
        copyList.clear();
        computeList.clear();
    }

    public List<RenderPass> getPasses() {
        return passes;
    }

    /**
     * 按渲染目标切分并排序本帧绘制。
     *
     * <p><b>契约（C7 池化后）</b>：{@link #getPasses()} 返回的是活列表视图——录制期间
     * （precomputeAndSort → clear 之间）不得再调用 precomputeAndSort/clear，否则迭代者
     * 看到的不是“已死的对象”而是被 reset 复用的对象（串帧）。开头把残留 pass 归还池，
     * 保证任何提前退出路径都不收缩池容量；注意池内对象在下次 {@link RenderPass#reset}
     * 前仍持有上一帧的 DrawCmd 引用（有界：≤ 每帧 pass 数，且 DrawCmd 本身也池化）。</p>
     */
    public void precomputeAndSort(VulkanFrameInfo frame) {
        for (int i = 0; i < passes.size(); i++) {
            passPool.addLast(passes.get(i));
        }
        passes.clear();
        RenderPass current = null;

        final int size = draws.size();
        for (int i = 0; i < size; i++) {
            DrawCmd dc = draws.get(i);
            if (!dc.isRenderable()) {
                continue;
            }

            if (dc.materialBatchKey == null) {
                computeBatchKey(frame, dc);
            }

            if (current == null || current.target != dc.frameBuffer
                    || current.colorLayer != dc.frameBufferLayer
                    || current.colorLevel != dc.frameBufferLevel
                    || current.depthLayer != dc.frameBufferDepthLayer
                    || current.depthLevel != dc.frameBufferDepthLevel) {
                int width = (dc.frameBuffer != null) ? dc.frameBuffer.getWidth() : frame.width;
                int height = (dc.frameBuffer != null) ? dc.frameBuffer.getHeight() : frame.height;
                current = passPool.pollLast();
                if (current == null) {
                    current = new RenderPass();
                }
                current.reset(dc.frameBuffer, width, height,
                        dc.clearColor, dc.clearDepth, dc.clearStencil, dc.backgroundColor,
                        dc.frameBufferLayer, dc.frameBufferLevel,
                        dc.frameBufferDepthLayer, dc.frameBufferDepthLevel);
                passes.add(current);
            }

            if (isOpaque(dc)) {
                current.opaque.add(dc);
            } else {
                current.transparent.add(dc);
            }
        }

        for (int i = 0; i < passes.size(); i++) {
            RenderPass pass = passes.get(i);
            pass.opaque.sort((a, b) -> Long.compare(a.sortKey, b.sortKey));
        }

        // Layer 3 Q4a（C8 spike）：在排序后的执行顺序上统计可合并区间的结构占比。
        // 纯计数、与 present regime 无关；仅在 -Djme3.vulkan.debug.profiling=true 下累计。
        // 分母是全部 draw（含透明——它们永远不合格，但属于「本可被 Layer 3 吸收的总量」口径）。
        if (Boolean.getBoolean("jme3.vulkan.debug.profiling") && frame.runtime != null) {
            com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats = frame.runtime.getStats();
            if (stats != null) {
                for (int i = 0; i < passes.size(); i++) {
                    RenderPass pass = passes.get(i);
                    List<DrawCmd> opaque = pass.opaque;
                    int n = opaque.size() + pass.transparent.size();
                    stats.instanceMergeTotalDraws += n;
                    int pos = 0;
                    while (pos < opaque.size()) {
                        long run = com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.findMergeRun(
                                opaque, pos,
                                com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
                        if (run != com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule.NO_RUN) {
                            stats.instanceMergeEligibleRuns++;
                            int end = (int) run; // 打包低 32 位 = end；start 恒等于 pos
                            stats.instanceMergeEligibleDraws += end - pos;
                            pos = end;
                        } else {
                            pos++;
                        }
                    }
                }
            }
        }
    }

    private static boolean isOpaque(DrawCmd dc) {
        return dc.pipelineKey.depthTest && dc.pipelineKey.depthWrite
                && dc.pipelineKey.blendMode == com.jme3.material.RenderState.BlendMode.Off;
    }

    private static void computeBatchKey(VulkanFrameInfo frame, DrawCmd dc) {
        long[] views = new long[dc.customImageCount];
        long[] samplers = new long[dc.customImageCount];
        for (int j = 0; j < dc.customImageCount; j++) {
            Texture jmeTex = dc.customImageTextures[j];
            com.jme3.renderer.vulkan.resource.VkTexture vkTex = frame.runtime.getOrCreateVkTexture(jmeTex);
            long sampler = frame.runtime.getOrCreateSampler(jmeTex != null ? jmeTex : frame.runtime.getOffscreenJmeTex());
            if (vkTex == null) {
                vkTex = frame.runtime.getOrCreateVkTexture(null);
                if (vkTex != null) sampler = vkTex.sampler;
            }
            views[j] = (vkTex != null) ? vkTex.view : 0L;
            samplers[j] = sampler;
        }

        dc.materialBatchKey = new MaterialBatchKey(views, samplers, dc.variant);
        long pHash = (long) dc.pipelineKey.hashCode() & 0xFFFFFFFFL;
        long mHash = (long) dc.materialBatchKey.hashCode() & 0xFFFFFFFFL;
        dc.sortKey = (pHash << 32) | mHash;
    }
}
