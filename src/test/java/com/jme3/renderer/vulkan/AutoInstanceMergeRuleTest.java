package com.jme3.renderer.vulkan;

import com.jme3.material.RenderState;
import com.jme3.renderer.vulkan.cmd.AutoInstanceMergeRule;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.cmd.MaterialBatchKey;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.renderer.vulkan.shader.ShaderStageSet;
import com.jme3.scene.Mesh;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §8.4 合并白名单的 CPU 单测（计划 C11，按 C8 spike 指导提前落地）：12 条谓词各写正反用例。
 *
 * <p><b>身份谓词的测试纪律</b>：谓词 3/5 是对象身份相等。真实执行里 DrawCmdBuilder 的
 * StaticVariant 缓存让同一管线状态的所有 draw 共享<b>同一个</b> VkPipelineKey / VkMeshGpu
 * 实例（{@code dc.pipelineKey = staticHit.key}），所以 run 测试里的所有 draw 必须共用一个
 * key/meshGpu 对象——否则用例会被谓词 3/5 误杀，测不到它声称要测的那条谓词。</p>
 */
class AutoInstanceMergeRuleTest {

    /**
     * 真实反射出的 UBO 布局：一个材质级成员（m_MatParam@0）+ 一个 per-object 成员
     * （g_WorldMatrix@64，std140）。谓词 6 只比前者。
     */
    private static com.jme3.renderer.vulkan.resource.VkUboLayout testLayout() {
        String src = "layout(set = 0, binding = 0) uniform Block {\n"
                + "float m_MatParam;\nmat4 g_WorldMatrix;\n} B;\n"
                + "void main() { gl_Position = B.g_WorldMatrix * vec4(B.m_MatParam); }\n";
        var rr = new com.jme3.renderer.vulkan.reflection.SpirvReflector().reflect(
                com.jme3.renderer.vulkan.shader.GlslToSpirv.compileVulkan(src,
                        org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT), null, 1, 0);
        return com.jme3.renderer.vulkan.resource.VkUboLayout.fromReflection(rr);
    }

    private static final com.jme3.renderer.vulkan.resource.VkUboLayout LAYOUT = testLayout();

    /**
     * 一条满足全部谓词的 draw。{@code sharedKey}/{@code sharedMeshGpu} 是 run 内所有 draw
     * 共用的身份对象（模拟 StaticVariant 缓存的 interning）。
     */
    private static DrawCmd eligible(VkPipelineKey sharedKey, VkMeshGpu sharedMeshGpu) {
        DrawCmd dc = DrawCmd.acquire();
        RenderState rs = new RenderState();
        rs.setDepthTest(true);
        rs.setDepthWrite(true);
        rs.setBlendMode(RenderState.BlendMode.Off);
        dc.renderState = rs;
        // isRenderable() 要求 mesh != null（与 pipelineKey/shaderStages 并列）。
        dc.mesh = new Mesh();
        dc.pipelineKey = sharedKey;
        dc.meshGpu = sharedMeshGpu;
        dc.uboLayout = LAYOUT;
        dc.uboUsedFloats = LAYOUT.sliceSize / 4;
        // m_MatParam@float 0；g_WorldMatrix@float 16..20（列 0）——per-object，允许各 draw 不同。
        dc.uboData[0] = 1f;
        dc.uboData[16] = 2f;
        dc.shaderStages = new ShaderStageSet("vert", null, null, null, "frag", 1, 0, 0, 0, 2);
        dc.materialBatchKey = new MaterialBatchKey(new long[]{7L}, new long[]{7L}, null);
        return dc;
    }

    private static VkPipelineKey freshKey() {
        RenderState rs = new RenderState();
        rs.setDepthTest(true);
        rs.setDepthWrite(true);
        rs.setBlendMode(RenderState.BlendMode.Off);
        return VkPipelineKey.fromHashes(0, 0, rs, null, null, Mesh.Mode.Triangles,
                0L, 0L, new int[0], new int[0], false);
    }

    private static List<DrawCmd> list(DrawCmd... draws) {
        return new ArrayList<>(List.of(draws));
    }

    @Test
    void fullyEligibleDrawIsACandidate() {
        assertTrue(AutoInstanceMergeRule.isMergeCandidate(eligible(freshKey(), new VkMeshGpu())));
    }

    // ---- C9：VkUboLayout 区段描述符（新字段，与谓词 6 的名单同源）----

