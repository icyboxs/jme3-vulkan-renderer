package com.jme3.renderer.vulkan.cmd;

import com.jme3.material.MatParam;
import com.jme3.material.MatParamTexture;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.pipeline.VkVariantKey;
import com.jme3.renderer.vulkan.reflection.ParamBindingPlan;
import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats;
import com.jme3.renderer.vulkan.shader.ShaderSourceExtractor;
import com.jme3.renderer.vulkan.shader.UboDataPacker;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.texture.Texture;
import com.jme3.util.ListMap;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.ConsoleHandler;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class DrawCmdBuilder {

    private static final Logger logger = Logger.getLogger(DrawCmdBuilder.class.getName());

    private static final com.jme3.scene.VertexBuffer.Type[] VB_TYPES =
            com.jme3.scene.VertexBuffer.Type.values();

    private final VulkanRuntime runtime;
    private final ShaderSourceExtractor shaderExtractor;
    private final VulkanRuntimeStats stats;

    // 每个（Shader × 纹理组合）一个「材质解析条目」。
    // 不能用 Material 做 key —— FrontendStateTracker 目前从不设置 currentMaterial，
    // s.material 恒为 null。jME 里大量 Material 共享同一个 Shader（RTS 实测 204 个
    // Material 只有 10 个 Shader），所以 Shader 只是「候选集」，真正的区分键是
    // (shader, tex0, light, extra, unit3..15 指纹)。tex0/light/extra 覆盖纹理单元
    // 0/1/2；指纹（TextureFingerprint）覆盖 3..15 —— 缓存的 samplerSlots[] 解析自
    // binding plan 的全部单元，键必须与之一样宽（C7b：只比 0/1/2 会让仅 unit≥3
    // 不同的材质串纹理、存活材质换 unit≥3 纹理不生效）。
    private static final int MATERIAL_ENTRY_LIMIT = 4096;

    private static final class MaterialEntry {
        Texture srcTex0;
        Texture srcLight;
        Texture srcExtra;
        /** 创建条目时快照的 unit 3..15 指纹（键的第 4 个维度，C7b）。 */
        long srcFingerprint;
        ShaderSourceExtractor.CachedShaderData csd;
        MaterialSnapshotKey materialKey;
        MaterialResolvePlan resolvePlan;
        VkVariantKey variant;
        Texture tex0;
        Texture light;
        Texture extra;
        boolean useWhiteTex0;
        boolean useWhiteLight;
        boolean useWhiteExtra;
        long tex0Sampler;
        long lightSampler;
        long extraSampler;
        final ParamBindingPlan.BindingSlot[] samplerSlots =
                new ParamBindingPlan.BindingSlot[32];
        final Texture[] samplerTextures = new Texture[32];
        /** -1 = 尚未解析 sampler 槽位。 */
        int samplerCount = -1;
        MaterialBatchKey batchKey;

        /** 该材质的管线变体（通常 1~2 个）。 */
        final StaticVariant[] variants = new StaticVariant[4];
        int variantCount;
        int variantNext;
    }

    /**
     * 同一个 Shader 下的多个纹理组合（一般 1~3 个）。
     *
     * <p><b>每列表上限 {@value #MAX_ENTRIES}（C7，阶段 2 审阅挂账落实）</b>：C7b 之后
     * unit≥3 指纹成为键维度，「高频换 unit≥3 纹理」的场景会持续新建 entry，且
     * {@code samplerTextures[]} 强引用滞留旧 Texture。超限后 find 照做、add 不入列
     * （该 draw 用临时 entry），把组合爆炸降级为性能损失而非泄漏。<b>不得</b>改为 LRU
     * 顶掉在用条目——C7b 教训：缓存键的维度不能少于被缓存数据的区分度，顶替等于按
     * 不完整键复用。</p>
     */
    private static final class MaterialEntryList {
        /** 每-shader 纹理组合上限（RTS 实测最坏 ~20/列表，64 留足余量）。 */
        static final int MAX_ENTRIES = 64;

        MaterialEntry[] items = new MaterialEntry[2];
        int count;

        MaterialEntry find(Texture tex0, Texture light, Texture extra, long fingerprint) {
            for (int i = 0; i < count; i++) {
                MaterialEntry e = items[i];
                if (e.srcTex0 == tex0 && e.srcLight == light && e.srcExtra == extra
                        && e.srcFingerprint == fingerprint) {
                    return e;
                }
            }
            return null;
        }

        /** @return false 表示列表已满、该 entry 未入缓存（本 draw 仍正常使用它）。 */
        boolean add(MaterialEntry e) {
            if (count >= MAX_ENTRIES) {
                return false;
            }
            if (count == items.length) {
                items = java.util.Arrays.copyOf(items, count * 2);
            }
            items[count++] = e;
            return true;
        }
    }

    private final java.util.IdentityHashMap<Shader, MaterialEntryList> materialEntries =
            new java.util.IdentityHashMap<>();

    // meshGpu 缓存（用 mesh 身份 + 管理器代数保证失效安全）
    private Mesh cachedMeshGpuMesh;
    private long cachedMeshGpuGen = -1L;
    private com.jme3.renderer.vulkan.mesh.VkMeshGpu cachedMeshGpu;

    // WVP uniform 缓存（按 shader 对象）
    private Shader cachedWvpShader;
    private com.jme3.shader.Uniform cachedWvpUniform;

    // push constant 字段 → Uniform 引用缓存
    private Shader cachedPcShader;
    private com.jme3.renderer.vulkan.resource.VkPushConstantLayout cachedPcLayout;
    private com.jme3.shader.Uniform[] cachedPcUniforms;

    // 整个静态管线状态（shader/material/renderState/pass/mesh 布局/alpha）不变时，
    // 直接复用已解析的 pipeline / layout / binding plan。
    //
    // 关键点：这里用 mesh 的「布局签名」而不是 mesh 对象身份。jME 里每个 Geometry
    // 都有独立的 Mesh 实例，按身份比较会让快路径永不命中（RTS 实测 800 draw/帧全部
    // 重建 pipeline key，占 Java CPU 的 39%）。
    /**
     * 单个（材质 × 管线状态）组合已解析的 Vulkan 资源。
     *
     * <p>挂在 {@link MaterialEntry} 上而不是全局数组：不同材质天然互斥，
     * 全局 8 槽缓存在「材质多、draw 多」的场景会互相冲刷（RTS 实测命中率只有
     * ~50%）。一个材质通常只有 1~2 个变体（不透明 / 半透明、主窗口 / 离屏）。</p>
     */
    private static final class StaticVariant {
        long renderStateSig;
        com.jme3.texture.FrameBuffer frameBuffer;
        long meshSig;
        boolean alphaToCoverage;
        VkPipelineKey key;
        com.jme3.renderer.vulkan.pipeline.VulkanPipeline pipeline;
        VkUboLayout uboLayout;
        int pushConstantSize;
        com.jme3.renderer.vulkan.resource.VkPushConstantLayout pushConstantLayout;
        com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan bindingPlan;
    }

    /** 慢路径复用的暂存数组（避免每 draw 分配 int[16]×2）。 */
    private final int[] scratchComponentCounts = new int[VB_TYPES.length];
    private final int[] scratchLocations = new int[VB_TYPES.length];

    // 每个 UBO 字段对应的 Uniform 引用（避免每 draw 按名字查 HashMap）
    private Shader cachedUboShader;

    private static final ConcurrentHashMap<String, String> PARAM_NAME_CACHE = new ConcurrentHashMap<>();

    /** bindMaterialSamplers 超容量丢弃的一次性告警开关（C7）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean SAMPLER_OVERFLOW_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    private static int debugFrameCount = 0;
    private static int debugDrawCountInFrame = 0;

    static {
        if (VkDebugFlags.UBO_DEBUG_LOG) {
            logger.setLevel(Level.FINE);
            ConsoleHandler handler = new ConsoleHandler();
            handler.setLevel(Level.FINE);
            logger.setUseParentHandlers(false);
            logger.addHandler(handler);
        }
    }

    public DrawCmdBuilder(VulkanRuntime runtime) {
        this.runtime = runtime;
        this.stats = runtime == null ? null : runtime.getStats();
        this.shaderExtractor = new ShaderSourceExtractor(
                runtime == null ? null : runtime.getStats(),
                runtime == null ? null : runtime::isLinearizeSrgbImages);
    }

    public static void beginDebugFrame() {
        debugDrawCountInFrame = 0;
    }

    public static void endDebugFrame() {
        if (VkDebugFlags.UBO_DEBUG_LOG && debugDrawCountInFrame > 0 && debugFrameCount < VkDebugFlags.UBO_DEBUG_MAX_FRAMES) {
            debugFrameCount++;
        }
    }

    public void deleteShader(Shader shader) {
        shaderExtractor.deleteShader(shader);
        if (shader != null) {
            materialEntries.remove(shader);
        }
    }

    public ComputeCmd buildCompute(int groupX, int groupY, int groupZ, RendererStateSnapshot s) {
        if (s == null || s.shader == null) {
            return null;
        }
        ComputeCmd cmd = ComputeCmd.acquire();
        cmd.groupX = groupX;
        cmd.groupY = groupY;
        cmd.groupZ = groupZ;
        cmd.shader = s.shader;
        System.arraycopy(s.ssbos, 0, cmd.ssbos, 0, 16);
        System.arraycopy(s.images, 0, cmd.images, 0, 16);

        ShaderSourceExtractor.CachedShaderData csd = shaderExtractor.getOrBuild(s.shader);

        if (csd.finalCompSrc == null) {
            cmd.recycle();
            return null;
        }

        cmd.compSrc = csd.compSrc;
        cmd.compDefines = csd.compDefines;
        cmd.finalCompSrc = csd.finalCompSrc;
        cmd.compHash = csd.compHash;
        cmd.pipelineKey = new com.jme3.renderer.vulkan.pipeline.VkComputePipelineKey(cmd.compHash);

        runtime.getOrCreateComputePipeline(cmd.pipelineKey, cmd.finalCompSrc);

        VkUboLayout compLayout = runtime.getPipelineUboLayoutForCompute(cmd.pipelineKey);
        if (compLayout != null && compLayout.sliceSize > 0 && compLayout.fields != null) {
            logUboLayout(compLayout, "Compute");
            for (VkUboLayout.UboField f : compLayout.fields) {
                int idx = f.offset / 4;
                if (idx < 0 || idx >= cmd.uboData.length) {
                    logger.warning(() -> String.format("Compute UBO 索引越界: %s offset=%d idx=%d max=%d",
                            f.name, f.offset, idx, cmd.uboData.length));
                    continue;
                }
                com.jme3.shader.Uniform u = s.shader.getUniform(f.name);
                Object value = (u != null) ? u.getValue() : null;
                java.nio.FloatBuffer multiData = (u != null) ? u.getMultiData() : null;
                if (value != null || multiData != null) {
                    logUboWrite(f, idx, value != null ? value : multiData);
                    UboDataPacker.writeUboField(f, value, multiData, cmd.uboData, idx);
                }
            }
            logUboHexDump(cmd.uboData, compLayout.sliceSize / 4);
        }
        return cmd;
    }

    /** 兼容面：供没有 {@code MeshManager.refresh} 上下文的调用方使用（内部走单槽缓存路径）。 */
    public DrawCmd build(Mesh mesh, int lod, int count, VertexBuffer[] instanceData, RendererStateSnapshot s) {
        return build(mesh, lod, count, instanceData, s, null);
    }

    /**
     * @param preResolvedMeshGpu {@code MeshManager.refresh} 刚确认有效的 VkMeshGpu（可为 null）。
     *                           非 null 时直接复用，跳过本类的单槽缓存查找；null 时走原路径。
     */
    public DrawCmd build(Mesh mesh, int lod, int count, VertexBuffer[] instanceData,
            RendererStateSnapshot s, com.jme3.renderer.vulkan.mesh.VkMeshGpu preResolvedMeshGpu) {
        DrawCmd dc = DrawCmd.acquire();
        dc.mesh = mesh;
        dc.lod = lod;
        dc.count = count;
        dc.instanceCount = Math.max(1, count);
        dc.instanceData = instanceData;
        dc.objectId = (mesh != null) ? System.identityHashCode(mesh) : 0;
        dc.renderState = s.renderState;
        dc.frameBuffer = s.frameBuffer;
        dc.frameBufferLayer = s.fbColorLayer;
        dc.frameBufferLevel = s.fbColorLevel;
        dc.frameBufferDepthLayer = s.fbDepthLayer;
        dc.frameBufferDepthLevel = s.fbDepthLevel;
        dc.clearColor = s.clearColor;
        dc.clearDepth = s.clearDepth;
        dc.clearStencil = s.clearStencil;
        dc.backgroundColor = dc.backgroundColorSnapshot.set(s.backgroundColor);

        // 基础视口与裁切参数
        dc.vpX = s.vpX;
        dc.vpY = s.vpY;
        dc.vpW = s.vpW;
        dc.vpH = s.vpH;
        dc.clipEnabled = s.clipEnabled;
        dc.clipX = s.clipX;
        dc.clipY = s.clipY;
        dc.clipW = s.clipW;
        dc.clipH = s.clipH;
        dc.depthRangeStart = s.depthRangeStart;
        dc.depthRangeEnd = s.depthRangeEnd;

        System.arraycopy(s.ssbos, 0, dc.ssbos, 0, 16);
        System.arraycopy(s.ubos, 0, dc.ubos, 0, 16);
        System.arraycopy(s.images, 0, dc.images, 0, 16);
        if (mesh != null) {
            if (preResolvedMeshGpu != null) {
                // refresh 刚确认这就是 mesh 的当前缓存条目：任何会使其失效的变化
                // （destroy / 整网格重建 / GC 回收）都会自增 generation 并让 refresh
                // 返回 null，所以这里可以直接复用，不再查表。
                dc.meshGpu = preResolvedMeshGpu;
            } else {
                long gen = runtime.meshGeneration();
                if (mesh == cachedMeshGpuMesh && gen == cachedMeshGpuGen && cachedMeshGpu != null) {
                    dc.meshGpu = cachedMeshGpu;
                } else {
                    dc.meshGpu = runtime.getOrCreateMeshGpu(mesh);
                    cachedMeshGpuMesh = mesh;
                    cachedMeshGpuGen = gen;
                    cachedMeshGpu = dc.meshGpu;
                }
            }
        }

        // ---- 材质 / 着色器解析：按 (Shader, 纹理组合) 缓存（命中后零分配、零查表） ----
        MaterialEntry materialEntry = null;
        if (s.shader != null) {
            MaterialEntryList list = materialEntries.get(s.shader);
            if (list != null) {
                materialEntry = list.find(s.tex0, s.light, s.extra, s.texFingerprint);
            }
            if (materialEntry == null) {
                materialEntry = createMaterialEntry(s);
                if (list == null) {
                    if (materialEntries.size() >= MATERIAL_ENTRY_LIMIT) {
                        materialEntries.clear();
                    }
                    list = new MaterialEntryList();
                    materialEntries.put(s.shader, list);
                }
                if (!list.add(materialEntry)) {
                    // 每列表上限（64）已满：本 draw 用临时 entry，性能损失而非错误——
                    // 计数进 cachePressure 行，不进 dropped:（gpuSmoke 的闸只认错误丢弃）。
                    if (stats != null) {
                        stats.materialEntryOverflow++;
                    }
                }
            }
        }

        if (s.shader != null) {
            ShaderSourceExtractor.CachedShaderData csd = (materialEntry != null)
                    ? materialEntry.csd
                    : shaderExtractor.getOrBuild(s.shader);
            dc.vertSrc = csd.vertSrc;
            dc.tescSrc = csd.tescSrc;
            dc.teseSrc = csd.teseSrc;
            dc.geomSrc = csd.geomSrc;
            dc.fragSrc = csd.fragSrc;
            dc.vertDefines = csd.vertDefines;
            dc.fragDefines = csd.fragDefines;
            dc.finalVertSrc = csd.finalVertSrc;
            dc.finalTescSrc = csd.finalTescSrc;
            dc.finalTeseSrc = csd.finalTeseSrc;
            dc.finalGeomSrc = csd.finalGeomSrc;
            dc.finalFragSrc = csd.finalFragSrc;
            dc.vertHash = csd.vertHash;
            dc.fragHash = csd.fragHash;
            dc.shaderStages = csd.stageSet();
        }

        // 处理 WVP 矩阵
        if (s.wvp != null) {
            dc.wvpSnapshot.set(s.wvp);
        } else {
            Matrix4f wvp = wvpUniformValue(s.shader);
            dc.wvpSnapshot.set(wvp != null ? wvp : Matrix4f.IDENTITY);
        }

        // --- Debug: shader summary (first N draws per frame) ---
        boolean debugEnabled = isDebugEnabled();
        if (debugEnabled) {
            logShaderSummary(s);
        }

        // 颜色由 UBO 打包阶段直接从 shader uniform 读取，这里只解析材质快照。
        if (materialEntry != null) {
            applyMaterialEntry(dc, materialEntry);
        } else {
            applyUncachedMaterial(dc, s);
        }

        // 静态管线状态（材质条目 + renderState 值签名 + frameBuffer + mesh 布局 + alpha）
        // 全部未变时，复用已解析的 pipeline / layout / binding plan。
        long meshSig = (instanceData == null) ? meshLayoutSignature(mesh) : -1L;
        long rsSig = renderStateSignature(s.renderState);
        StaticVariant staticHit = (materialEntry != null && meshSig != -1L)
                ? lookupStaticEntry(materialEntry, rsSig, s.frameBuffer, meshSig, s.alphaToCoverage)
                : null;

        boolean resolvedFromCache = false;
        if (staticHit != null) {
            dc.pipelineKey = staticHit.key;
            dc.pipeline = staticHit.pipeline;
            dc.uboLayout = staticHit.uboLayout;
            dc.pushConstantSize = staticHit.pushConstantSize;
            dc.pcLayout = staticHit.pushConstantLayout;
            dc.bindingPlan = staticHit.bindingPlan;
            resolvedFromCache = true;
            if (stats != null) {
                stats.pipelineResolveHit++;
            }

            // 回归校验：开启后每次命中都重算完整 key，确认值签名没有漏掉任何管线输入。
            if (VkDebugFlags.PIPELINE_CACHE_VERIFY) {
                VkPipelineKey expected = buildPipelineKey(dc, mesh, instanceData, s);
                if (expected == null || !expected.equals(staticHit.key)) {
                    throw new IllegalStateException(
                            "pipeline static cache mismatch: cached=" + staticHit.key
                                    + " expected=" + expected);
                }
            }
        } else if (dc.shaderStages != null && dc.shaderStages.hasVertex()
                && dc.shaderStages.hasFragment()) {
            dc.pipelineKey = buildPipelineKey(dc, mesh, instanceData, s);
        }

        // 处理 Pipeline 布局与数据写入
        if (dc.pipelineKey != null) {
            if (!resolvedFromCache) {
                dc.pipeline = runtime.getOrCreatePipeline(dc.pipelineKey, dc.shaderStages);
                dc.uboLayout = runtime.getPipelineUboLayout(dc.pipelineKey);
                dc.pushConstantSize = runtime.getPipelinePushConstantSize(dc.pipelineKey);
                dc.pcLayout = runtime.getPipelinePushConstantLayout(dc.pipelineKey);
                dc.bindingPlan = runtime.getPipelineBindingPlan(dc.pipelineKey);
                if (stats != null) {
                    stats.pipelineResolveMiss++;
                }

                if (materialEntry != null && meshSig != -1L) {
                    storeStaticEntry(materialEntry, rsSig, s.frameBuffer, meshSig, s.alphaToCoverage,
                            dc.pipelineKey, dc.pipeline, dc.uboLayout,
                            dc.pushConstantSize, dc.pcLayout, dc.bindingPlan);
                }
            }
            VkUboLayout drawLayout = dc.uboLayout != null ? dc.uboLayout : VkUboLayout.empty();

            if (debugEnabled) {
                logUboLayout(drawLayout, "Graphics");
                if (s.shader != null) {
                    logShaderUniforms(s.shader);
                }
            }

            if (drawLayout != null && drawLayout.fields != null && drawLayout.fields.length > 0) {
                dc.ensureUboCapacity(drawLayout.sliceSize / 4);
                dc.uboUsedFloats = drawLayout.sliceSize / 4;
                packUboForDraw(dc, drawLayout, s);
                if (debugEnabled) {
                    logUboHexDump(dc.uboData, drawLayout.sliceSize / 4);
                }
            }

            // per-object uniform → push constant（UBO 因此只剩每帧/每材质常量）
            dc.uboIsStatic = packPushConstants(dc, s.shader);
        }

        if (dc.pipelineKey != null) {
            if (materialEntry != null) {
                if (materialEntry.samplerCount < 0) {
                    // 该材质第一次绘制：解析自定义纹理槽位并缓存。
                    // 这里的 Math.min 是防御而非截断：samplerSlots 与 DrawCmd.customImageTextures
                    // 同为 32，customImageCount 不可能超过它（bindMaterialSamplers 到顶即停）。
                    // 若将来把 entry 数组改小，这里会变成真截断——先加宽再改。
                    bindMaterialSamplers(dc, s);
                    int n = Math.min(dc.customImageCount, materialEntry.samplerSlots.length);
                    for (int i = 0; i < n; i++) {
                        materialEntry.samplerSlots[i] = dc.customImageSlots[i];
                        materialEntry.samplerTextures[i] = dc.customImageTextures[i];
                    }
                    materialEntry.samplerCount = n;
                } else {
                    int n = materialEntry.samplerCount;
                    for (int i = 0; i < n; i++) {
                        dc.customImageSlots[i] = materialEntry.samplerSlots[i];
                        dc.customImageTextures[i] = materialEntry.samplerTextures[i];
                    }
                    dc.customImageCount = n;
                }
            } else {
                bindMaterialSamplers(dc, s);
            }
        }

        // 批处理 key / 排序 key：按材质条目复用，避免每 draw 分配 long[] 与查纹理/sampler
        if (dc.pipelineKey != null) {
            if (materialEntry != null && materialEntry.batchKey != null) {
                dc.materialBatchKey = materialEntry.batchKey;
            } else {
                dc.materialBatchKey = buildBatchKey(dc);
                if (materialEntry != null) {
                    materialEntry.batchKey = dc.materialBatchKey;
                }
            }
            long pHash = (long) dc.pipelineKey.hashCode() & 0xFFFFFFFFL;
            long mHash = (long) dc.materialBatchKey.hashCode() & 0xFFFFFFFFL;
            dc.sortKey = (pHash << 32) | mHash;
        }
        return dc;
    }

    // ==================== 静态管线状态（值签名缓存） ====================

    /**
     * mesh 的「管线输入布局签名」。
     *
     * <p>Vulkan 管线只关心 mesh 的图元拓扑 + 顶点属性集合 + 每属性分量数，与
     * {@link Mesh} 对象身份无关。用签名代替身份比较，同材质同布局的 draw
     * （RTS 里绝大多数 HUD / 同型号舰船）才能命中静态缓存。</p>
     *
     * <p>本方法只做基本类型运算，不分配对象；mesh 的 buffer 列表通常只有 3~6 项。</p>
     */
    private static long meshLayoutSignature(Mesh mesh) {
        if (mesh == null) {
            return 0L;
        }
        Mesh.Mode mode = mesh.getMode();
        long sig = (mode != null) ? (mode.ordinal() + 1) : 0L;
        com.jme3.util.SafeArrayList<VertexBuffer> bufs = mesh.getBufferList();
        for (int i = 0; i < bufs.size(); i++) {
            VertexBuffer vb = bufs.get(i);
            if (vb == null) {
                continue;
            }
            VertexBuffer.Type type = vb.getBufferType();
            if (type == null) {
                continue;
            }
            sig = sig * 0x100000001B3L + (type.ordinal() + 1) * 0x9E3779B1L + vb.getNumComponents();
        }
        return sig;
    }

    /**
     * 渲染状态的「管线相关值签名」。
     *
     * <p>jME 里每个 Material 可能持有自己的 {@link RenderState} 实例，按对象身份比较会
     * 让缓存失效；这里把影响管线的字段折叠成 64 位签名。字段集合必须与
     * {@link VkPipelineKey#fromHashes} 读取的字段保持一致。</p>
     */
    private static long renderStateSignature(RenderState rs) {
        if (rs == null) {
            return 0L;
        }
        long sig = 0x9E3779B97F4A7C15L;
        sig ^= rs.getFaceCullMode() != null ? rs.getFaceCullMode().ordinal() : -1;
        sig = sig * 0x100000001B3L + (rs.isDepthTest() ? 1 : 0);
        sig = sig * 0x100000001B3L + (rs.isDepthWrite() ? 1 : 0);
        sig = sig * 0x100000001B3L + (rs.isColorWrite() ? 1 : 0);
        sig = sig * 0x100000001B3L + (rs.getDepthFunc() != null ? rs.getDepthFunc().ordinal() : -1);
        sig = sig * 0x100000001B3L + (rs.getBlendMode() != null ? rs.getBlendMode().ordinal() : -1);
        sig = sig * 0x100000001B3L
                + (rs.getBlendEquation() != null ? rs.getBlendEquation().ordinal() : -1);
        sig = sig * 0x100000001B3L
                + (rs.getBlendEquationAlpha() != null ? rs.getBlendEquationAlpha().ordinal() : -1);
        if (rs.getBlendMode() == RenderState.BlendMode.Custom) {
            sig = sig * 0x100000001B3L
                    + (rs.getCustomSfactorRGB() != null ? rs.getCustomSfactorRGB().ordinal() : -1);
            sig = sig * 0x100000001B3L
                    + (rs.getCustomDfactorRGB() != null ? rs.getCustomDfactorRGB().ordinal() : -1);
            sig = sig * 0x100000001B3L
                    + (rs.getCustomSfactorAlpha() != null ? rs.getCustomSfactorAlpha().ordinal() : -1);
            sig = sig * 0x100000001B3L
                    + (rs.getCustomDfactorAlpha() != null ? rs.getCustomDfactorAlpha().ordinal() : -1);
        }
        sig = sig * 0x100000001B3L + (rs.isPolyOffset() ? 1 : 0);
        sig = sig * 0x100000001B3L + Float.floatToIntBits(rs.getPolyOffsetFactor());
        sig = sig * 0x100000001B3L + Float.floatToIntBits(rs.getPolyOffsetUnits());
        sig = sig * 0x100000001B3L + (rs.isWireframe() ? 1 : 0);
        sig = sig * 0x100000001B3L + Float.floatToIntBits(rs.getLineWidth());
        if (rs.isStencilTest()) {
            sig = sig * 0x100000001B3L + 1;
            sig = sig * 0x100000001B3L + rs.getFrontStencilStencilFailOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getFrontStencilDepthFailOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getFrontStencilDepthPassOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getBackStencilStencilFailOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getBackStencilDepthFailOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getBackStencilDepthPassOperation().ordinal();
            sig = sig * 0x100000001B3L + rs.getFrontStencilFunction().ordinal();
            sig = sig * 0x100000001B3L + rs.getBackStencilFunction().ordinal();
            sig = sig * 0x100000001B3L + rs.getFrontStencilReference();
            sig = sig * 0x100000001B3L + rs.getBackStencilReference();
            sig = sig * 0x100000001B3L + rs.getFrontStencilMask();
            sig = sig * 0x100000001B3L + rs.getBackStencilMask();
        }
        return sig;
    }

    private StaticVariant lookupStaticEntry(MaterialEntry material, long renderStateSig,
            com.jme3.texture.FrameBuffer fb, long meshSig, boolean alphaToCoverage) {
        for (int i = 0; i < material.variantCount; i++) {
            StaticVariant v = material.variants[i];
            if (v.renderStateSig == renderStateSig
                    && v.frameBuffer == fb
                    && v.meshSig == meshSig
                    && v.alphaToCoverage == alphaToCoverage) {
                return v;
            }
        }
        return null;
    }

    private static void storeStaticEntry(MaterialEntry material, long renderStateSig,
            com.jme3.texture.FrameBuffer fb, long meshSig, boolean alphaToCoverage,
            VkPipelineKey key, com.jme3.renderer.vulkan.pipeline.VulkanPipeline pipeline,
            VkUboLayout uboLayout, int pushConstantSize,
            com.jme3.renderer.vulkan.resource.VkPushConstantLayout pushConstantLayout,
            com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan bindingPlan) {
        StaticVariant v;
        if (material.variantCount < material.variants.length) {
            v = new StaticVariant();
            material.variants[material.variantCount++] = v;
        } else {
            v = material.variants[material.variantNext];
            material.variantNext = (material.variantNext + 1) % material.variants.length;
        }

        v.renderStateSig = renderStateSig;
        v.frameBuffer = fb;
        v.meshSig = meshSig;
        v.alphaToCoverage = alphaToCoverage;
        v.key = key;
        v.pipeline = pipeline;
        v.uboLayout = uboLayout;
        v.pushConstantSize = pushConstantSize;
        v.pushConstantLayout = pushConstantLayout;
        v.bindingPlan = bindingPlan;
    }

    /**
     * 解析一个 Shader（≈ 一个 Material）的材质输入，结果常驻。
     *
     * <p>只依赖 shader + 三个纹理单元；纹理变化时由调用方丢弃条目。</p>
     */
    private MaterialEntry createMaterialEntry(RendererStateSnapshot s) {
        MaterialEntry e = new MaterialEntry();
        e.srcTex0 = s.tex0;
        e.srcLight = s.light;
        e.srcExtra = s.extra;
        e.srcFingerprint = s.texFingerprint;
        e.csd = shaderExtractor.getOrBuild(s.shader);

        e.materialKey = new MaterialSnapshotKey(s.tex0, s.light);
        e.resolvePlan = new MaterialResolvePlan(s.tex0, s.light,
                !isUsableTex2D(s.tex0), !isUsableTex2D(s.light));
        e.tex0 = e.resolvePlan.tex0;
        e.light = e.resolvePlan.light;
        e.useWhiteTex0 = e.resolvePlan.fallbackWhiteTex0;
        e.useWhiteLight = e.resolvePlan.fallbackWhiteLight;
        e.tex0Sampler = runtime.chooseSamplerForTex0(e.useWhiteTex0 ? null : e.resolvePlan.tex0);
        e.lightSampler = runtime.chooseSamplerForLight(e.useWhiteLight ? null : e.resolvePlan.light);

        Texture extraTex = resolveTextureByParamName(s.material, "extratex");
        if (!isUsableTex2D(extraTex)) {
            extraTex = s.extra;
        }
        e.extra = extraTex;
        e.useWhiteExtra = !isUsableTex2D(extraTex);
        e.extraSampler = runtime.getOrCreateSampler(e.useWhiteExtra ? null : extraTex);

        e.variant = new VkVariantKey((e.resolvePlan.tex0 != null && !e.useWhiteTex0),
                hasMaterialColor(s.shader, s.material),
                (e.resolvePlan.light != null && !e.useWhiteLight));
        return e;
    }

    private static void applyMaterialEntry(DrawCmd dc, MaterialEntry e) {
        dc.materialKeySnapshot = e.materialKey;
        dc.materialResolvePlan = e.resolvePlan;
        dc.variant = e.variant;
        dc.jmeTex0Snapshot = e.srcTex0;
        dc.jmeLightSnapshot = e.srcLight;
        dc.jmeExtraSnapshot = e.extra;
        dc.useWhiteTex0 = e.useWhiteTex0;
        dc.useWhiteLight = e.useWhiteLight;
        dc.useWhiteExtra = e.useWhiteExtra;
        dc.tex0SamplerSnapshot = e.tex0Sampler;
        dc.lightSamplerSnapshot = e.lightSampler;
        dc.extraSamplerSnapshot = e.extraSampler;
    }

    /** 兜底路径：带颜色快照或没有 shader 的绘制（不进材质缓存）。 */
    private void applyUncachedMaterial(DrawCmd dc, RendererStateSnapshot s) {
        dc.jmeTex0Snapshot = s.tex0;
        dc.jmeLightSnapshot = s.light;
        dc.materialKeySnapshot = new MaterialSnapshotKey(dc.jmeTex0Snapshot, dc.jmeLightSnapshot);
        dc.materialResolvePlan = new MaterialResolvePlan(dc.jmeTex0Snapshot, dc.jmeLightSnapshot,
                !isUsableTex2D(dc.jmeTex0Snapshot), !isUsableTex2D(dc.jmeLightSnapshot));

        dc.useWhiteTex0 = dc.materialResolvePlan.fallbackWhiteTex0;
        dc.useWhiteLight = dc.materialResolvePlan.fallbackWhiteLight;
        dc.tex0SamplerSnapshot = runtime.chooseSamplerForTex0(
                dc.useWhiteTex0 ? null : dc.materialResolvePlan.tex0);
        dc.lightSamplerSnapshot = runtime.chooseSamplerForLight(
                dc.useWhiteLight ? null : dc.materialResolvePlan.light);

        Texture extraTex = resolveTextureByParamName(s.material, "extratex");
        if (!isUsableTex2D(extraTex)) {
            extraTex = s.extra;
        }
        dc.jmeExtraSnapshot = extraTex;
        dc.useWhiteExtra = !isUsableTex2D(extraTex);
        dc.extraSamplerSnapshot = runtime.getOrCreateSampler(dc.useWhiteExtra ? null : extraTex);

        dc.variant = new VkVariantKey((dc.materialResolvePlan.tex0 != null && !dc.useWhiteTex0),
                hasMaterialColor(s.shader, s.material),
                (dc.materialResolvePlan.light != null && !dc.useWhiteLight));
    }

    /**
     * 构建完整的管线 key（慢路径）。
     *
     * <p>使用复用暂存数组，避免每 draw 分配 {@code int[16]×2}；{@link VkPipelineKey}
     * 构造器内部会 clone，因此暂存数组可以安全复用。</p>
     */
    private VkPipelineKey buildPipelineKey(DrawCmd dc, Mesh mesh, VertexBuffer[] instanceData,
            RendererStateSnapshot s) {
        if (runtime == null || dc == null || dc.shaderStages == null) {
            return null;
        }
        com.jme3.renderer.vulkan.pipeline.VkVertexInputInfo layoutInfo =
                runtime.getVertexLayoutInfo(dc.vertHash, dc.fragHash, dc.finalVertSrc, dc.finalFragSrc);

        long vertexMask = 0;
        long boundMask = 0;
        int[] componentCounts = scratchComponentCounts;
        int[] locations = scratchLocations;
        java.util.Arrays.fill(componentCounts, 0);
        java.util.Arrays.fill(locations, -1);

        if (layoutInfo != null && layoutInfo.hasInputs) {
            for (com.jme3.renderer.vulkan.pipeline.VkVertexInputInfo.Attribute attr
                    : layoutInfo.attributes) {
                if (attr.jmeType == null || attr.location < 0) {
                    continue;
                }
                int ordinal = attr.jmeType.ordinal();
                vertexMask |= (1L << ordinal);
                locations[ordinal] = attr.location;
                componentCounts[ordinal] = attr.components;
            }

            if (mesh != null) {
                com.jme3.util.SafeArrayList<VertexBuffer> bufs = mesh.getBufferList();
                for (int bi = 0; bi < bufs.size(); bi++) {
                    VertexBuffer vb = bufs.get(bi);
                    VertexBuffer.Type type = vb.getBufferType();
                    if (type == null) {
                        continue;
                    }
                    int ordinal = type.ordinal();
                    if ((vertexMask & (1L << ordinal)) != 0) {
                        boundMask |= (1L << ordinal);
                        componentCounts[ordinal] = vb.getNumComponents();
                    }
                }
            }

            // 实例化：实例数据缓冲不在 mesh 上，由 renderMesh 的 instanceData 传入。
            if (instanceData != null) {
                for (VertexBuffer vb : instanceData) {
                    if (vb == null || vb.getBufferType() == null) {
                        continue;
                    }
                    int ordinal = vb.getBufferType().ordinal();
                    if ((vertexMask & (1L << ordinal)) != 0) {
                        boundMask |= (1L << ordinal);
                        componentCounts[ordinal] = vb.getNumComponents();
                    }
                }
            }
        }

        int patchControlPoints = 0;
        if (mesh != null && mesh.getMode() == com.jme3.scene.Mesh.Mode.Patch) {
            patchControlPoints = mesh.getPatchVertexCount();
        }

        return VkPipelineKey.fromHashes(
                dc.vertHash, dc.shaderStages.tescHash, dc.shaderStages.teseHash,
                dc.shaderStages.geomHash, dc.fragHash,
                dc.renderState, dc.variant,
                runtime.getPassKey(s.frameBuffer, s.shader),
                mesh != null ? mesh.getMode() : com.jme3.scene.Mesh.Mode.Triangles,
                vertexMask, boundMask, componentCounts, locations, s.alphaToCoverage,
                patchControlPoints);
    }

    // ==================== UBO 打包（每 draw 热路径） ====================

    /** UBO 成员写入策略：由值的实际类型决定，绘制期只做 switch，不再走 instanceof 链。 */
    private static final byte PK_GENERIC = 0;
    private static final byte PK_MAT4 = 1;
    private static final byte PK_MAT3 = 2;
    private static final byte PK_VEC4 = 3;
    private static final byte PK_COLOR = 4;
    private static final byte PK_VEC3 = 5;
    private static final byte PK_VEC2 = 6;
    private static final byte PK_FLOAT = 7;
    private static final byte PK_INT = 8;
    private static final byte PK_BOOL = 9;
    private static final byte PK_FBUFFER = 10;
    private static final byte PK_IBUFFER = 11;

    private static final String WVP_UNIFORM = "g_WorldViewProjectionMatrix";
    /** {@code Time} 世界参数在 jME 默认命名下的 uniform 名。 */
    private static final String TIME_UNIFORM = "g_Time";

    /**
     * 是否启用预编译的 UBO 写入策略。
     *
     * <p>关掉（{@code -Djme3.vulkan.disableFastUboPack=true}）会退回
     * {@link UboDataPacker#writeUboField} 的 instanceof 链，用于 A/B 对比。</p>
     */
    private static final boolean FAST_UBO_PACK =
            !Boolean.getBoolean("jme3.vulkan.disableFastUboPack");

    /**
     * 单个 layout（+ shader）的 UBO 打包计划。
     *
     * <p>把「字段 → Uniform 引用」「字段 → 写入策略」「字段在 float[] 里的偏移」
     * 一次性算好，绘制期只做取值 + switch 展开写 float。</p>
     */
    private static final class UboPackPlan {
        final VkUboLayout layout;
        final Shader shader;
        final com.jme3.shader.Uniform[] uniforms;
        final byte[] kinds;
        final Class<?>[] classes;
        /** 字段在 {@link DrawCmd#uboData} 中的起始 float 下标。 */
        final int[] offsets;
        /** 该字段是否由 {@link DrawCmd#wvpSnapshot} 直接提供。 */
        final boolean[] wvp;
        /** {@code g_Time} 是否由 jME 的 {@code UniformBinding.Time} 绑定提供。 */
        final boolean timeBound;

        UboPackPlan(VkUboLayout layout, Shader shader) {
            this.layout = layout;
            this.shader = shader;
            VkUboLayout.UboField[] fields = layout.fields;
            int n = fields.length;
            uniforms = new com.jme3.shader.Uniform[n];
            kinds = new byte[n];
            classes = new Class<?>[n];
            offsets = new int[n];
            wvp = new boolean[n];
            boolean boundTime = false;

            for (int i = 0; i < n; i++) {
                VkUboLayout.UboField f = fields[i];
                offsets[i] = f.offset / 4;
                boolean isWvp = WVP_UNIFORM.equals(f.name);
                wvp[i] = isWvp;
                if (isWvp) {
                    kinds[i] = PK_MAT4;
                    classes[i] = Matrix4f.class;
                    continue;
                }
                if (shader != null) {
                    uniforms[i] = shader.getUniform(f.name);
                }
                if (TIME_UNIFORM.equals(f.name) && uniforms[i] != null
                        && uniforms[i].getBinding() == com.jme3.shader.UniformBinding.Time) {
                    boundTime = true;
                }
                Object value = (uniforms[i] != null) ? uniforms[i].getValue() : null;
                if (value != null) {
                    kinds[i] = kindOf(value);
                    classes[i] = value.getClass();
                } else {
                    kinds[i] = PK_GENERIC;
                    classes[i] = null;
                }
            }
            this.timeBound = boundTime;
        }
    }

    private UboPackPlan uboPackPlan;

    private UboPackPlan resolveUboPackPlan(Shader shader, VkUboLayout layout) {
        UboPackPlan plan = uboPackPlan;
        if (plan != null && plan.layout == layout && plan.shader == shader) {
            return plan;
        }
        plan = new UboPackPlan(layout, shader);
        uboPackPlan = plan;
        if (DEBUG_DUMP_UBO_LAYOUT) {
            StringBuilder sb = new StringBuilder(128);
            for (int i = 0; i < layout.fields.length; i++) {
                sb.append(i == 0 ? "" : ", ").append(layout.fields[i].name);
            }
            System.out.println("[ubo-layout] members=" + layout.fields.length
                    + " sliceBytes=" + layout.sliceSize + " bytes: " + sb);
        }
        return plan;
    }

    /** 诊断用：打印每个 pipeline 的 union UBO 成员（{@code -Djme3.vulkan.dumpUboLayout=true}）。 */
    private static final boolean DEBUG_DUMP_UBO_LAYOUT = Boolean.getBoolean("jme3.vulkan.dumpUboLayout");

    /**
     * 把本 draw 的 uniform 值打包进 {@link DrawCmd#uboData}。
     *
     * <p>字段 → Uniform 引用、字段 → 写入策略在 {@link UboPackPlan} 里预计算好，
     * 这里只做「取值 + switch 展开写 float」，不再每字段走
     * {@code UboDataPacker.writeUboField} 的 instanceof 链（那个方法 725 字节，
     * 不会被内联）。</p>
     */
    private void packUboForDraw(DrawCmd dc, VkUboLayout layout, RendererStateSnapshot s) {
        UboPackPlan plan = resolveUboPackPlan(s.shader, layout);
        int floats = dc.uboUsedFloats;
        if (floats <= 0 || floats > dc.uboData.length) {
            return;
        }
        dc.timeFromJme = plan.timeBound;
        float[] dst = dc.uboData;
        com.jme3.shader.Uniform[] uniforms = plan.uniforms;
        byte[] kinds = plan.kinds;
        int[] offsets = plan.offsets;
        boolean useFast = FAST_UBO_PACK;

        for (int fi = 0, fn = uniforms.length; fi < fn; fi++) {
            com.jme3.shader.Uniform u = uniforms[fi];
            int idx = offsets[fi];
            if (plan.wvp[fi]) {
                writeMat4(dst, idx, dc.wvpSnapshot);
                if (VkDebugFlags.UBO_DEBUG_LOG) {
                    logUboWrite(layout.fields[fi], idx, dc.wvpSnapshot);
                }
                continue;
            }
            if (u == null) {
                continue;
            }
            Object value = u.getValue();
            java.nio.FloatBuffer multiData = u.getMultiData();
            if (value == null) {
                if (multiData == null) {
                    if (isDebugEnabled()) {
                        logMissingUboUniform(layout.fields[fi], idx);
                    }
                    continue;
                }
                UboDataPacker.writeUboField(layout.fields[fi], null, multiData, dst, idx);
                continue;
            }
            if (VkDebugFlags.UBO_DEBUG_LOG) {
                logUboWrite(layout.fields[fi], idx, value);
            }
            if (!useFast) {
                UboDataPacker.writeUboField(layout.fields[fi], value, multiData, dst, idx);
                continue;
            }
            // 值类型变化时刷新策略（例如材质参数从 null 换成实际对象）
            Class<?> cls = value.getClass();
            byte kind = kinds[fi];
            if (cls != plan.classes[fi]) {
                plan.classes[fi] = cls;
                kind = kindOf(value);
                kinds[fi] = kind;
            }
            switch (kind) {
                case PK_MAT4:
                    writeMat4(dst, idx, (Matrix4f) value);
                    break;
                case PK_MAT3:
                    writeMat3(dst, idx, (com.jme3.math.Matrix3f) value);
                    break;
                case PK_VEC4:
                    writeVec4(dst, idx, (com.jme3.math.Vector4f) value);
                    break;
                case PK_COLOR:
                    writeColor(dst, idx, (ColorRGBA) value);
                    break;
                case PK_VEC3:
                    writeVec3(dst, idx, (com.jme3.math.Vector3f) value);
                    break;
                case PK_VEC2:
                    writeVec2(dst, idx, (com.jme3.math.Vector2f) value);
                    break;
                case PK_FLOAT:
                    if (idx < dst.length) {
                        dst[idx] = (Float) value;
                    }
                    break;
                case PK_INT:
                    if (idx < dst.length) {
                        dst[idx] = Float.intBitsToFloat((Integer) value);
                    }
                    break;
                case PK_BOOL:
                    if (idx < dst.length) {
                        dst[idx] = Float.intBitsToFloat(((Boolean) value) ? 1 : 0);
                    }
                    break;
                default:
                    UboDataPacker.writeUboField(layout.fields[fi], value, multiData, dst, idx);
                    break;
            }
        }
    }

    private void logMissingUboUniform(VkUboLayout.UboField f, int idx) {
        logger.fine(() -> String.format("[UBO] 缺失Uniform: %s set=%d binding=%d offset=%d idx=%d",
                f.name, f.set, f.binding, f.offset, idx));
    }



    /** 按预计算的策略写入单个 UBO 成员。 */
    /** 由值的实际类型推导写入策略；只在类型首次出现时调用。 */
    private static byte kindOf(Object value) {
        if (value instanceof Matrix4f) {
            return PK_MAT4;
        }
        if (value instanceof ColorRGBA) {
            return PK_COLOR;
        }
        if (value instanceof com.jme3.math.Vector4f) {
            return PK_VEC4;
        }
        if (value instanceof com.jme3.math.Vector3f) {
            return PK_VEC3;
        }
        if (value instanceof com.jme3.math.Vector2f) {
            return PK_VEC2;
        }
        if (value instanceof com.jme3.math.Matrix3f) {
            return PK_MAT3;
        }
        if (value instanceof Float) {
            return PK_FLOAT;
        }
        if (value instanceof Integer) {
            return PK_INT;
        }
        if (value instanceof Boolean) {
            return PK_BOOL;
        }
        if (value instanceof java.nio.FloatBuffer) {
            return PK_FBUFFER;
        }
        if (value instanceof java.nio.IntBuffer) {
            return PK_IBUFFER;
        }
        return PK_GENERIC;
    }

    private static void writeMat4(float[] dst, int idx, Matrix4f m) {
        if (idx + 15 >= dst.length) {
            return;
        }
        dst[idx] = m.m00;
        dst[idx + 1] = m.m10;
        dst[idx + 2] = m.m20;
        dst[idx + 3] = m.m30;
        dst[idx + 4] = m.m01;
        dst[idx + 5] = m.m11;
        dst[idx + 6] = m.m21;
        dst[idx + 7] = m.m31;
        dst[idx + 8] = m.m02;
        dst[idx + 9] = m.m12;
        dst[idx + 10] = m.m22;
        dst[idx + 11] = m.m32;
        dst[idx + 12] = m.m03;
        dst[idx + 13] = m.m13;
        dst[idx + 14] = m.m23;
        dst[idx + 15] = m.m33;
    }

    private static void writeMat3(float[] dst, int idx, com.jme3.math.Matrix3f m) {
        if (idx + 10 >= dst.length) {
            return;
        }
        dst[idx] = m.get(0, 0);
        dst[idx + 1] = m.get(1, 0);
        dst[idx + 2] = m.get(2, 0);
        dst[idx + 4] = m.get(0, 1);
        dst[idx + 5] = m.get(1, 1);
        dst[idx + 6] = m.get(2, 1);
        dst[idx + 8] = m.get(0, 2);
        dst[idx + 9] = m.get(1, 2);
        dst[idx + 10] = m.get(2, 2);
    }

    private static void writeVec4(float[] dst, int idx, com.jme3.math.Vector4f v) {
        if (idx + 3 >= dst.length) {
            return;
        }
        dst[idx] = v.x;
        dst[idx + 1] = v.y;
        dst[idx + 2] = v.z;
        dst[idx + 3] = v.w;
    }

    private static void writeColor(float[] dst, int idx, ColorRGBA c) {
        if (idx + 3 >= dst.length) {
            return;
        }
        dst[idx] = c.r;
        dst[idx + 1] = c.g;
        dst[idx + 2] = c.b;
        dst[idx + 3] = c.a;
    }

    private static void writeVec3(float[] dst, int idx, com.jme3.math.Vector3f v) {
        if (idx + 2 >= dst.length) {
            return;
        }
        dst[idx] = v.x;
        dst[idx + 1] = v.y;
        dst[idx + 2] = v.z;
    }

    private static void writeVec2(float[] dst, int idx, com.jme3.math.Vector2f v) {
        if (idx + 1 >= dst.length) {
            return;
        }
        dst[idx] = v.x;
        dst[idx + 1] = v.y;
    }

    /** 计算材质批处理 key（视图/sampler 句柄），与 DrawQueue 的旧逻辑一致。 */
    private MaterialBatchKey buildBatchKey(DrawCmd dc) {
        int n = dc.customImageCount;
        long[] views = new long[n];
        long[] samplers = new long[n];
        for (int j = 0; j < n; j++) {
            Texture jmeTex = dc.customImageTextures[j];
            com.jme3.renderer.vulkan.resource.VkTexture vkTex = runtime.getOrCreateVkTexture(jmeTex);
            long sampler = samplerForJmeTex(dc, jmeTex, vkTex);
            if (vkTex == null) {
                vkTex = runtime.getOrCreateVkTexture(null);
                if (vkTex != null) {
                    sampler = vkTex.sampler;
                }
            }
            views[j] = (vkTex != null) ? vkTex.view : 0L;
            samplers[j] = sampler;
        }
        return new MaterialBatchKey(views, samplers, dc.variant);
    }

    private long samplerForJmeTex(DrawCmd dc, Texture t, com.jme3.renderer.vulkan.resource.VkTexture vkTex) {
        if (t == null) {
            return runtime.getOrCreateSampler(runtime.getOffscreenJmeTex());
        }
        if (t == dc.jmeTex0Snapshot && dc.tex0SamplerSnapshot != 0L) {
            return dc.tex0SamplerSnapshot;
        }
        if (t == dc.jmeLightSnapshot && dc.lightSamplerSnapshot != 0L) {
            return dc.lightSamplerSnapshot;
        }
        if (t == dc.jmeExtraSnapshot && dc.extraSamplerSnapshot != 0L) {
            return dc.extraSamplerSnapshot;
        }
        return runtime.getOrCreateSampler(t);
    }

    /**
     * 把 per-object uniform 写进 {@link DrawCmd#pcBuffer}。
     *
     * @return {@code true} 表示该管线的所有 per-object 数据都已放进 push constant，
     *         UBO 只剩每帧/每材质常量（可跨 draw 复用）
     */
    private boolean packPushConstants(DrawCmd dc, Shader shader) {
        com.jme3.renderer.vulkan.resource.VkPushConstantLayout layout = dc.pcLayout;
        if (layout == null || layout.isEmpty()) {
            dc.pcFloats = 0;
            return false;
        }
        int floats = (layout.size + 3) / 4;
        if (dc.pcData.length < floats) {
            dc.pcData = new float[floats];
        }
        java.util.Arrays.fill(dc.pcData, 0, floats, 0f);

        com.jme3.shader.Uniform[] uniforms = resolvePushConstantUniforms(shader, layout);
        for (int i = 0; i < layout.fields.length; i++) {
            VkUboLayout.UboField f = layout.fields[i];
            int idx = f.offset / 4;
            if (idx < 0 || idx >= floats) {
                continue;
            }
            if ("g_WorldViewProjectionMatrix".equals(f.name)) {
                UboDataPacker.writeValToFloatArray(dc.wvpSnapshot, dc.pcData, idx);
                continue;
            }
            com.jme3.shader.Uniform u = uniforms[i];
            if (u == null) {
                continue;
            }
            Object value = u.getValue();
            java.nio.FloatBuffer multiData = u.getMultiData();
            if (value != null || multiData != null) {
                UboDataPacker.writeUboField(f, value, multiData, dc.pcData, idx);
            }
        }

        if (dc.pcBuffer == null) {
            dc.pcBuffer = org.lwjgl.system.MemoryUtil.memAlloc(256);
            dc.pcView = dc.pcBuffer.duplicate();
        }
        if (dc.pcBuffer.capacity() < layout.size) {
            org.lwjgl.system.MemoryUtil.memFree(dc.pcBuffer);
            dc.pcBuffer = org.lwjgl.system.MemoryUtil.memAlloc(layout.size);
            dc.pcView = dc.pcBuffer.duplicate();
        }
        java.nio.FloatBuffer dst = org.lwjgl.system.MemoryUtil.memFloatBuffer(
                org.lwjgl.system.MemoryUtil.memAddress(dc.pcBuffer), floats);
        dst.put(dc.pcData, 0, floats);
        dc.pcFloats = floats;
        return true;
    }

    /** 按 shader + 布局缓存 push constant 字段对应的 Uniform 引用。 */
    private com.jme3.shader.Uniform[] resolvePushConstantUniforms(Shader shader,
            com.jme3.renderer.vulkan.resource.VkPushConstantLayout layout) {
        if (layout == cachedPcLayout && shader == cachedPcShader && cachedPcUniforms != null) {
            return cachedPcUniforms;
        }
        VkUboLayout.UboField[] fields = layout.fields;
        com.jme3.shader.Uniform[] uniforms = new com.jme3.shader.Uniform[fields.length];
        if (shader != null) {
            for (int i = 0; i < fields.length; i++) {
                if (!"g_WorldViewProjectionMatrix".equals(fields[i].name)) {
                    uniforms[i] = shader.getUniform(fields[i].name);
                }
            }
        }
        cachedPcShader = shader;
        cachedPcLayout = layout;
        cachedPcUniforms = uniforms;
        return uniforms;
    }

    /**
     * 根据反射出的 sampler 绑定，把 {@link RendererStateSnapshot#textures} 中的对应单元
     * 映射到 {@link DrawCmd#customImageSlots}。
     *
     * <p>jME3 的 {@code Material} 在绑定纹理时会执行
     * {@code renderer.setTexture(unit, tex)} 并把 sampler uniform 的值设为该单元号，
     * 因此这里以 uniform 的值为准，而不是猜名字。</p>
     */
    private void bindMaterialSamplers(DrawCmd dc, RendererStateSnapshot s) {
        if (s.shader == null) {
            return;
        }
        com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan plan = dc.bindingPlan;
        if (plan == null) {
            plan = runtime.getPipelineBindingPlan(dc.pipelineKey);
        }
        if (plan == null || plan.sets == null) {
            return;
        }
        for (int si = 0; si < plan.sets.size(); si++) {
            com.jme3.renderer.vulkan.reflection.SetBindingPlan setPlan = plan.sets.get(si);
            if (setPlan == null || setPlan.bindings == null) {
                continue;
            }
            java.util.List<com.jme3.renderer.vulkan.reflection.BindingPlanEntry> entries = setPlan.bindings;
            for (int ei = 0; ei < entries.size(); ei++) {
                com.jme3.renderer.vulkan.reflection.BindingPlanEntry entry = entries.get(ei);
                if (entry == null || entry.descriptorType == null || entry.name == null) {
                    continue;
                }
                if (!entry.isSampler()) {
                    continue;
                }
                Texture texture = resolveSamplerTexture(s, entry.name);
                if (dc.customImageCount >= dc.customImageSlots.length) {
                    // 32 与 MaterialEntry.samplerSlots / DrawCmd.customImageTextures 同宽：声明了更多
                    // sampler 的着色器无法完整绑定。旧实现裸 return，静默丢掉后续所有 set 的绑定；
                    // 现在可见（一次性 WARNING + cachePressure 计数）。容量已满时 continue 到下一个
                    // set 也只会逐条再撞同一上限，故仍直接返回。
                    if (stats != null) {
                        stats.samplerBindingOverflow++;
                    }
                    if (SAMPLER_OVERFLOW_WARNED.compareAndSet(false, true)) {
                        logger.warning("[DrawCmdBuilder] a shader declares more than "
                                + dc.customImageSlots.length
                                + " sampler bindings; the excess is dropped from customImageSlots"
                                + " (those samplers will bind nothing). shader=" + s.shader);
                    }
                    return;
                }
                dc.customImageSlots[dc.customImageCount] =
                        new ParamBindingPlan.BindingSlot(setPlan.setIndex, entry.binding, entry.descriptorType);
                dc.customImageTextures[dc.customImageCount] = texture;
                dc.customImageCount++;
            }
        }
    }

    private static Texture resolveSamplerTexture(RendererStateSnapshot s, String samplerName) {
        com.jme3.shader.Uniform uniform = s.shader.getUniform(samplerName);
        if (uniform == null || uniform.getValue() == null) {
            return null;
        }
        Object value = uniform.getValue();
        int unit = -1;
        if (value instanceof Integer) {
            unit = (Integer) value;
        } else if (value instanceof Float) {
            unit = ((Float) value).intValue();
        }
        if (unit < 0 || unit >= s.textures.length) {
            return null;
        }
        return s.textures[unit];
    }

    private static boolean isUsableTex2D(Texture t) {
        if (t == null) {
            return false;
        }
        com.jme3.texture.Image img = t.getImage();
        return img != null && img.getWidth() > 0 && img.getHeight() > 0;
    }

    /** 取 WVP uniform 的值（按 shader 对象缓存 Uniform 引用，避免每 draw 的 String 查找）。 */
    private Matrix4f wvpUniformValue(Shader shader) {
        if (shader == null) {
            return null;
        }
        if (shader != cachedWvpShader) {
            cachedWvpShader = shader;
            cachedWvpUniform = shader.getUniform("g_WorldViewProjectionMatrix");
        }
        if (cachedWvpUniform != null && cachedWvpUniform.getValue() instanceof Matrix4f) {
            return (Matrix4f) cachedWvpUniform.getValue();
        }
        return null;
    }

    private static boolean hasMaterialColor(Shader shader, Material mat) {
        if (mat != null) {
            MatParam mp = mat.getParam("Color");
            if (mp != null && mp.getValue() != null) {
                return true;
            }
        }
        if (shader == null) {
            return false;
        }
        com.jme3.shader.Uniform uColor = shader.getUniform("m_Color");
        return uColor != null && uColor.getValue() != null;
    }

    private static Matrix4f getMat4Uniform(Shader shader, String name) {
        if (shader == null) {
            return null;
        }
        com.jme3.shader.Uniform u = shader.getUniform(name);
        if (u != null && u.getValue() instanceof Matrix4f) {
            return (Matrix4f) u.getValue();
        }
        return null;
    }

    private static Texture resolveTextureByParamName(Material mat, String normWanted) {
        if (mat == null || normWanted == null) {
            return null;
        }
        String cachedJmeName = PARAM_NAME_CACHE.get(normWanted);
        if (cachedJmeName != null) {
            MatParam p = mat.getParam(cachedJmeName);
            if (p != null) {
                Texture t = textureFromMatParam(p);
                if (isUsableTex2D(t)) {
                    return t;
                }
            }
        }
        ListMap<String, MatParam> paramsMap = mat.getParamsMap();
        for (int i = 0; i < paramsMap.size(); i++) {
            MatParam mp = paramsMap.getValue(i);
            if (mp == null || (mp.getVarType() != null && !mp.getVarType().isTextureType())) {
                continue;
            }
            String n = ParamBindingPlan.normalizeParamName(mp.getName());
            if (normWanted.equals(n)) {
                PARAM_NAME_CACHE.put(normWanted, mp.getName());
                Texture t = textureFromMatParam(mp);
                if (isUsableTex2D(t)) {
                    return t;
                }
            }
        }
        return null;
    }

    private static Texture textureFromMatParam(MatParam p) {
        if (p == null || p.getValue() == null) {
            return null;
        }
        if (p instanceof MatParamTexture) {
            return ((MatParamTexture) p).getTextureValue();
        }
        if (p.getValue() instanceof Texture) {
            return (Texture) p.getValue();
        }
        return null;
    }

    // ======================== Debug Logging ========================

    private static boolean isDebugEnabled() {
        if (!VkDebugFlags.UBO_DEBUG_LOG || debugFrameCount >= VkDebugFlags.UBO_DEBUG_MAX_FRAMES) {
            return false;
        }
        if (debugDrawCountInFrame >= 20) {
            return false;
        }
        debugDrawCountInFrame++;
        return true;
    }

    private static void logShaderSummary(RendererStateSnapshot s) {
        if (!logger.isLoggable(Level.FINE)) {
            return;
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append(String.format("%n========== [DrawCmd #%d 帧 #%d] ==========%n", debugDrawCountInFrame, debugFrameCount));
        sb.append(String.format("  着色器: %s%n", s.shader != null ? s.shader.getId() : "null"));
        sb.append(String.format("  材质:   objectId=0x%08X%n", System.identityHashCode(s.material)));
        logger.fine(sb.toString());
    }

    private static void logShaderUniforms(Shader shader) {
        if (!logger.isLoggable(Level.FINE) || shader == null) {
            return;
        }
        StringBuilder sb = new StringBuilder(256);
        sb.append("  着色器 Uniforms:\n");
        shader.getUniformMap().forEach((k, u) -> {
            Object v = u.getValue();
            String valStr = formatValue(v);
            sb.append(String.format("    %-40s = %s%n", k, valStr));
        });
        logger.fine(sb.toString());
    }

    private static void logUboLayout(VkUboLayout layout, String stage) {
        if (!logger.isLoggable(Level.FINE) || layout == null || layout.fields == null) {
            return;
        }
        StringBuilder sb = new StringBuilder(1024);
        sb.append(String.format("%n  == UBO 布局 [%s] sliceSize=%d 字段数=%d ==%n",
                stage, layout.sliceSize, layout.fields.length));

        sb.append("  Binding分配:\n");
        for (Map.Entry<Long, Integer> e : layout.bindingBaseOffsets.entrySet()) {
            long key = e.getKey();
            int set = (int) (key >> 32);
            int b = (int) (key & 0xFFFFFFFFL);
            int base = e.getValue();
            int size = layout.bindingAlignedSizes.getOrDefault(key, 256);
            sb.append(String.format("    set=%d  binding=%d  基地址=%-6d  大小=%d%n", set, b, base, size));
        }

        sb.append("  字段列表:\n");
        for (VkUboLayout.UboField f : layout.fields) {
            sb.append(String.format("    %-40s set=%-2d bind=%-2d 偏移=%-6d 大小=%-3d%n",
                    f.name, f.set, f.binding, f.offset, f.size));
        }

        if (layout.offResolution >= 0) {
            sb.append(String.format("  快速路径: offResolution=%d  offTime=%d%n",
                    layout.offResolution, layout.offTime));
        }
        logger.fine(sb.toString());
    }

    private static void logUboWrite(VkUboLayout.UboField f, int floatIdx, Object val) {
        if (!logger.isLoggable(Level.FINER)) {
            return;
        }
        String valStr = formatValue(val);
        logger.finer(String.format("[UBO 写] %-40s set=%-2d bind=%-2d 偏移=%-6d floatIdx=%-4d => %s",
                f.name, f.set, f.binding, f.offset, floatIdx, valStr));
    }

    private static void logUboHexDump(float[] data, int floatCount) {
        if (!VkDebugFlags.UBO_DEBUG_HEXDUMP || !logger.isLoggable(Level.FINE)) {
            return;
        }
        int count = Math.min(floatCount, data.length);
        StringBuilder sb = new StringBuilder(count * 10 + 64);
        sb.append(String.format("%n  --- UBO 十六进制转储 (%d floats) ---%n", count));
        for (int i = 0; i < count; i++) {
            if (i % 8 == 0) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(String.format("    [%04d]: ", i));
            }
            float v = data[i];
            int bits = Float.floatToRawIntBits(v);
            sb.append(String.format("%08X ", bits));
        }
        sb.append('\n');
        logger.fine(sb.toString());
    }

    private static String formatValue(Object val) {
        if (val == null) {
            return "null";
        }
        if (val instanceof Float || val instanceof Integer || val instanceof Boolean) {
            return val.toString();
        }
        if (val instanceof com.jme3.math.Vector2f) {
            com.jme3.math.Vector2f v = (com.jme3.math.Vector2f) val;
            return String.format("vec2(%.4f, %.4f)", v.x, v.y);
        }
        if (val instanceof com.jme3.math.Vector3f) {
            com.jme3.math.Vector3f v = (com.jme3.math.Vector3f) val;
            return String.format("vec3(%.4f, %.4f, %.4f)", v.x, v.y, v.z);
        }
        if (val instanceof com.jme3.math.Vector4f) {
            com.jme3.math.Vector4f v = (com.jme3.math.Vector4f) val;
            return String.format("vec4(%.4f, %.4f, %.4f, %.4f)", v.x, v.y, v.z, v.w);
        }
        if (val instanceof com.jme3.math.ColorRGBA) {
            com.jme3.math.ColorRGBA c = (com.jme3.math.ColorRGBA) val;
            return String.format("color(%.3f, %.3f, %.3f, %.3f)", c.r, c.g, c.b, c.a);
        }
        if (val instanceof com.jme3.math.Matrix4f) {
            com.jme3.math.Matrix4f m = (com.jme3.math.Matrix4f) val;
            return String.format("mat4[%.4f %.4f %.4f %.4f | %.4f %.4f %.4f %.4f | ...]",
                    m.m00, m.m10, m.m20, m.m30, m.m01, m.m11, m.m21, m.m31);
        }
        if (val instanceof com.jme3.math.Matrix3f) {
            com.jme3.math.Matrix3f m = (com.jme3.math.Matrix3f) val;
            return String.format("mat3[%.4f %.4f %.4f | ...]", m.get(0, 0), m.get(1, 0), m.get(2, 0));
        }
        if (val instanceof java.nio.FloatBuffer) {
            java.nio.FloatBuffer fb = (java.nio.FloatBuffer) val;
            return String.format("FloatBuffer[pos=%d rem=%d]", fb.position(), fb.remaining());
        }
        if (val instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer ib = (java.nio.IntBuffer) val;
            return String.format("IntBuffer[pos=%d rem=%d]", ib.position(), ib.remaining());
        }
        return val.getClass().getSimpleName() + "@" + Integer.toHexString(val.hashCode());
    }
}
