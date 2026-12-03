package com.jme3.renderer.vulkan.runtime;

/**
 * Vulkan runtime statistics.
 *
 * <p>Cumulative counters are only meaningful when
 * {@code -Djme3.vulkan.stats=true} is set, because the runtime prints a summary of
 * them during {@code cleanup()}.</p>
 */
public final class VulkanRuntimeStats {

    public long reflectionHit;
    public long reflectionMiss;
    public long frameReflectionHit;
    public long frameReflectionMiss;
    public long layoutHit;
    public long layoutMiss;
    public long frameLayoutHit;
    public long frameLayoutMiss;

    public long materialHit;
    public long materialMiss;
    public long materialSetAlloc;
    public long materialSetWrite;
    public long materialPoolGrow;

    public long frameMaterialHit;
    public long frameMaterialMiss;
    public long frameMaterialSetWrite;

    // ===== pipeline / shader compilation =====
    /** 实际调用 {@code vkCreateGraphicsPipelines}/{@code vkCreateComputePipelines} 的次数。 */
    public long pipelineCreate;
    /** 命中 {@code VulkanPipelineManager} 进程内缓存的次数。 */
    public long pipelineCacheHit;
    /** 花在 {@code VulkanPipeline.init()}（含驱动编译）上的累计纳秒。 */
    public long pipelineCreateNanos;

    // ===== shader compilation =====
    /** 实际调用 glslang 编译（含适配流水线的两次编译）的次数。 */
    public long shaderCompile;
    /** 命中 {@link com.jme3.renderer.vulkan.shader.SpirvDiskCache} 的次数。 */
    public long shaderCacheHit;
    /** 花在着色器编译上的累计纳秒。 */
    public long shaderCompileNanos;

    // ===== per-frame work =====
    public long descriptorSetAlloc;
    public long drawCalls;
    public long frameDrawCalls;

    /**
     * 静态管线状态缓存（值签名）命中 / 未命中次数。
     *
     * <p>命中表示该 draw 直接复用了已解析的 pipeline / uboLayout / bindingPlan，
     * 没有构造 {@code VkPipelineKey}、也没有查 pipeline 相关的 HashMap。
     * 这个比值是判断「还需要不需要合并 pipeline 查找」的唯一依据。</p>
     */
    public long pipelineResolveHit;
    public long pipelineResolveMiss;

    /** 顶点数为 0 的网格（BitmapText 未使用的 page）被跳过的次数。 */
    public long emptyMeshSkipped;
    /** 写入 per-draw UBO 的累计字节数。 */
    public long uboBytes;

    // ===== cache pressure (performance signals, NOT error drops — keep off the dropped: line) =====
    /** MaterialEntryList 达到每列表上限后未入缓存的组合数（临时 entry，性能损失而非错误）。 */
    public long materialEntryOverflow;
    /** bindMaterialSamplers 超出 32 槽容量而被丢弃的 sampler 绑定数。 */
    public long samplerBindingOverflow;

    // ===== Layer 3 merge eligibility (Q4a 结构占比；纯计数，非时间——regime 无关) =====
    /** 满足 §8.4 全部谓词的连续不透明 draw 区间数。 */
    public long instanceMergeEligibleRuns;
    /** 合格区间包含的 draw 总数（分子）。 */
    public long instanceMergeEligibleDraws;
    /** 扫描过的全部 draw 总数，含透明（分母；只有不透明可能合格）。 */
    public long instanceMergeTotalDraws;

    // ===== Layer 3 merge execution (C12，仅 autoInstance 开启时非零) =====
    /** 实际发出的合并实例 draw 数（一次 vkCmdDrawIndexed 覆盖一组）。 */
    public long autoMergedGroups;
    /** 被合并吸收的 draw 总数（净减 vkCmd ≈ autoMergedDraws − autoMergedGroups）。 */
    public long autoMergedDraws;
    /** 环连续预留失败 ⇒ 该 run 回退逐 draw（性能信号，非错误丢弃，不进 dropped: 行）。 */
    public long autoInstanceRangeFallback;

    // ===== pipeline cache persistence =====
    /** 落盘的 {@code VkPipelineCache} blob 大小（字节）。 */
    public long pipelineCacheSavedBytes;
    /** 启动时从磁盘读到的 blob 大小，0 表示冷启动。 */
    public long pipelineCacheLoadedBytes;

