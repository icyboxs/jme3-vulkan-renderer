package com.jme3.renderer.vulkan.cmd;

import java.util.List;
import java.util.Objects;

/**
 * Layer 3 合并白名单（计划 §8.4 + C8 补录 13 条 + 候选 14 定案）：判定一段连续不透明
 * draw 能否合并成一次实例化绘制。
 *
 * <p><b>纯函数 + 无副作用 + 可单测</b>——C11 的交付物，按 C8 spike 的指导提前到 C9 之前落地：
 * 同一份谓词既产出 Q4a 的结构占比（`[stats] instanceMerge:`），又是将来合并 pass 的骨架。
 * 任何一条不满足 ⇒ 退回逐 draw。</p>
 *
 * <p><b>第 5 条是身份而非布局签名</b>（spike doc 已定死）：一次 {@code vkCmdDrawIndexed(ic, N)}
 * 只能绑一组顶点缓冲，不同 Mesh 对象即使数据相同也是两块 VkBuffer ⇒ Layer 3 是共享 Mesh
 * 实例化。在 unique-mesh 场景上测占比度量的是 jME 的 Mesh 所有权模型，不是本规则。</p>
 *
 * <p><b>C11 新增面</b>：谓词 13（同 {@code profileTaskId}——GPU 任务时间戳区间不被合并塌缩
 * 静默失真）、sampler 溢出守卫（第 33 个 sampler 不进批处理 key ⇒ 直接不合并）、候选 14
 * 定案（用户 VS 引用 {@code gl_InstanceIndex}/{@code gl_BaseInstance} ⇒ 永不合并；数据驱动
 * 的顶点位移经 per-instance 索引天然安全，见 {@code ShaderStageSet.usesInstanceBuiltin}）。</p>
 */
public final class AutoInstanceMergeRule {

    /** run ≥ 3 才值得合并（可配 minGroupSize）。 */
    public static final int DEFAULT_MIN_GROUP_SIZE = 3;
    /** 单次实例化 draw 的实例数上限。 */
    public static final int DEFAULT_MAX_INSTANCES = 1024;

    private AutoInstanceMergeRule() {
    }

    /**
     * 单条 draw 是否满足全部合并谓词（run 长度条件除外，那由 {@link #findMergeRun} 判定）。
     */
    public static boolean isMergeCandidate(DrawCmd dc) {
        // renderState 必须非空：谓词 2/7 直接读它（isRenderable 不覆盖这一项）。
        if (dc == null || !dc.isRenderable() || dc.renderState == null) {
            return false;
        }
        // 1) 不透明（与 DrawQueue.isOpaque 同口径）：depthTest + depthWrite + blend Off。
        com.jme3.renderer.vulkan.pipeline.VkPipelineKey key = dc.pipelineKey;
        if (key == null || !key.depthTest || !key.depthWrite
                || key.blendMode != com.jme3.material.RenderState.BlendMode.Off) {
            return false;
        }
        // 2) depthCompareOp ∈ {Less, LessOrEqual}：Equal/Greater 依赖已有深度内容。
        // null（未设置）按 VkPipelineKey 的默认值 LessOrEqual 处理，允许合并。
        com.jme3.material.RenderState.TestFunction cmp = dc.renderState.getDepthFunc();
        if (cmp != null && cmp != com.jme3.material.RenderState.TestFunction.Less
                && cmp != com.jme3.material.RenderState.TestFunction.LessOrEqual) {
            return false;
        }
        // 5) 同 VkMeshGpu 身份的前提：必须有已解析的 mesh。
        if (dc.meshGpu == null) {
            return false;
        }
        // 6) 需要 UBO 布局才能区分材质级区段与 per-object 成员（后者允许不同）。
        if (dc.uboLayout == null) {
            return false;
        }
        // 8) 无应用级 ubos[] / ssbos[] / images[] 参与。
        for (int i = 0; i < 16; i++) {
            if (dc.ubos[i] != null || dc.ssbos[i] != null || dc.images[i] != null) {
                return false;
            }
        }
        // 9) shader 无 TCS/TES/GS stage。
        com.jme3.renderer.vulkan.shader.ShaderStageSet stages = dc.shaderStages;
        if (stages == null || stages.hasTessellation() || stages.hasGeometry()) {
            return false;
        }
        // 14)（候选 14 的定案形态，见 ShaderStageSet.usesInstanceBuiltin javadoc）用户 VS
        // 代码引用 gl_InstanceIndex/gl_BaseInstance ⇒ 合并改变其值 ⇒ 永不合并该程序。
        if (stages.usesInstanceBuiltin) {
            return false;
        }
        // 10) mesh 未自带 Type.InstanceData（避免二次实例化）。
        if (dc.instanceData != null) {
            return false;
        }
        // 10b)（审阅修正）硬件实例化 draw 本身（instanceCount > 1）必须拒：合并把 M 个
        // 各 M 实例的 draw 塌成 N 实例，实例数语义直接错（DrawExecutor 用
        // Math.max(1, dc.instanceCount) 发 draw，谓词 10 的 instanceData 检查不覆盖
        // “有 instanceCount 无 instanceData”的形态）。
        if (dc.instanceCount != 1) {
            return false;
        }
        // 11) 材质未定义 POINT_SPRITE。
        if (containsDefine(dc.vertDefines, "POINT_SPRITE") || containsDefine(dc.fragDefines, "POINT_SPRITE")) {
            return false;
        }
        // sampler 溢出（spike Q4 边界「第 33 个 sampler」、C7 binder 截断修复的同一形态）：
        // customImageSlots/customImageTextures 只有 32 宽，bindMaterialSamplers 到顶即停并计
        // cachePressure.samplerBindingOverflow。此时第 33+ 个 sampler 不在批处理 key 里，两条
        // 前 32 相同、第 33 不同的 draw 会被谓词 4 误判为可合并 ⇒ 描述符误复用串材质。溢出即
        // 拒绝合并（保守；真发生 >32 sampler 的着色器本就是降级路径）。
        if (dc.customImageCount >= dc.customImageTextures.length) {
            return false;
        }
        return true;
    }

