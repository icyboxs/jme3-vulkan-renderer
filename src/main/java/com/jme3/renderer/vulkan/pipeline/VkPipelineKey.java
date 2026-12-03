package com.jme3.renderer.vulkan.pipeline;

import com.jme3.material.RenderState;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;

import java.util.Objects;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Vulkan 渲染管线（VkPipeline）的唯一键（Cache Key）。
 *
 * <p>
 * 在 Vulkan 中，<strong>管线对象是不可变且创建代价极高的</strong>。
 * 因此 JME3 的 Vulkan 后端采用“管线缓存 + 哈希键”的方式：
 * 相同状态的绘制调用会复用同一个 {@link VkPipeline}。
 * </p>
 *
 * <p>本类的每一个字段都对应 Vulkan 管线状态中一个不可变的维度，
 * 包括 jME3 {@link RenderState} 的 cull/depth/blend/polygon-offset/color-write，
 * 以及 mesh 的图元拓扑。</p>
 */
public final class VkPipelineKey {

    /** Shader 的哈希键（vert/frag hash + variant） */
    public final VkShaderKey shaderKey;

    /** 渲染 Pass 标识（如 G-Buffer / Shadow / Forward） */
    public final PassKey passKey;

    // ----------------------------------------------------------
    // Rasterization & Depth 状态
    // ----------------------------------------------------------

    /** Vulkan 剔除模式（VK_CULL_MODE_*） */
    public final int cullMode;

    /** 是否开启深度测试 */
    public final boolean depthTest;

    /** 是否写入深度缓冲 */
    public final boolean depthWrite;

    /** 深度比较算子（VK_COMPARE_OP_*） */
    public final int depthCompareOp;

    /** 是否写入颜色（RenderState.isColorWrite） */
    public final boolean colorWrite;

    /** 多边形偏移是否启用（PreShadow 必需） */
    public final boolean polyOffsetEnabled;

    /** GL 语义的 factor，映射到 VK depthBiasSlopeFactor */
    public final float polyOffsetFactor;

    /** GL 语义的 units，映射到 VK depthBiasConstantFactor */
    public final float polyOffsetUnits;

    /** 图元拓扑（{@link Mesh.Mode}） */
    public final Mesh.Mode topology;

    /** TCS/TESE 使用的 patch 控制点数；非 patch 拓扑为 0。 */
    public final int patchControlPoints;

    /** 混合模式（null 视为 Off） */
    public final RenderState.BlendMode blendMode;

    public final RenderState.BlendFunc blendSrcRgb;
    public final RenderState.BlendFunc blendDstRgb;
    public final RenderState.BlendFunc blendSrcAlpha;
    public final RenderState.BlendFunc blendDstAlpha;
    public final RenderState.BlendEquation blendEquation;
    public final RenderState.BlendEquationAlpha blendEquationAlpha;

    /**
     * 顶点布局掩码（bitmask）。
     *
     * <p>每个 bit 对应一个 VertexBuffer.Type 的 ordinal()。
     * 这里记录的是<b>着色器声明</b>的全部顶点输入（管线必须为每个 location 提供描述），
     * 而不只是 mesh 实际提供的缓冲。</p>
     */
    public final long vertexLayoutMask;

    /**
     * mesh 实际提供的顶点属性掩码。
     *
     * <p>未提供的属性（如没有切线数据的 mesh 却有 {@code inTangent}）会使用
     * {@code stride = 0} 的默认绑定（常量 (0,0,0,1)），以满足 Vulkan
     * “每个 shader input location 都必须有 attribute description”的校验规则。</p>
     */
    public final long vertexBoundMask;

    /** 每个 VertexBuffer.Type 的分量数（索引为 ordinal）。 */
    public final int[] vertexComponentCounts;

    /** 每个 VertexBuffer.Type 对应的 shader location（索引为 ordinal）。 */
    public final int[] vertexLocations;

    /**
     * 模板测试状态（front/back 独立，映射 jME3 {@link RenderState}）。
     */
    public static final class StencilState {

        public static final StencilState OFF = new StencilState(false,
                RenderState.StencilOperation.Keep, RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep, RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep, RenderState.StencilOperation.Keep,
                RenderState.TestFunction.Always, RenderState.TestFunction.Always,
                0, 0, 0xFF, 0xFF);

