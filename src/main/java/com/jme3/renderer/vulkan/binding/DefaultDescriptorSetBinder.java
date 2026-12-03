package com.jme3.renderer.vulkan.binding;

import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.binding.DescriptorBindRequest;
import com.jme3.renderer.vulkan.binding.DescriptorBindResult;
import com.jme3.renderer.vulkan.binding.DescriptorSetBinder;
import com.jme3.renderer.vulkan.binding.HighFrequencySetProvider;
import com.jme3.renderer.vulkan.binding.FrameSetCache;
import com.jme3.renderer.vulkan.binding.PlanDrivenSetResolver;
import com.jme3.renderer.vulkan.cmd.ComputeCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.pipeline.VulkanPipeline;
import com.jme3.renderer.vulkan.reflection.BindingPlanEntry;
import com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan;
import com.jme3.renderer.vulkan.reflection.SetBindingPlan;
import com.jme3.texture.Texture;

/**
 * 默认描述符绑定器实现。
 *
 * 协调 PlanDrivenSetResolver（计划驱动的描述符集解析）、
 * FrameSetCache（按帧缓存）和 ObjectHighBindingProvider（对象级高频绑定）
 * 三个组件，完成每帧描述符集的分配、写入和绑定。
 */
public final class DefaultDescriptorSetBinder implements DescriptorSetBinder {

    private final VulkanRuntime runtime;
    private final FrameSetCache frameSetCache;
    private final HighFrequencySetProvider highProvider;

    private final PlanDrivenSetResolver planDrivenResolver;

    /** 最近一次解析出来的绑定结果（快路径命中时就地刷新 dynamic offset）。 */
    private DescriptorBindResult resultWrapper;

    // ===== 连续同批次 draw 的绑定结果复用 =====
    private PipelineDescriptorBindingPlan fastPlan;
    private Object fastPipelineKey;
    private Texture fastTex0;
    private Texture fastLight;
    private Texture fastExtra;
    private int fastCustomCount;
    /** 快路径可记忆的自定义 sampler 上限（与 {@link DrawCmd#customImageTextures} 同宽）。 */
    static final int MAX_CUSTOM_TEXTURES = 32;
    private final Texture[] fastCustomTextures = new Texture[MAX_CUSTOM_TEXTURES];
    private int fastFrameIndex = -1;
    private int fastDynamicOffset;
    private boolean fastValid;

    public DefaultDescriptorSetBinder(VulkanRuntime runtime) {
        this(runtime, new FrameSetCache(), null);
    }

    public DefaultDescriptorSetBinder(VulkanRuntime runtime,
            FrameSetCache frameSetCache,
            HighFrequencySetProvider highProvider) {
        if (runtime == null) {
            throw new IllegalArgumentException("runtime is null");
        }
        this.runtime = runtime;
        this.frameSetCache = (frameSetCache != null) ? frameSetCache : new FrameSetCache();
        this.highProvider = highProvider;
        this.planDrivenResolver = new PlanDrivenSetResolver(runtime);
    }

    @Override
    public DescriptorBindResult bindForDraw(DescriptorBindRequest req) {
        if (req == null) throw new IllegalArgumentException("req is null");

        VulkanPipeline pipeline = req.pipeline;
        DrawCmd dc = req.drawCmd;

        if (pipeline == null || dc == null) throw new IllegalArgumentException("req missing pipeline/drawCmd");

        int setCount = pipeline.getDescriptorSetLayoutCount();
        if (setCount <= 0) throw new IllegalStateException("pipeline setCount <= 0");

        PipelineDescriptorBindingPlan bindingPlan = dc.bindingPlan;
        if (bindingPlan == null) {
            // 构建期没解析到 plan 时兜底（正常路径不会走到这里）
            bindingPlan = runtime.getPipelineBindingPlan(dc.pipelineKey);
        }
        if (bindingPlan == null || bindingPlan.sets == null || bindingPlan.sets.isEmpty()) {
            throw new IllegalStateException("No reflection binding plan for pipeline: " + dc.pipelineKey);
        }

        // --- 快路径：同一帧内，pipeline 与“材质输入（纹理）”都没变的连续 draw，
        //     描述符集句柄必然相同，只有 per-draw dynamic offset 会变。
        //     此时只需改写 offset，跳过整套 key 构建 / 哈希 / 缓存查找。 ---
        Object pipelineKey = dc.pipelineKey;
        if (fastValid
                && bindingPlan == fastPlan
                && pipelineKey == fastPipelineKey
                && req.frameIndex == fastFrameIndex
                && sameMaterialInputs(dc)) {
            if (req.dynamicOffset != fastDynamicOffset) {
                patchDynamicOffsets(req);
                fastDynamicOffset = req.dynamicOffset;
            }
            return resultWrapper;
        }

        DescriptorBindResult result = processBindingPlan(req, pipeline, setCount, bindingPlan);

        // 句柄每次都变的应用级资源（UBO/SSBO/storage image）不参与复用
        if (pipelineKey != null && !hasAppBoundResources(req, bindingPlan)) {
            fastPlan = bindingPlan;
            fastPipelineKey = pipelineKey;
            fastFrameIndex = req.frameIndex;
            fastDynamicOffset = req.dynamicOffset;
            fastValid = rememberMaterialInputs(dc);
        } else {
            fastValid = false;
        }

        return result;
    }