    // ---- 谓词 10b（远端审阅修正）：硬件实例化 draw（instanceCount>1）必须拒 ----

    @Test
    void hardwareInstancedDrawIsRejected() {
        // 合并把 M 条各 instanceCount=M 的 draw 塌成 N 实例 ⇒ 实例数语义直接错
        // （DrawExecutor 按 Math.max(1, dc.instanceCount) 发 draw）。谓词 10 只查
        // instanceData，不覆盖 “instanceCount>1 但无 instanceData” 的形态。
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.instanceCount = 2;
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc),
                "instanceCount != 1 must never be a merge anchor or member");
        // 正对照：instanceCount 回到 1 即恢复候选。
        dc.instanceCount = 1;
        assertTrue(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- pad 豁免（C10 块尾 pad 不参与谓词 6；C12 的合并布局里它是常驻字段）----

    @Test
    void ssboPadContentDoesNotBreakTheRun() {
        // 合成一个「m_MatParam@0 + _vkInstPad@4..19」的布局（模拟 C10 变体并表后的
        // union layout）：只有 pad 区不同的两条 draw 必须仍可续块——pad 不被任何
        // shader 代码读，把合并窗口绑在它的字节值上是无意义的脆弱耦合。
        com.jme3.renderer.vulkan.resource.VkUboLayout padLayout =
                com.jme3.renderer.vulkan.resource.VkUboLayout.fromFields(
                        new com.jme3.renderer.vulkan.resource.VkUboLayout.UboField[]{
                                new com.jme3.renderer.vulkan.resource.VkUboLayout.UboField(
                                        "m_MatParam", 0, 0, 0, 4),
                                new com.jme3.renderer.vulkan.resource.VkUboLayout.UboField(
                                        com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer
                                                .INSTANCE_SSBO_PAD_NAME, 0, 0, 4, 16),
                        }, 256);
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        List<DrawCmd> draws = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            DrawCmd d = DrawCmd.acquire();
            RenderState rs = new RenderState();
            rs.setDepthTest(true);
            rs.setDepthWrite(true);
            rs.setBlendMode(RenderState.BlendMode.Off);
            d.renderState = rs;
            d.mesh = new Mesh();
            d.pipelineKey = shared;
            d.meshGpu = mesh;
            d.uboLayout = padLayout;
            d.uboUsedFloats = padLayout.sliceSize / 4;
            d.shaderStages = new ShaderStageSet("vert", null, null, null, "frag", 1, 0, 0, 0, 2);
            d.materialBatchKey = new MaterialBatchKey(new long[]{7L}, new long[]{7L}, null);
            d.uboData[0] = 1f; // 材质级成员三条一致
            d.uboData[1] = 1000f + i; // 正对照面：pad 覆盖区（float 1..5）三条互异
            draws.add(d);
        }
        // 若 pad 参与谓词 6 比较，run 会在第二条断链（长度 1 ⇒ NO_RUN）；豁免后才成立。
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertTrue(run != AutoInstanceMergeRule.NO_RUN,
                "pad-only differences must not break the merge run");
        assertEquals(3, (int) run);
        // 反向对照：材质级成员（float 0）不同仍必须断链。
        draws.get(1).uboData[0] = 2f;
        assertEquals(AutoInstanceMergeRule.NO_RUN,
                AutoInstanceMergeRule.findMergeRun(draws, 0,
                        AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES));
    }

    @Test
    void uboSegmentsClassifyPerObjectFrameAndMaterial() {
        // LAYOUT 反射自 m_MatParam（材质级）+ g_WorldMatrix（per-object）两块成员；
        // fieldSegments 必须与 fields 逐位并行。
        assertEquals(LAYOUT.fields.length, LAYOUT.fieldSegments.length);
        assertEquals(VkUboLayout.SEGMENT_MATERIAL, LAYOUT.fieldSegments[0], "m_MatParam");
        assertEquals(VkUboLayout.SEGMENT_PER_OBJECT, LAYOUT.fieldSegments[1], "g_WorldMatrix");
        // 帧级：与 offResolution/offTime 快速路径同一对成员。
        assertEquals(VkUboLayout.SEGMENT_FRAME, VkUboLayout.segmentOfName("g_Resolution"));
        assertEquals(VkUboLayout.SEGMENT_FRAME, VkUboLayout.segmentOfName("g_Time"));
        // 未知成员保守落材质级（合并谓词把它当必须逐字节相同的区段）；null 安全同理。
        assertEquals(VkUboLayout.SEGMENT_MATERIAL, VkUboLayout.segmentOfName("m_Color"));
        assertEquals(VkUboLayout.SEGMENT_MATERIAL, VkUboLayout.segmentOfName(null));
        // 同源守卫（AGENTS「避免两处漂移」）：区段与 PER_OBJECT_UNIFORMS 名单逐字段一致，
        // 谓词 6 从名单迁到区段表时判定不变。
        for (int i = 0; i < LAYOUT.fields.length; i++) {
            boolean perObject = com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer
                    .PER_OBJECT_UNIFORMS.contains(LAYOUT.fields[i].name);
            assertEquals(perObject, LAYOUT.fieldSegments[i] == VkUboLayout.SEGMENT_PER_OBJECT,
                    "segment must agree with the PER_OBJECT_UNIFORMS list for " + LAYOUT.fields[i].name);
        }
    }

    // ---- 谓词 1：不透明（depthTest + depthWrite + blend Off）----

    @Test
    void blendedDrawIsRejected() {
        // 谓词 1 读 pipelineKey（真实执行里 blend 变化 ⇒ 另一个 StaticVariant ⇒ 另一个 key）。
        RenderState rs = new RenderState();
        rs.setDepthTest(true);
        rs.setDepthWrite(true);
        rs.setBlendMode(RenderState.BlendMode.Alpha);
        DrawCmd dc = eligible(VkPipelineKey.fromHashes(0, 0, rs, null, null, Mesh.Mode.Triangles,
                0L, 0L, new int[0], new int[0], false), new VkMeshGpu());
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    @Test
    void depthWriteOffDrawIsRejected() {
        RenderState rs = new RenderState();
        rs.setDepthTest(true);
        rs.setDepthWrite(false);
        rs.setBlendMode(RenderState.BlendMode.Off);
        DrawCmd dc = eligible(VkPipelineKey.fromHashes(0, 0, rs, null, null, Mesh.Mode.Triangles,
                0L, 0L, new int[0], new int[0], false), new VkMeshGpu());
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 2：depthCompareOp ∈ {Less, LessOrEqual}（null 按默认 LessOrEqual）----

    @Test
    void equalDepthCompareIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.renderState.setDepthFunc(RenderState.TestFunction.Equal);
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    @Test
    void greaterDepthCompareIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.renderState.setDepthFunc(RenderState.TestFunction.Greater);
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 5：同 VkMeshGpu 身份的前提（必须有已解析 mesh）----

    @Test
    void unresolvedMeshIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.meshGpu = null;
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 6：材质级区段可比（需要 UBO 布局来区分 per-object 成员）----

    @Test
    void missingUboLayoutIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.uboLayout = null;
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 8：无应用级 ubos/ssbos/images ----

    @Test
    void appBoundImageIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.images[0] = new com.jme3.texture.TextureImage(
                new com.jme3.texture.Texture2D(4, 4, com.jme3.texture.Image.Format.RGBA8));
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 9：无 TCS/TES/GS stage ----

    @Test
    void tessellationPipelineIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.shaderStages = new ShaderStageSet("vert", "tesc", "tese", null, "frag", 1, 2, 3, 0, 4);
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    @Test
    void geometryPipelineIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.shaderStages = new ShaderStageSet("vert", null, null, "geom", "frag", 1, 0, 0, 5, 6);
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 10：mesh 未自带 InstanceData ----

    @Test
    void selfInstancedMeshIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.instanceData = new com.jme3.scene.VertexBuffer[]{
                new com.jme3.scene.VertexBuffer(com.jme3.scene.VertexBuffer.Type.InstanceData)};
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 11：无 POINT_SPRITE ----

    @Test
    void pointSpriteMaterialIsRejected() {
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.vertDefines = "#define POINT_SPRITE 1\n";
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 谓词 13（C8 补录，C9 定稿 = 同 profileTaskId，C11 落码）----

    @Test
    void sameProfileTaskIdKeepsTheRun() {
        // 同一个 task 区间内的同型 draw 必须仍可合并（塌成一条后 begin/end 时间戳仍包住
        // 该 task 的全部工作）。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd a = eligible(shared, mesh);
        a.profileTaskId = 5;
        DrawCmd b = eligible(shared, mesh);
        b.profileTaskId = 5;
        DrawCmd c = eligible(shared, mesh);
        c.profileTaskId = 5;
        long run = AutoInstanceMergeRule.findMergeRun(list(a, b, c), 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertTrue(run != AutoInstanceMergeRule.NO_RUN, "same task id must still merge");
        assertEquals(3, (int) run);
    }

    @Test
    void differentProfileTaskIdBreaksTheRun() {
        // 两个 task 交界处的同型 draw 不得一起合并：否则后一 task 的时间戳区间静默失真
        // （VulkanPerStepGpuTimerTest 的“同值”断言拦不住塌缩）。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.profileTaskId = 7; // 另一 task 插在中间
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(3, (int) run, "run stops exactly at the task boundary");
        // 正对照（断链重算）：跳过断链者后，尾 3 条重新成段。
        assertEquals(AutoInstanceMergeRule.NO_RUN,
                AutoInstanceMergeRule.findMergeRun(draws, 3,
                        AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES));
        long second = AutoInstanceMergeRule.findMergeRun(draws, 4,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(7, (int) second, "post-boundary run restarts");
    }

    // ---- 谓词 12 溢出边界：第 33 个 sampler（C7 binder 修复的同型风险）----

    @Test
    void samplerSetAtCapacityIsRejected() {
        // customImage{Slots,Textures} 宽 32；到顶意味着 bindMaterialSamplers 可能已截断
        // （第 33+ 个 sampler 不进 materialBatchKey）。宁可少合并也不冒串材质的险。
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.customImageCount = dc.customImageTextures.length; // 32 = 容量
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc),
                "capacity-reached sampler sets must not merge (33rd sampler is invisible to the key)");
        dc.customImageCount = dc.customImageTextures.length - 1; // 31 < 容量：正对照
        assertTrue(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    // ---- 候选 14 定案：用户 VS 引用 gl_InstanceIndex/gl_BaseInstance ⇒ 拒绝；注入形态豁免 ----

    @Test
    void userInstanceBuiltinReferenceIsRejectedButInjectionIsExempt() {
        // 正对照先行（AGENTS 负断言纪律）：无引用 ⇒ 放行。
        ShaderStageSet clean = new ShaderStageSet("void main() { gl_Position = vec4(1.0); }",
                null, null, null, "void main() {}", 1, 0, 0, 0, 2);
        assertFalse(clean.usesInstanceBuiltin);

        ShaderStageSet userVs = new ShaderStageSet(
                "void main() { gl_Position.xy += vec2(gl_InstanceIndex) * 0.1; }",
                null, null, null, "void main() {}", 1, 0, 0, 0, 2);
        assertTrue(userVs.usesInstanceBuiltin);

        ShaderStageSet baseVs = new ShaderStageSet(
                "void main() { gl_Position.x += float(gl_BaseInstance); }",
                null, null, null, "void main() {}", 1, 0, 0, 0, 2);
        assertTrue(baseVs.usesInstanceBuiltin);

        // 拼写防御：OpenGL 时代的 gl_InstanceID（canonical 路径理论上已转名，但不赌前端）。
        ShaderStageSet legacyVs = new ShaderStageSet(
                "void main() { gl_Position.x += float(gl_InstanceID); }",
                null, null, null, "void main() {}", 1, 0, 0, 0, 2);
        assertTrue(legacyVs.usesInstanceBuiltin, "legacy gl_InstanceID spelling must also be caught");

        // C10 注入的两行是合法出现（本变体自己写的），必须豁免。
        ShaderStageSet injected = new ShaderStageSet(
                "#define VkInstIdx gl_InstanceIndex\n"
                        + "void main()\n{\n    vkInstanceIndex = int(gl_InstanceIndex);\n"
                        + "    gl_Position = vec4(1.0);\n}",
                null, null, null, "void main() {}", 1, 0, 0, 0, 2);
        assertFalse(injected.usesInstanceBuiltin,
                "the two injected forms must be exempt from the builtin scan");

        // 规则消费该标志：带用户引用的 draw 不是候选。
        DrawCmd dc = eligible(freshKey(), new VkMeshGpu());
        dc.shaderStages = userVs;
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(dc));
    }

    @Test
    void pointSpriteDefineMatchingKeepsWordBoundaries() {
        // 替换正则的手写扫描的三处风险点（C8 四轮评审问题 2）：前缀锚定、后缀词边界、
        // 多 define 串的循环推进。前两个若失守会把无关 define 误判成 POINT_SPRITE（漏合并），
        // 后者若失守会漏掉真 POINT_SPRITE（错合并，比漏更危险）。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();

        DrawCmd prefix = eligible(shared, mesh);
        prefix.vertDefines = "#define MY_POINT_SPRITE 1\n";
        assertTrue(AutoInstanceMergeRule.isMergeCandidate(prefix),
                "name must be anchored right after '#define '");

        DrawCmd suffix = eligible(shared, mesh);
        suffix.vertDefines = "#define POINT_SPRITE2 1\n";
        assertTrue(AutoInstanceMergeRule.isMergeCandidate(suffix),
                "word boundary after the name: POINT_SPRITE2 must not match");

        DrawCmd later = eligible(shared, mesh);
        later.vertDefines = "#define A 1\n#define POINT_SPRITE 1\n";
        assertFalse(AutoInstanceMergeRule.isMergeCandidate(later),
                "scan must advance past earlier defines to find the match");
    }

    // ---- findMergeRun：谓词 3/4/7 的逐条相等性 + run 长度条件（谓词 12）----
    // 所有 draw 共用一个 key/meshGpu 实例，隔离出每条用例真正要测的那条谓词。

    @Test
    void fourIdenticalDrawsFormOneRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertTrue(run != AutoInstanceMergeRule.NO_RUN);
        assertEquals(0, (int) (run >>> 32));
        assertEquals(4, (int) run);
    }

    @Test
    void twoDrawsDoNotReachMinGroupSize() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run, "run < minGroupSize must not merge");
    }

    @Test
    void differentPipelineKeyIdentityBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        // 不同的 shader 哈希 ⇒ 另一个 VkPipelineKey 对象（谓词 3 是身份相等）。
        other.pipelineKey = VkPipelineKey.fromHashes(1, 0, other.renderState, null, null,
                Mesh.Mode.Triangles, 0L, 0L, new int[0], new int[0], false);
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh),
                other, eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run, "run broken at index 2 has length 2 < minGroupSize");
    }

    @Test
    void differentMaterialBatchKeyBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.materialBatchKey = new MaterialBatchKey(new long[]{8L}, new long[]{8L}, null);
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void differentMeshGpuIdentityBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.meshGpu = new VkMeshGpu(); // 同布局不同对象：身份谓词下不可合并（spike Q4 决策）
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void differentMaterialUboContentBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.uboData[0] = 99f; // m_MatParam（材质级成员）不同 ⇒ 谓词 6 失败
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void perObjectMatrixDifferenceDoesNotBreakTheRun() {
        // g_WorldMatrix（float 16..20）是 per-object 成员：同一 run 内各 draw 的世界矩阵
        // 必然不同，这正是实例数组要携带的数据——谓词 6 必须跳过它。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.uboData[16] = 42f;
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertTrue(run != AutoInstanceMergeRule.NO_RUN, "per-object members must not break the merge run");
        assertEquals(4, (int) run);
    }

    @Test
    void differentViewportBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.vpW = 640; // 谓词 7：viewport 不同
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void differentPolygonOffsetBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.renderState.setPolyOffset(1f, 1f); // 谓词 7：polygonOffset 不同（setPolyOffset 自动启用）
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void differentWireframeBreaksTheRun() {
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd other = eligible(shared, mesh);
        other.renderState.setWireframe(true); // 谓词 7：wireframe 不同
        List<DrawCmd> draws = list(eligible(shared, mesh), other,
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(AutoInstanceMergeRule.NO_RUN, run);
    }

    @Test
    void maxInstancesSplitsChunksInsteadOfRejectingWholeRun() {
        // §8.4 第 12 条 = 按 cap 切块：cap=3 时 4 条同型的第一块是 [0,3)。
        // 旧实现 "<=" 守卫会整段返回 NO_RUN（指标反向，C8 四轮评审问题 1——旧用例把它固化成了期望）。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh));
        long run = AutoInstanceMergeRule.findMergeRun(draws, 0, 3);
        assertEquals(0L, run >>> 32, "first chunk starts at 0");
        assertEquals(3, (int) run, "chunk is capped at exactly maxInstances");
    }

    @Test
    void fragmentedSequenceRebuildsRunsAfterTheBreak() {
        // C8 结项前置 c（rts 模式实现当天补）：插 1 条不合格 draw ⇒ run 在该点断开、
        // 断点之后重新成段。这是碎片化读数（K=7 GPU 轮）背后的计数环语义——调用方
        // （DrawQueue.precomputeAndSort）在 NO_RUN 处 pos++ 跳过断链者，必须能重新起算，
        // 否则「碎片化 share == 乐观 share」只是重扫假象。
        // 3 条同型 + 1 条 candidate-but-unmatched（同布局换 batchKey ⇒ 谓词 4 断链）+ 3 条同型。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd breaker = eligible(shared, mesh);
        breaker.materialBatchKey = new MaterialBatchKey(new long[]{99L}, new long[]{99L}, null);
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                breaker,
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh));
        long first = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(0L, first >>> 32);
        assertEquals(3, (int) first, "run must stop exactly at the breaker");
        assertEquals(AutoInstanceMergeRule.NO_RUN,
                AutoInstanceMergeRule.findMergeRun(draws, (int) first,
                        AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES),
                "the breaker alone is an anchor-less start (run of 1)");
        long second = AutoInstanceMergeRule.findMergeRun(draws, (int) first + 1,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(4L, second >>> 32, "scan restarts after the breaker");
        assertEquals(7, (int) second, "the tail segment merges as its own run");
    }

    @Test
    void fragmentKnobShapeFourThenBadThenThree() {
        // 同上的 4+1+3 变体（K 大于/小于 minGroupSize 的边界形状）：断链者本身不是候选
        // （meshGpu 未解析 ⇒ isMergeCandidate=false），验证调用方 pos++ 路径同样能重算。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd breaker = eligible(shared, mesh);
        breaker.meshGpu = null;
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh),
                breaker,
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh));
        long first = AutoInstanceMergeRule.findMergeRun(draws, 0,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(4, (int) first);
        assertEquals(AutoInstanceMergeRule.NO_RUN,
                AutoInstanceMergeRule.findMergeRun(draws, (int) first,
                        AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES));
        long second = AutoInstanceMergeRule.findMergeRun(draws, (int) first + 1,
                AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
        assertEquals(5L, second >>> 32);
        assertEquals(8, (int) second);
    }

    /** 模拟 DrawQueue.precomputeAndSort 的计数环（pos=end / pos++），钉住整轮扫描的读数值。 */
    private static long[] scanRuns(List<DrawCmd> draws) {
        int runs = 0;
        int eligible = 0;
        int pos = 0;
        while (pos < draws.size()) {
            long run = AutoInstanceMergeRule.findMergeRun(draws, pos,
                    AutoInstanceMergeRule.DEFAULT_MAX_INSTANCES);
            if (run != AutoInstanceMergeRule.NO_RUN) {
                runs++;
                int end = (int) run;
                eligible += end - pos;
                pos = end;
            } else {
                pos++;
            }
        }
        return new long[]{runs, eligible};
    }

    @Test
    void fullScanOnFragmentedListCountsTwoRunsSixDraws() {
        // K=7 GPU 轮的 CPU 同构：断链装饰不吞掉任何一段同型 run——扫描 7 条里插 1 不合格，
        // 两段仍各自成立（60% share 的分子来源）。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        DrawCmd deco = eligible(shared, mesh);
        deco.meshGpu = new VkMeshGpu(); // 谓词 5 断链 = rts 模式插入的 unique-mesh 装饰
        List<DrawCmd> draws = list(
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh),
                deco,
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh));
        long[] r = scanRuns(draws);
        assertEquals(2, r[0], "two runs: 7 + 8 around the decoration");
        assertEquals(15, r[1], "all 15 archetype draws stay eligible (K=7 > minGroupSize)");
    }

    @Test
    void capContinuationCoversTheWholeUniformSequence() {
        // 7 条同型、cap=3 ⇒ [0,3) + [3,6)，尾 1 条 < minGroupSize 不合格。
        // 钉住调用方（DrawQueue）pos=end 续块推进的 O(N) 全覆盖性质。
        VkPipelineKey shared = freshKey();
        VkMeshGpu mesh = new VkMeshGpu();
        List<DrawCmd> draws = list(eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh), eligible(shared, mesh), eligible(shared, mesh),
                eligible(shared, mesh));
        long first = AutoInstanceMergeRule.findMergeRun(draws, 0, 3);
        assertEquals(3, (int) first);
        long second = AutoInstanceMergeRule.findMergeRun(draws, (int) first, 3);
        assertEquals(3L, second >>> 32, "second chunk continues at the block end");
        assertEquals(6, (int) second);
        assertEquals(AutoInstanceMergeRule.NO_RUN,
                AutoInstanceMergeRule.findMergeRun(draws, (int) second, 3),
                "tail of 1 is below minGroupSize");
    }
}