    /** 从 {@code VulkanRuntime.init()} 开始到资源/管线初始化的累计纳秒（冷启动指标）。 */
    public long runtimeInitNanos;

    /** 从 init 开始到第一帧录制完成的纳秒数（含首帧惰性管线创建/着色器编译）。 */
    public long firstFrameNanos;

    /** GLSL 适配（glslang×2 + SPIRV-Cross + 规范化）的累计纳秒。 */
    public long shaderAdaptNanos;
    /** GLSL 适配执行的次数（每个 shader 对一次）。 */
    public long shaderAdaptCount;

    /** 最近一次完成的 GPU 帧耗时（纳秒），0 表示设备不支持或尚未采到。 */
    public long gpuFrameNanos;

    // ===== frame stage timings (CPU side) =====
    /**
     * 帧收尾各阶段的累计纳秒：等 fence / acquire / 录制 / submit / present。
     *
     * <p>这些是 {@code VulkanFrameDriver.renderOneFrame} 里 CPU 侧的真实耗时，
     * 与 {@link #gpuFrameNanos}（GPU 执行时间）无关。RTS 的
     * {@code -Drts.debug.frameStats} 只能看到 "tail" 一个总数，这五项才是它的分解。</p>
     */
    public long frameWaitNanos;
    public long frameAcquireNanos;
    public long frameRecordNanos;
    public long frameSubmitNanos;
    public long framePresentNanos;
    public long frameStageTotalNanos;
    /** 统计到的帧数（用于取平均）。 */
    public long frameStageCount;

    /**
     * 当前 swapchain 实际图像数。
     *
     * <p>{@code minImageCount} 只是下限，驱动通常给 3 张。这个值决定 CPU 能领先
     * GPU/合成器多少帧：只有 2 张时，present 必须等上一张被消费，{@code vkQueuePresentKHR}
     * 就会直接阻塞在关键路径上（RTS 实测 present 占帧收尾的一半）。</p>
     */
    public int swapchainImageCount;
    /** recreate 时实际选定的 present mode（VK_PRESENT_MODE_*_KHR），bench env-anchor 归因用。 */
    public int swapchainPresentMode;

    // ===== dropped work (静默失败计数, 见 phase1 §3) =====
    /**
     * per-draw UBO 环耗尽后整段丢弃的 draw 数（含被丢弃瞬间列表里剩余的<b>全部</b>命令，
     * 不是 1）。计数点在 {@code DrawExecutor} 的两个 {@code break} 处，控制流未变。
     * 非 0 意味着画面缺内容——任何"提速"数字都必须先确认这一项为 0。
     */
    public long drawsDroppedUboOverflow;
    // DrawQueue 上限拒绝与延迟销毁失败走各自类的静态计数（DrawQueue 拿不到 stats 实例），
    // 由 summary() 读取：DrawQueue.drawsDropped() / DrawQueue.copiesDropped() /
    // VulkanDeferredReleaseQueue.failureCount()。

    // ===== build 段计时 (前端提交: 首个 draw → record 开始, 见 phase1 §4) =====
    /**
     * "前端 build" 段累计纳秒：从一帧第一次 {@code VKRenderer.renderMesh}（空 mesh
     * 丢弃之后）到 {@code DefaultFrameRecorder.recordFrame} 调 {@link #beginFrame()}
     * 闭合为止，覆盖 {@code refreshMeshBuffers + DrawCmdBuilder.build} 的全部提交成本。
     *
     * <p>三条语义偏差（读数前必读）：</p>
     * <ol>
     *   <li>窗口起点是<b>首个 draw</b>，不含首个 renderMesh 之前的场景图遍历与
     *       setter 工作 ⇒ 本值是下界估计。</li>
     *   <li>{@code readFrameBuffer()} 触发的离屏 flush（{@code VulkanRuntimeFrameLoop
     *       .flushOffscreenDraws}）内含 {@code vkDeviceWaitIdle} 与 fence 等待，这段
     *       GPU 等待也落在窗口内 ⇒ 用 {@code EnvironmentCamera} / 频繁回读的场景，
     *       该数字偏高，不能与纯前向场景直接比。</li>
     *   <li>整帧没有任何 draw 时窗口不打开、不计入平均（正确行为）。</li>
     * </ol>
     */
    public long frameBuildNanos;
    /** build 窗口起点（{@code System.nanoTime}），仅 {@link #buildStarted} 为 true 时有效。 */
    private long buildStartNs;
    private boolean buildStarted;