    /** 不可合并的哨兵值（C8 三轮评审：热路径零分配，返回打包 long 而非 new int[]）。 */
    public static final long NO_RUN = -1L;

    /**
     * @return 从 {@code from} 开始、满足全部谓词且与锚点逐条相等的 [start, end) 区间，
     *         打包为 {@code ((long) start << 32) | (end & 0xFFFFFFFFL)}；不合格
     *         （run &lt; minGroupSize，或 {@code from} 处根本不是候选）返回 {@link #NO_RUN}。
     *         区间长度上限恰为 maxInstances：§8.4 第 12 条对超长同型串语义是<b>按 cap 切块</b>
     *         （1025 条同型 = 1024 一块 + 尾 1 条，尾块 &lt; minGroupSize 不合格但前块不受影响），
     *         调用方以 {@code pos = end} 续块推进，全扫描 O(N)。
     *         解包：start = {@code (int) (r >>> 32)}，end = {@code (int) r}。
     */
    public static long findMergeRun(List<DrawCmd> list, int from, int maxInstances) {
        if (list == null || from < 0 || from >= list.size()) {
            return NO_RUN;
        }
        DrawCmd anchor = list.get(from);
        if (!isMergeCandidate(anchor)) {
            return NO_RUN;
        }
        int end = from + 1;
        // 守卫是 "<"：run 到 maxInstances 即封顶。曾用 "<=" 时 end 可达 from + maxInstances + 1，
        // 整段判 NO_RUN——同型单位越多越不给合并（指标反向），且调用方 pos++ 重扫退化为
        // O(N × maxInstances)（C8 四轮评审问题 1）。
        while (end < list.size() && end - from < maxInstances) {
            DrawCmd next = list.get(end);
            if (!isMergeCandidate(next) || !matchesAnchor(next, anchor)) {
                break;
            }
            end++;
        }
        int run = end - from;
        // run > maxInstances 为防御性冗余：上面的 "<" 守卫已使其不可达。
        if (run < DEFAULT_MIN_GROUP_SIZE || run > maxInstances) {
            return NO_RUN;
        }
        return ((long) from << 32) | (end & 0xFFFFFFFFL);
    }