        public final boolean enabled;
        public final RenderState.StencilOperation frontFail;
        public final RenderState.StencilOperation frontDepthFail;
        public final RenderState.StencilOperation frontPass;
        public final RenderState.StencilOperation backFail;
        public final RenderState.StencilOperation backDepthFail;
        public final RenderState.StencilOperation backPass;
        public final RenderState.TestFunction frontFunc;
        public final RenderState.TestFunction backFunc;
        public final int frontRef;
        public final int backRef;
        public final int frontMask;
        public final int backMask;

        /** 不可变对象的哈希缓存（每 draw 的 pipeline key 会反复哈希它）。 */
        private final int cachedHash;

        public StencilState(boolean enabled,
                RenderState.StencilOperation frontFail,
                RenderState.StencilOperation frontDepthFail,
                RenderState.StencilOperation frontPass,
                RenderState.StencilOperation backFail,
                RenderState.StencilOperation backDepthFail,
                RenderState.StencilOperation backPass,
                RenderState.TestFunction frontFunc,
                RenderState.TestFunction backFunc,
                int frontRef, int backRef, int frontMask, int backMask) {
            this.enabled = enabled;
            this.frontFail = frontFail != null ? frontFail : RenderState.StencilOperation.Keep;
            this.frontDepthFail = frontDepthFail != null
                    ? frontDepthFail : RenderState.StencilOperation.Keep;
            this.frontPass = frontPass != null ? frontPass : RenderState.StencilOperation.Keep;
            this.backFail = backFail != null ? backFail : RenderState.StencilOperation.Keep;
            this.backDepthFail = backDepthFail != null
                    ? backDepthFail : RenderState.StencilOperation.Keep;
            this.backPass = backPass != null ? backPass : RenderState.StencilOperation.Keep;
            this.frontFunc = frontFunc != null ? frontFunc : RenderState.TestFunction.Always;
            this.backFunc = backFunc != null ? backFunc : RenderState.TestFunction.Always;
            this.frontRef = frontRef;
            this.backRef = backRef;
            this.frontMask = frontMask;
            this.backMask = backMask;

            int h = enabled ? 1 : 0;
            h = 31 * h + this.frontFail.ordinal();
            h = 31 * h + this.frontDepthFail.ordinal();
            h = 31 * h + this.frontPass.ordinal();
            h = 31 * h + this.backFail.ordinal();
            h = 31 * h + this.backDepthFail.ordinal();
            h = 31 * h + this.backPass.ordinal();
            h = 31 * h + this.frontFunc.ordinal();
            h = 31 * h + this.backFunc.ordinal();
            h = 31 * h + this.frontRef;
            h = 31 * h + this.backRef;
            h = 31 * h + this.frontMask;
            h = 31 * h + this.backMask;
            this.cachedHash = h;
        }