    /**
     * 打开本帧 build 计时窗口（幂等）：每帧只在首个 draw 处调一次
     * {@code System.nanoTime()}，热路径成本 = 一次布尔读 + 分支。
     */
    public void markBuildStartIfFirst() {
        if (!buildStarted) {
            buildStartNs = System.nanoTime();
            buildStarted = true;
        }
    }

    /**
     * 记录一帧的收尾各阶段耗时（纳秒）。
     */
    public void onFrameStages(long waitNanos, long acquireNanos, long recordNanos,
            long submitNanos, long presentNanos, long totalNanos) {
        frameWaitNanos += waitNanos;
        frameAcquireNanos += acquireNanos;
        frameRecordNanos += recordNanos;
        frameSubmitNanos += submitNanos;
        framePresentNanos += presentNanos;
        frameStageTotalNanos += totalNanos;
        frameStageCount++;
    }

    private double avgFrameStageMillis(long nanos) {
        return frameStageCount == 0 ? 0 : nanos / 1_000_000.0 / frameStageCount;
    }

    public double shaderAdaptMillis() {
        return shaderAdaptNanos / 1_000_000.0;
    }

    public double runtimeInitMillis() {
        return runtimeInitNanos / 1_000_000.0;
    }

    public double firstFrameMillis() {
        return firstFrameNanos / 1_000_000.0;
    }

    public void beginFrame() {
        // 闭合 build 计时窗口（若本帧有 draw）。recordOffscreenPasses 不调本方法，
        // 因此离屏 flush 打开的窗口会一直延续到下一次主帧 record —— 与 frameBuildNanos
        // 注释里的偏差 (2) 一致。
        if (buildStarted) {
            frameBuildNanos += System.nanoTime() - buildStartNs;
            buildStarted = false;
        }
        frameMaterialHit = 0;
        frameMaterialMiss = 0;
        frameMaterialSetWrite = 0;
        frameReflectionHit = 0;
        frameReflectionMiss = 0;
        frameLayoutHit = 0;
        frameLayoutMiss = 0;
        frameDrawCalls = 0;
    }

    public double pipelineCreateMillis() {
        return pipelineCreateNanos / 1_000_000.0;
    }

    public double shaderCompileMillis() {
        return shaderCompileNanos / 1_000_000.0;
    }