    /** 与锚点的逐条相等性（谓词 3/4/5/6/7——单条谓词已在 isMergeCandidate 里判过）。 */
    private static boolean matchesAnchor(DrawCmd dc, DrawCmd anchor) {
        // 13) 同 profileTaskId（spike 白名单第 13 条，C9 定稿 = 谓词式而非「剖析期禁合并」）：
        // GpuTaskProfiler 按录制序取每个 task 的首/末 draw 写时间戳，合并把 N 条塌成一条且
        // 只携带一个 id ⇒ 另一 task 的区间静默失真（VulkanPerStepGpuTimerTest 拦不住这种）。
        // 同 id 的 run 塌成一条仍完整包住该 task 的执行区间，语义无损。未剖析时 id 恒 -1，
        // 该谓词对常态帧零成本（Q4a 门值读数的口径不变）。
        if (dc.profileTaskId != anchor.profileTaskId) {
            return false;
        }
        // 3) 同 pipelineKey：对象身份相等，沿用 binder 的身份不变式。
        if (dc.pipelineKey != anchor.pipelineKey) {
            return false;
        }
        // 4) 同 materialBatchKey（equals）。
        if (!Objects.equals(dc.materialBatchKey, anchor.materialBatchKey)) {
            return false;
        }
        // 5) 同 VkMeshGpu 身份。
        if (dc.meshGpu != anchor.meshGpu) {
            return false;
        }
        // 6) 材质级 UBO 区段逐字节相同：per-object 成员（g_*Matrix，合并后正是实例数组要携带的
        //    数据）允许不同——同一 run 内世界矩阵必然各不相等。布局对象必须同一份，否则字段表不可比；
        //    VkUboLayout 没有 equals，身份相等由 StaticVariant interning 保证（谓词 3 同 key ⇒
        //    同 staticHit.uboLayout）。
        com.jme3.renderer.vulkan.resource.VkUboLayout layout = dc.uboLayout;
        if (layout != anchor.uboLayout || dc.uboUsedFloats != anchor.uboUsedFloats) {
            return false;
        }
        for (com.jme3.renderer.vulkan.resource.VkUboLayout.UboField f : layout.fields) {
            if (com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.PER_OBJECT_UNIFORMS.contains(f.name)) {
                continue;
            }
            // C10 的块尾 pad 不参与比较：它不被任何代码读、packUbo 不写它（DrawCmd.recycle
            // 清零后恒 0，但把「合并窗口」绑在 padding 的字节值上是无意义的脆弱耦合）。
            if (com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.INSTANCE_SSBO_PAD_NAME
                    .equals(f.name)) {
                continue;
            }
            int start = f.offset / 4;
            int end = start + f.size / 4;
            for (int i = start; i < end && i < dc.uboData.length; i++) {
                if (dc.uboData[i] != anchor.uboData[i]) {
                    return false;
                }
            }
        }
        // 7) viewport / scissor / depthRange 相同；polygonOffset、lineWidth、wireframe 一致。
        if (dc.vpX != anchor.vpX || dc.vpY != anchor.vpY
                || dc.vpW != anchor.vpW || dc.vpH != anchor.vpH) {
            return false;
        }
        if (dc.clipEnabled != anchor.clipEnabled
                || (dc.clipEnabled && (dc.clipX != anchor.clipX || dc.clipY != anchor.clipY
                        || dc.clipW != anchor.clipW || dc.clipH != anchor.clipH))) {
            return false;
        }
        if (dc.depthRangeStart != anchor.depthRangeStart || dc.depthRangeEnd != anchor.depthRangeEnd) {
            return false;
        }
        com.jme3.material.RenderState rs = dc.renderState;
        com.jme3.material.RenderState ars = anchor.renderState;
        boolean polyOffset = rs.isPolyOffset();
        float polyFactor = polyOffset ? rs.getPolyOffsetFactor() : 0f;
        float polyUnits = polyOffset ? rs.getPolyOffsetUnits() : 0f;
        boolean aPolyOffset = ars.isPolyOffset();
        if (polyOffset != aPolyOffset
                || polyFactor != (aPolyOffset ? ars.getPolyOffsetFactor() : 0f)
                || polyUnits != (aPolyOffset ? ars.getPolyOffsetUnits() : 0f)
                || rs.isWireframe() != ars.isWireframe()
                || rs.getLineWidth() != ars.getLineWidth()) {
            return false;
        }
        return true;
    }

    /**
     * define 是否以 "#define NAME" 形式出现（词边界 = 名字后须为空白或串尾）。
     * 手写扫描、零分配——本判定在 per-draw 路径上（Q4a 计数对每条 draw 调两次 vert/frag），
     * 现场 Pattern.compile 一条 draw 一次编译，会抬高被测对象本身、使跨轮 profiling
     * 数字不可比（C8 三轮评审问题 1）。语义与旧正则 {@code #define\s+NAME(\s|$)} 一致。
     */
    private static boolean containsDefine(String defines, String name) {
        if (defines == null) {
            return false;
        }
        final String prefix = "#define";
        final int len = defines.length();
        int i = 0;
        while (true) {
            int hash = defines.indexOf(prefix, i);
            if (hash < 0) {
                return false;
            }
            int j = hash + prefix.length();
            // "#define" 之后必须是 \s+（至少一个空白），再匹配名字本体。
            if (j < len && Character.isWhitespace(defines.charAt(j))) {
                while (j < len && Character.isWhitespace(defines.charAt(j))) {
                    j++;
                }
                if (defines.startsWith(name, j)) {
                    int after = j + name.length();
                    if (after == len || Character.isWhitespace(defines.charAt(after))) {
                        return true;
                    }
                }
            }
            i = j > i ? j : i + 1;
        }
    }
}