    /**
     * 本 draw 的材质输入（纹理）是否和上次建立缓存时完全一致。
     *
     * <p>描述符集里随材质变化的内容就是这些纹理：tex0 / light / extra 以及
     * 材质其它 sampler（{@code customImageTextures}）。比较引用即可。</p>
     *
     * <p><b>依赖的不变量</b>：{@link #rememberMaterialInputs} 记住的快照必须<b>完整</b>——
     * “计数相等 + 前 N 个纹理身份相同”只有在 N = 该 draw 的全部自定义 sampler 数时，
     * 才能证明输入完全一致。超容量的 draw 若被截断记忆（旧实现 {@code Math.min}），
     * 下一个恰好 32 个 sampler 且前 32 相同的 draw 会误命中快路径，槽位 33..N 串材质。</p>
     */
    private boolean sameMaterialInputs(DrawCmd dc) {
        if (dc.jmeTex0Snapshot != fastTex0
                || dc.jmeLightSnapshot != fastLight
                || dc.jmeExtraSnapshot != fastExtra
                || dc.customImageCount != fastCustomCount) {
            return false;
        }
        Texture[] cur = dc.customImageTextures;
        for (int i = 0, n = fastCustomCount; i < n; i++) {
            if (cur[i] != fastCustomTextures[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return false 表示该 draw 的自定义 sampler 数超出记忆容量（{@value #MAX_CUSTOM_TEXTURES}）：
     *         不记快照、快路径失效，宁可每 draw 走慢路径也不许截断比较。
     */
    private boolean rememberMaterialInputs(DrawCmd dc) {
        if (dc.customImageCount > fastCustomTextures.length) {
            return false;
        }
        fastTex0 = dc.jmeTex0Snapshot;
        fastLight = dc.jmeLightSnapshot;
        fastExtra = dc.jmeExtraSnapshot;
        int n = dc.customImageCount;
        System.arraycopy(dc.customImageTextures, 0, fastCustomTextures, 0, n);
        for (int i = n; i < fastCustomCount; i++) {
            fastCustomTextures[i] = null;
        }
        fastCustomCount = n;
        return true;
    }

    /**
     * 计划里是否存在被应用级资源顶替的绑定（UBO / SSBO / storage image）。
     *
     * <p>这类句柄由应用逐 draw 提供，不能假设连续 draw 一致。</p>
     */
    private static boolean hasAppBoundResources(DescriptorBindRequest req, PipelineDescriptorBindingPlan bindingPlan) {
        DrawCmd dc = req.drawCmd;
        if (dc == null) {
            return false;
        }
        for (int i = 0, n = bindingPlan.sets.size(); i < n; i++) {
            SetBindingPlan sp = bindingPlan.sets.get(i);
            if (sp == null) {
                continue;
            }
            int[] uboBindings = sp.uniformBufferBindings;
            for (int b = 0, bn = uboBindings.length; b < bn; b++) {
                int binding = uboBindings[b];
                if (binding >= 0 && binding < 16 && dc.ubos[binding] != null) {
                    return true;
                }
            }
            for (int b = 0, bn = sp.bindings.size(); b < bn; b++) {
                BindingPlanEntry e = sp.bindings.get(b);
                if (e == null || e.binding < 0 || e.binding >= 16) {
                    continue;
                }
                if (e.kind == BindingPlanEntry.DescriptorKind.STORAGE_BUFFER && dc.ssbos[e.binding] != null) {
                    return true;
                }
                if (e.kind == BindingPlanEntry.DescriptorKind.STORAGE_IMAGE && dc.images[e.binding] != null) {
                    return true;
                }
            }
        }
        return false;
    }
    
    @Override
    public DescriptorBindResult bindForCompute(DescriptorBindRequest req) {
        if (req == null) throw new IllegalArgumentException("req is null");

        // 计算路径会覆盖 resultWrapper，绘制快路径必须失效
        fastValid = false;
        VulkanPipeline pipeline = req.pipeline;
        ComputeCmd cc = req.computeCmd;

        if (pipeline == null || cc == null) throw new IllegalArgumentException("req missing pipeline/computeCmd");

        int setCount = pipeline.getDescriptorSetLayoutCount();
        if (setCount <= 0) return new DescriptorBindResult(0, new long[0], new int[0]);

        PipelineDescriptorBindingPlan bindingPlan = runtime.getComputeBindingPlan(cc.pipelineKey);
        if (bindingPlan == null || bindingPlan.sets == null || bindingPlan.sets.isEmpty()) {
            return new DescriptorBindResult(0, new long[0], new int[0]);
        }

        return processBindingPlan(req, pipeline, setCount, bindingPlan);
    }

    /**
     * 按绑定计划解析并写入本 draw 需要的所有描述符集。
     *
     * <p>只在“快路径未命中”（换 pipeline / 换材质 / 换帧）时执行，因此这里可以
     * 直接分配结果数组（{@link #resultWrapper} 每次重建）：</p>
     * <ul>
     *   <li>每次重建都产生一个新的 {@link DescriptorBindResult} 对象，
     *       {@code DrawExecutor} 才能用“对象是否同一个”判断绑定状态是否还有效；</li>
     *   <li>常见的连续同材质 draw 走快路径，不再分配。</li>
     * </ul>
     */
    private DescriptorBindResult processBindingPlan(DescriptorBindRequest req, VulkanPipeline pipeline, int setCount, PipelineDescriptorBindingPlan bindingPlan) {
        int setTotal = 0;
        int dynamicTotal = 0;
        for (int i = 0, n = bindingPlan.sets.size(); i < n; i++) {
            SetBindingPlan sp = bindingPlan.sets.get(i);
            if (sp == null || sp.setIndex < 0 || sp.setIndex >= setCount) {
                continue;
            }
            setTotal++;
            for (int b = 0, bn = sp.bindings.size(); b < bn; b++) {
                BindingPlanEntry e = sp.bindings.get(b);
                if (e != null && e.dynamic) {
                    dynamicTotal++;
                }
            }
        }

        int[] setIndices = new int[setTotal];
        long[] setHandles = new long[setTotal];
        int[] dynamicOffsets = new int[dynamicTotal];
        int[] dynamicSetIndices = new int[dynamicTotal];

        int setIdx = 0;
        int dynIdx = 0;
        for (int i = 0, n = bindingPlan.sets.size(); i < n; i++) {
            SetBindingPlan setPlan = bindingPlan.sets.get(i);
            if (setPlan == null) continue;
            int setIndex = setPlan.setIndex;
            if (setIndex < 0 || setIndex >= setCount) continue;

            long setLayout = pipeline.getDescriptorSetLayoutAt(setIndex);
            if (setLayout == 0L) continue;

            long setHandle = planDrivenResolver.resolveAndWriteSet(req, setPlan, setLayout);
            if (setHandle == 0L) throw new IllegalStateException("Failed to resolve descriptor set for set=" + setIndex);

            setIndices[setIdx] = setIndex;
            setHandles[setIdx] = setHandle;
            setIdx++;

            for (int b = 0, bn = setPlan.bindings.size(); b < bn; b++) {
                BindingPlanEntry e = setPlan.bindings.get(b);
                if (e != null && e.dynamic) {
                    // 应用级 UBO 不参与 per-draw 动态偏移
                    boolean appUbo = req.drawCmd != null && e.binding >= 0 && e.binding < 16
                            && req.drawCmd.ubos[e.binding] != null;
                    dynamicOffsets[dynIdx] = appUbo ? 0 : req.dynamicOffset;
                    dynamicSetIndices[dynIdx] = setIndex;
                    dynIdx++;
                }
            }
        }

        DescriptorBindResult result = DescriptorBindResult.ofSparse(
                setIndices, setHandles, dynamicOffsets, dynamicSetIndices);
        resultWrapper = result;
        return result;
    }

    /**
     * 刷新复用结果里的 dynamic offset。
     *
     * <p>只有通过快路径复用时才会走到这里，而建立快路径缓存的前提是
     * “没有应用级 UBO/SSBO/storage image”，因此所有 dynamic 槽位都跟随
     * per-draw offset。</p>
     */
    private void patchDynamicOffsets(DescriptorBindRequest req) {
        DescriptorBindResult res = resultWrapper;
        if (res == null) {
            return;
        }
        int[] offsets = res.dynamicOffsets;
        for (int i = 0, n = offsets.length; i < n; i++) {
            offsets[i] = req.dynamicOffset;
        }
    }

    @Override
    public void beginFrame(int frameIndex) {
        // 帧切换：描述符池被重置，上一帧的句柄全部失效
        fastValid = false;
        fastFrameIndex = -1;
        fastPlan = null;
        fastPipelineKey = null;
        fastTex0 = null;
        fastLight = null;
        fastExtra = null;
        fastCustomCount = 0;
        planDrivenResolver.beginFrame(frameIndex);
        if (highProvider != null) {
            highProvider.beginFrame(frameIndex);
        }
    }

    @Override
    public void cleanup() {
        planDrivenResolver.cleanup();
        frameSetCache.clearAll();
        fastValid = false;
        fastFrameIndex = -1;
        fastPlan = null;
        fastPipelineKey = null;
        fastTex0 = null;
        fastLight = null;
        fastExtra = null;
        fastCustomCount = 0;
        resultWrapper = null;
        if (highProvider != null) {
            highProvider.cleanup();
        }
    }
}