        public static StencilState from(RenderState rs) {
            if (rs == null || !rs.isStencilTest()) {
                return OFF;
            }
            return new StencilState(true,
                    rs.getFrontStencilStencilFailOperation(),
                    rs.getFrontStencilDepthFailOperation(),
                    rs.getFrontStencilDepthPassOperation(),
                    rs.getBackStencilStencilFailOperation(),
                    rs.getBackStencilDepthFailOperation(),
                    rs.getBackStencilDepthPassOperation(),
                    rs.getFrontStencilFunction(),
                    rs.getBackStencilFunction(),
                    rs.getFrontStencilReference(),
                    rs.getBackStencilReference(),
                    rs.getFrontStencilMask(),
                    rs.getBackStencilMask());
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof StencilState)) return false;
            StencilState s = (StencilState) o;
            return enabled == s.enabled
                    && frontRef == s.frontRef && backRef == s.backRef
                    && frontMask == s.frontMask && backMask == s.backMask
                    && frontFail == s.frontFail && frontDepthFail == s.frontDepthFail
                    && frontPass == s.frontPass && backFail == s.backFail
                    && backDepthFail == s.backDepthFail && backPass == s.backPass
                    && frontFunc == s.frontFunc && backFunc == s.backFunc;
        }

        @Override
        public int hashCode() {
            return cachedHash;
        }

        @Override
        public String toString() {
            return "StencilState{enabled=" + enabled
                    + ", front=" + frontFunc + "/" + frontRef + "/" + frontMask
                    + ", back=" + backFunc + "/" + backRef + "/" + backMask + '}';
        }
    }

    /** 模板测试状态。 */
    public final StencilState stencil;

    /** 是否线框渲染（需要 fillModeNonSolid 特性）。 */
    public final boolean wireframe;

    /** 线宽（> 1 需要 wideLines 特性）。 */
    public final float lineWidth;

    /** 是否开启 Alpha-To-Coverage（MSAA 下常用） */
    public final boolean alphaToCoverage;

    /** 不可变对象的哈希缓存：每 draw 会在多张 Map 中复用同一个 key。 */
    private final int cachedHash;

    public VkPipelineKey(
            VkShaderKey shaderKey,
            PassKey passKey,
            int cullMode,
            boolean depthTest,
            boolean depthWrite,
            int depthCompareOp,
            boolean colorWrite,
            boolean polyOffsetEnabled,
            float polyOffsetFactor,
            float polyOffsetUnits,
            Mesh.Mode topology,
            RenderState.BlendMode blendMode,
            RenderState.BlendFunc blendSrcRgb,
            RenderState.BlendFunc blendDstRgb,
            RenderState.BlendFunc blendSrcAlpha,
            RenderState.BlendFunc blendDstAlpha,
            RenderState.BlendEquation blendEquation,
            RenderState.BlendEquationAlpha blendEquationAlpha,
            long vertexLayoutMask,
            long vertexBoundMask,
            int[] vertexComponentCounts,
            int[] vertexLocations,
            boolean alphaToCoverage
    ) {
        this(shaderKey, passKey, cullMode, depthTest, depthWrite, depthCompareOp, colorWrite,
                polyOffsetEnabled, polyOffsetFactor, polyOffsetUnits, topology,
                blendMode, blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha,
                blendEquation, blendEquationAlpha, vertexLayoutMask, vertexBoundMask,
                vertexComponentCounts, vertexLocations, alphaToCoverage,
                StencilState.OFF, false, 1f);
    }

    public VkPipelineKey(
            VkShaderKey shaderKey,
            PassKey passKey,
            int cullMode,
            boolean depthTest,
            boolean depthWrite,
            int depthCompareOp,
            boolean colorWrite,
            boolean polyOffsetEnabled,
            float polyOffsetFactor,
            float polyOffsetUnits,
            Mesh.Mode topology,
            RenderState.BlendMode blendMode,
            RenderState.BlendFunc blendSrcRgb,
            RenderState.BlendFunc blendDstRgb,
            RenderState.BlendFunc blendSrcAlpha,
            RenderState.BlendFunc blendDstAlpha,
            RenderState.BlendEquation blendEquation,
            RenderState.BlendEquationAlpha blendEquationAlpha,
            long vertexLayoutMask,
            long vertexBoundMask,
            int[] vertexComponentCounts,
            int[] vertexLocations,
            boolean alphaToCoverage,
            StencilState stencil,
            boolean wireframe,
            float lineWidth
    ) {
        this(shaderKey, passKey, cullMode, depthTest, depthWrite, depthCompareOp, colorWrite,
                polyOffsetEnabled, polyOffsetFactor, polyOffsetUnits, topology,
                blendMode, blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha,
                blendEquation, blendEquationAlpha, vertexLayoutMask, vertexBoundMask,
                vertexComponentCounts, vertexLocations, alphaToCoverage,
                stencil, wireframe, lineWidth, 0);
    }

    public VkPipelineKey(
            VkShaderKey shaderKey,
            PassKey passKey,
            int cullMode,
            boolean depthTest,
            boolean depthWrite,
            int depthCompareOp,
            boolean colorWrite,
            boolean polyOffsetEnabled,
            float polyOffsetFactor,
            float polyOffsetUnits,
            Mesh.Mode topology,
            RenderState.BlendMode blendMode,
            RenderState.BlendFunc blendSrcRgb,
            RenderState.BlendFunc blendDstRgb,
            RenderState.BlendFunc blendSrcAlpha,
            RenderState.BlendFunc blendDstAlpha,
            RenderState.BlendEquation blendEquation,
            RenderState.BlendEquationAlpha blendEquationAlpha,
            long vertexLayoutMask,
            long vertexBoundMask,
            int[] vertexComponentCounts,
            int[] vertexLocations,
            boolean alphaToCoverage,
            StencilState stencil,
            boolean wireframe,
            float lineWidth,
            int patchControlPoints
    ) {
        this.shaderKey = shaderKey;
        this.passKey = passKey;
        this.cullMode = cullMode;
        this.depthTest = depthTest;
        this.depthWrite = depthWrite;
        this.depthCompareOp = depthCompareOp;
        this.colorWrite = colorWrite;
        this.polyOffsetEnabled = polyOffsetEnabled;
        this.polyOffsetFactor = polyOffsetFactor;
        this.polyOffsetUnits = polyOffsetUnits;
        this.topology = topology != null ? topology : Mesh.Mode.Triangles;
        this.patchControlPoints = Math.max(0, patchControlPoints);
        this.blendMode = blendMode != null ? blendMode : RenderState.BlendMode.Off;
        this.blendSrcRgb = blendSrcRgb;
        this.blendDstRgb = blendDstRgb;
        this.blendSrcAlpha = blendSrcAlpha;
        this.blendDstAlpha = blendDstAlpha;
        this.blendEquation = blendEquation;
        this.blendEquationAlpha = blendEquationAlpha;
        this.vertexLayoutMask = vertexLayoutMask;
        this.vertexBoundMask = vertexBoundMask;
        this.vertexComponentCounts = vertexComponentCounts != null ? vertexComponentCounts.clone() : new int[0];
        this.vertexLocations = vertexLocations != null ? vertexLocations.clone() : new int[0];
        this.alphaToCoverage = alphaToCoverage;
        this.stencil = stencil != null ? stencil : StencilState.OFF;
        this.wireframe = wireframe;
        this.lineWidth = lineWidth;
        this.cachedHash = computeHash();
    }

    /**
     * 获取 vertexLayoutMask 中所有启用的 VertexBuffer.Type 的 ordinal 数组。
     * 按 ordinal 升序排列。
     *
     * <p>结果只取决于不可变的 {@link #vertexLayoutMask}，缓存起来避免每 draw 分配
     * （{@code DrawExecutor.drawMesh} 每条命令都要用它）。</p>
     */
    public int[] activeTypes() {
        int[] cached = cachedActiveTypes;
        if (cached != null) {
            return cached;
        }
        int count = Long.bitCount(vertexLayoutMask);
        if (count == 0) {
            cachedActiveTypes = EMPTY_INTS;
            return EMPTY_INTS;
        }
        int[] result = new int[count];
        int idx = 0;
        for (int i = 0; i < 64; i++) {
            if ((vertexLayoutMask & (1L << i)) != 0) {
                result[idx++] = i;
            }
        }
        cachedActiveTypes = result;
        return result;
    }

    private static final int[] EMPTY_INTS = new int[0];

    /** {@link #activeTypes()} 的缓存（延迟计算，竞态下写同一个值）。 */
    private int[] cachedActiveTypes;

    /**
     * 该属性是否由 mesh 实际提供（false = 使用 stride 0 的默认绑定）。
     */
    public boolean isBound(int typeOrdinal) {
        return (vertexBoundMask & (1L << typeOrdinal)) != 0;
    }

    /**
     * 获取指定 VertexBuffer.Type 的分量数。
     */
    public int getComponentCount(int typeOrdinal) {
        if ((vertexLayoutMask & (1L << typeOrdinal)) == 0) {
            return 0;
        }
        if (typeOrdinal >= 0 && typeOrdinal < vertexComponentCounts.length) {
            return vertexComponentCounts[typeOrdinal];
        }
        return 0;
    }

    /**
     * 获取指定 VertexBuffer.Type 的 shader location。
     */
    public int getLocation(int typeOrdinal) {
        if ((vertexLayoutMask & (1L << typeOrdinal)) == 0) {
            return -1;
        }
        if (typeOrdinal >= 0 && typeOrdinal < vertexLocations.length) {
            return vertexLocations[typeOrdinal];
        }
        return -1;
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }

    private int computeHash() {
        int result = shaderKey != null ? shaderKey.hashCode() : 0;
        result = 31 * result + (passKey != null ? passKey.hashCode() : 0);
        result = 31 * result + cullMode;
        result = 31 * result + (depthTest ? 1 : 0);
        result = 31 * result + (depthWrite ? 1 : 0);
        result = 31 * result + depthCompareOp;
        result = 31 * result + (colorWrite ? 1 : 0);
        result = 31 * result + (polyOffsetEnabled ? 1 : 0);
        result = 31 * result + Float.floatToIntBits(polyOffsetFactor);
        result = 31 * result + Float.floatToIntBits(polyOffsetUnits);
        result = 31 * result + (topology != null ? topology.ordinal() : 0);
        result = 31 * result + patchControlPoints;
        result = 31 * result + (blendMode != null ? blendMode.ordinal() : 0);
        result = 31 * result + (blendSrcRgb != null ? blendSrcRgb.ordinal() : 0);
        result = 31 * result + (blendDstRgb != null ? blendDstRgb.ordinal() : 0);
        result = 31 * result + (blendSrcAlpha != null ? blendSrcAlpha.ordinal() : 0);
        result = 31 * result + (blendDstAlpha != null ? blendDstAlpha.ordinal() : 0);
        result = 31 * result + (blendEquation != null ? blendEquation.ordinal() : 0);
        result = 31 * result + (blendEquationAlpha != null ? blendEquationAlpha.ordinal() : 0);
        result = 31 * result + (int) (vertexLayoutMask ^ (vertexLayoutMask >>> 32));
        result = 31 * result + (int) (vertexBoundMask ^ (vertexBoundMask >>> 32));
        result = 31 * result + java.util.Arrays.hashCode(vertexComponentCounts);
        result = 31 * result + java.util.Arrays.hashCode(vertexLocations);
        result = 31 * result + (alphaToCoverage ? 1 : 0);
        result = 31 * result + stencil.hashCode();
        result = 31 * result + (wireframe ? 1 : 0);
        result = 31 * result + Float.floatToIntBits(lineWidth);
        return result;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof VkPipelineKey)) {
            return false;
        }
        VkPipelineKey k = (VkPipelineKey) o;

        return cullMode == k.cullMode
                && depthTest == k.depthTest
                && depthWrite == k.depthWrite
                && depthCompareOp == k.depthCompareOp
                && colorWrite == k.colorWrite
                && polyOffsetEnabled == k.polyOffsetEnabled
                && Float.compare(polyOffsetFactor, k.polyOffsetFactor) == 0
                && Float.compare(polyOffsetUnits, k.polyOffsetUnits) == 0
                && topology == k.topology
                && patchControlPoints == k.patchControlPoints
                && blendMode == k.blendMode
                && blendSrcRgb == k.blendSrcRgb
                && blendDstRgb == k.blendDstRgb
                && blendSrcAlpha == k.blendSrcAlpha
                && blendDstAlpha == k.blendDstAlpha
                && blendEquation == k.blendEquation
                && blendEquationAlpha == k.blendEquationAlpha
                && vertexLayoutMask == k.vertexLayoutMask
                && vertexBoundMask == k.vertexBoundMask
                && java.util.Arrays.equals(vertexComponentCounts, k.vertexComponentCounts)
                && java.util.Arrays.equals(vertexLocations, k.vertexLocations)
                && alphaToCoverage == k.alphaToCoverage
                && wireframe == k.wireframe
                && Float.compare(lineWidth, k.lineWidth) == 0
                && Objects.equals(stencil, k.stencil)
                && Objects.equals(shaderKey, k.shaderKey)
                && Objects.equals(passKey, k.passKey);
    }

    // ==========================================================
    // 工厂方法区
    // ==========================================================

    /**
     * 返回一个“默认管线键”（仅用于初始化 / Fallback）。
     */
    public static VkPipelineKey base() {
        return new VkPipelineKey(
                new VkShaderKey(0, 0, new VkVariantKey(false, false, false)),
                null,
                VK_CULL_MODE_NONE,
                true,
                true,
                VK_COMPARE_OP_LESS_OR_EQUAL,
                true,
                false,
                0f,
                0f,
                Mesh.Mode.Triangles,
                RenderState.BlendMode.Off,
                RenderState.BlendFunc.Src_Alpha,
                RenderState.BlendFunc.One_Minus_Src_Alpha,
                RenderState.BlendFunc.One,
                RenderState.BlendFunc.One_Minus_Src_Alpha,
                RenderState.BlendEquation.Add,
                RenderState.BlendEquationAlpha.InheritColor,
                0L,
                0L,
                new int[0],
                new int[0],
                false
        );
    }

    /**
     * 根据 JME3 的 RenderState 构建 Vulkan 管线键。
     *
     * <p>所有可变状态都被“固化”为不可变的管线键。与 OpenGL 后端不同，
     * 透明混合<strong>不再</strong>隐式关闭深度测试/写入：这由
     * {@link RenderState#isDepthTest()} / {@link RenderState#isDepthWrite()} 决定。</p>
     */
    public static VkPipelineKey fromHashes(
            int vertHash,
            int fragHash,
            RenderState rs,
            VkVariantKey variant,
            PassKey passKey,
            Mesh.Mode mode,
            long vertexLayoutMask,
            long vertexBoundMask,
            int[] vertexComponentCounts,
            int[] vertexLocations,
            boolean alphaToCoverage
    ) {
        return fromHashes(vertHash, 0, 0, 0, fragHash, rs, variant, passKey, mode,
                vertexLayoutMask, vertexBoundMask, vertexComponentCounts, vertexLocations,
                alphaToCoverage, 0);
    }

    /**
     * 完整版本：包含细分/几何阶段 hash 与 patch 控制点数。
     */
    public static VkPipelineKey fromHashes(
            int vertHash,
            int tescHash,
            int teseHash,
            int geomHash,
            int fragHash,
            RenderState rs,
            VkVariantKey variant,
            PassKey passKey,
            Mesh.Mode mode,
            long vertexLayoutMask,
            long vertexBoundMask,
            int[] vertexComponentCounts,
            int[] vertexLocations,
            boolean alphaToCoverage,
            int patchControlPoints
    ) {
        VkShaderKey sk = new VkShaderKey(vertHash, tescHash, teseHash, geomHash, fragHash, variant);

        if (rs == null) {
            return new VkPipelineKey(
                    sk, passKey,
                    VK_CULL_MODE_NONE, true, true, VK_COMPARE_OP_LESS_OR_EQUAL,
                    true, false, 0f, 0f, mode,
                    RenderState.BlendMode.Off,
                    RenderState.BlendFunc.Src_Alpha, RenderState.BlendFunc.One_Minus_Src_Alpha,
                    RenderState.BlendFunc.One, RenderState.BlendFunc.One_Minus_Src_Alpha,
                    RenderState.BlendEquation.Add, RenderState.BlendEquationAlpha.InheritColor,
                    vertexLayoutMask, vertexBoundMask, vertexComponentCounts, vertexLocations,
                    alphaToCoverage, StencilState.OFF, false, 1f, patchControlPoints
            );
        }

        // ---- Face Culling ----
        int vkCull;
        if (rs.getFaceCullMode() == null) {
            vkCull = VK_CULL_MODE_BACK_BIT;
        } else {
            switch (rs.getFaceCullMode()) {
                case Off:
                    vkCull = VK_CULL_MODE_NONE;
                    break;
                case Front:
                    vkCull = VK_CULL_MODE_FRONT_BIT;
                    break;
                case FrontAndBack:
                    vkCull = VK_CULL_MODE_FRONT_BIT | VK_CULL_MODE_BACK_BIT;
                    break;
                case Back:
                default:
                    vkCull = VK_CULL_MODE_BACK_BIT;
                    break;
            }
        }

        // ---- Depth ----
        int compareOp = VK_COMPARE_OP_LESS_OR_EQUAL;
        if (rs.getDepthFunc() != null) {
            switch (rs.getDepthFunc()) {
                case Never:
                    compareOp = VK_COMPARE_OP_NEVER;
                    break;
                case Less:
                    compareOp = VK_COMPARE_OP_LESS;
                    break;
                case LessOrEqual:
                    compareOp = VK_COMPARE_OP_LESS_OR_EQUAL;
                    break;
                case Greater:
                    compareOp = VK_COMPARE_OP_GREATER;
                    break;
                case GreaterOrEqual:
                    compareOp = VK_COMPARE_OP_GREATER_OR_EQUAL;
                    break;
                case Equal:
                    compareOp = VK_COMPARE_OP_EQUAL;
                    break;
                case NotEqual:
                    compareOp = VK_COMPARE_OP_NOT_EQUAL;
                    break;
                case Always:
                    compareOp = VK_COMPARE_OP_ALWAYS;
                    break;
                default:
                    compareOp = VK_COMPARE_OP_LESS_OR_EQUAL;
                    break;
            }
        }

        // ---- Blending ----
        RenderState.BlendMode blendMode = rs.getBlendMode() != null
                ? rs.getBlendMode()
                : RenderState.BlendMode.Off;
        RenderState.BlendFunc srcRgb;
        RenderState.BlendFunc dstRgb;
        RenderState.BlendFunc srcAlpha;
        RenderState.BlendFunc dstAlpha;
        if (blendMode == RenderState.BlendMode.Custom) {
            srcRgb = rs.getCustomSfactorRGB();
            dstRgb = rs.getCustomDfactorRGB();
            srcAlpha = rs.getCustomSfactorAlpha();
            dstAlpha = rs.getCustomDfactorAlpha();
        } else {
            srcRgb = defaultSrcRgb(blendMode);
            dstRgb = defaultDstRgb(blendMode);
            srcAlpha = defaultSrcAlpha(blendMode);
            dstAlpha = defaultDstAlpha(blendMode);
        }

        RenderState.BlendEquation equation = rs.getBlendEquation() != null
                ? rs.getBlendEquation()
                : RenderState.BlendEquation.Add;
        RenderState.BlendEquationAlpha equationAlpha = rs.getBlendEquationAlpha() != null
                ? rs.getBlendEquationAlpha()
                : RenderState.BlendEquationAlpha.InheritColor;

        // ---- Polygon offset ----
        boolean polyOffset = rs.isPolyOffset();
        float polyFactor = polyOffset ? rs.getPolyOffsetFactor() : 0f;
        float polyUnits = polyOffset ? rs.getPolyOffsetUnits() : 0f;

        return new VkPipelineKey(
                sk,
                passKey,
                vkCull,
                rs.isDepthTest(),
                rs.isDepthWrite(),
                compareOp,
                rs.isColorWrite(),
                polyOffset,
                polyFactor,
                polyUnits,
                mode,
                blendMode,
                srcRgb, dstRgb, srcAlpha, dstAlpha,
                equation, equationAlpha,
                vertexLayoutMask,
                vertexBoundMask,
                vertexComponentCounts,
                vertexLocations,
                alphaToCoverage,
                StencilState.from(rs),
                rs.isWireframe(),
                rs.getLineWidth(),
                patchControlPoints
        );
    }

    // 与 GLRenderer.applyRenderState 保持一致（多 pass 光照/后处理依赖同样的语义）

    private static RenderState.BlendFunc defaultSrcRgb(RenderState.BlendMode mode) {
        switch (mode) {
            case Additive:
            case AlphaAdditive:
            case Alpha:
            case AlphaSumA:
                return RenderState.BlendFunc.Src_Alpha;
            case PremultAlpha:
            case Color:
            case Screen:
                return RenderState.BlendFunc.One;
            case Modulate:
            case ModulateX2:
                return RenderState.BlendFunc.Dst_Color;
            case Exclusion:
                return RenderState.BlendFunc.One_Minus_Dst_Color;
            case Off:
            default:
                return RenderState.BlendFunc.One;
        }
    }

    private static RenderState.BlendFunc defaultDstRgb(RenderState.BlendMode mode) {
        switch (mode) {
            case Additive:
            case AlphaAdditive:
                return RenderState.BlendFunc.One;
            case Alpha:
            case AlphaSumA:
            case PremultAlpha:
                return RenderState.BlendFunc.One_Minus_Src_Alpha;
            case Modulate:
                return RenderState.BlendFunc.Zero;
            case ModulateX2:
                return RenderState.BlendFunc.Src_Color;
            case Color:
            case Screen:
            case Exclusion:
                return RenderState.BlendFunc.One_Minus_Src_Color;
            case Off:
            default:
                return RenderState.BlendFunc.Zero;
        }
    }

    private static RenderState.BlendFunc defaultSrcAlpha(RenderState.BlendMode mode) {
        if (mode == RenderState.BlendMode.AlphaSumA) {
            return RenderState.BlendFunc.One;
        }
        return defaultSrcRgb(mode);
    }

    private static RenderState.BlendFunc defaultDstAlpha(RenderState.BlendMode mode) {
        if (mode == RenderState.BlendMode.AlphaSumA) {
            return RenderState.BlendFunc.One;
        }
        return defaultDstRgb(mode);
    }
}