    /**
     * @return 多行汇总，供 {@code -Djme3.vulkan.stats=true} 时打印
     */
    public String summary() {
        StringBuilder sb = new StringBuilder(512);
        sb.append("[stats] pipelines: create=").append(pipelineCreate)
                .append(", inProcessHits=").append(pipelineCacheHit)
                .append(", createTime=").append(String.format(java.util.Locale.ROOT, "%.1f", pipelineCreateMillis())).append(" ms")
                .append('\n');
        sb.append("[stats] shaders: compile=").append(shaderCompile)
                .append(", compileTime=").append(String.format(java.util.Locale.ROOT, "%.1f", shaderCompileMillis())).append(" ms")
                .append(", spvCacheHits=").append(shaderCacheHit)
                .append('\n');
        sb.append("[stats] vkPipelineCache: loaded=").append(pipelineCacheLoadedBytes)
                .append(" B, saved=").append(pipelineCacheSavedBytes).append(" B")
                .append('\n');
        sb.append("[stats] runtime: init=")
                .append(String.format(java.util.Locale.ROOT, "%.1f", runtimeInitMillis()))
                .append(" ms, firstFrame=")
                .append(String.format(java.util.Locale.ROOT, "%.1f", firstFrameMillis()))
                .append(" ms\n");
        sb.append("[stats] gpu: frameTime=")
                .append(String.format(java.util.Locale.ROOT, "%.2f", gpuFrameNanos / 1_000_000.0))
                .append(" ms\n");
        if (frameStageCount > 0) {
            sb.append("[stats] frame: n=").append(frameStageCount)
                    .append(", images=").append(swapchainImageCount)
                    .append(String.format(java.util.Locale.ROOT,
                            ", total=%.3f ms, wait=%.3f, acquire=%.3f, record=%.3f, submit=%.3f, present=%.3f, build=%.3f",
                            avgFrameStageMillis(frameStageTotalNanos),
                            avgFrameStageMillis(frameWaitNanos),
                            avgFrameStageMillis(frameAcquireNanos),
                            avgFrameStageMillis(frameRecordNanos),
                            avgFrameStageMillis(frameSubmitNanos),
                            avgFrameStageMillis(framePresentNanos),
                            avgFrameStageMillis(frameBuildNanos)))
                    .append('\n');
        }
        sb.append("[stats] glslAdapter: runs=").append(shaderAdaptCount)
                .append(", time=")
                .append(String.format(java.util.Locale.ROOT, "%.1f", shaderAdaptMillis()))
                .append(" ms, diskHits=")
                .append(com.jme3.renderer.vulkan.shader.ShaderAdapterDiskCache.hits())
                .append('\n');
        sb.append("[stats] descriptors: sets=").append(descriptorSetAlloc)
                .append(", materialSets=").append(materialSetAlloc)
                .append(", materialWrites=").append(materialSetWrite)
                .append(", poolGrow=").append(materialPoolGrow)
                .append('\n');
        sb.append("[stats] draws: total=").append(drawCalls)
                .append(", uboBytes=").append(uboBytes)
                .append('\n');
        sb.append("[stats] meshUpload: vboCreate=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager.meshVboCreateCount())
                .append(", vboDestroy=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager.meshVboDestroyCount())
                .append(", bytes=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager.meshUploadBytes())
                .append(", indexUploads=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager.indexUploadCount())
                .append(", fullRebuild=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager.meshFullRebuildCount())
                .append(", bufferWrites=")
                .append(com.jme3.renderer.vulkan.resource.VkResourceFactory.uploadWriteCount())
                .append('\n');
        sb.append("[stats] pipelineResolve: hit=").append(pipelineResolveHit)
                .append(", miss=").append(pipelineResolveMiss)
                .append(", hitRate=")
                .append(String.format(java.util.Locale.ROOT, "%.2f%%",
                        pipelineResolveHit * 100.0
                                / Math.max(1L, pipelineResolveHit + pipelineResolveMiss)))
                .append(", emptyMeshSkipped=").append(emptyMeshSkipped)
                .append('\n');
        sb.append("[stats] reflection: hit=").append(reflectionHit)
                .append(", miss=").append(reflectionMiss)
                .append("; layouts: hit=").append(layoutHit)
                .append(", miss=").append(layoutMiss)
                .append('\n');
        // 缓存压力信号（C7）：性能降级而非错误丢弃——刻意不进 dropped: 行，
        // gpuSmoke 的 dropped 闸只认错误，超限是合法的压力读数。
        sb.append("[stats] cachePressure: materialEntryOverflow=").append(materialEntryOverflow)
                .append(", samplerBindingOverflow=").append(samplerBindingOverflow)
                .append('\n');
        // Layer 3 Q4a（C8 spike）：合并白名单的结构占比。纯计数、与 present regime 无关；
        // 仅在 -Djme3.vulkan.debug.profiling=true 下累计，未开启时全零。
        sb.append("[stats] instanceMerge: eligibleRuns=").append(instanceMergeEligibleRuns)
                .append(", eligibleDraws=").append(instanceMergeEligibleDraws)
                .append(", totalDraws=").append(instanceMergeTotalDraws)
                .append(", share=")
                .append(String.format(java.util.Locale.ROOT, "%.1f%%",
                        instanceMergeEligibleDraws * 100.0
                                / Math.max(1L, instanceMergeTotalDraws)))
                .append(" (count only, not time)\n");
        // C12 合并执行实况：仅 autoInstance 开启时非零。净减 vkCmd ≈ mergedDraws − mergedGroups。
        sb.append("[stats] mergeExec: groups=").append(autoMergedGroups)
                .append(", absorbedDraws=").append(autoMergedDraws)
                .append(", netVulkanDrawsReduced=").append(autoMergedDraws - autoMergedGroups)
                .append(", rangeFallback=").append(autoInstanceRangeFallback)
                .append('\n');
        // 单独一行，方便脚本 grep；四项必须全 0（phase1 §8 决策单）。
        sb.append("[stats] dropped: uboOverflow=").append(drawsDroppedUboOverflow)
                .append(", queueFull=").append(com.jme3.renderer.vulkan.render.DrawQueue.drawsDropped())
                .append(", copiesFull=").append(com.jme3.renderer.vulkan.render.DrawQueue.copiesDropped())
                .append(", releaseFailures=")
                .append(com.jme3.renderer.vulkan.resource.manager.VulkanDeferredReleaseQueue.failureCount())
                .append('\n');
        return sb.toString();
    }
}
