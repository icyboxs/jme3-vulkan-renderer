package com.jme3.renderer.vulkan;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.renderer.vulkan.shader.GlslToSpirv;
import com.jme3.renderer.vulkan.shader.VulkanShaderAdapter;
import com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer;
import com.jme3.shader.plugins.GLSLLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_GEOMETRY_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * CPU-only 回归测试：验证标准 jME3 材质着色器能走通
 * “OpenGL 语义编译 → SPIRV-Cross → 规范化改写 → Vulkan 语义编译” 全链路。
 *
 * <p>不需要 Vulkan 设备；shaderc / SPIRV-Cross 都是纯 CPU 库。</p>
 */
class ShaderPipelineTest {

    private static AssetManager assets;

    @BeforeAll
    static void setUp() {
        assets = new DesktopAssetManager(true);
        assets.registerLocator("/", ClasspathLocator.class);
        assets.registerLoader(GLSLLoader.class, "vert", "frag", "tsctrl", "tseval", "geom", "glsllib");
    }

    @Test
    void unshadedMaterialBecomesValidVulkanShader() {
        String defines = "#define HAS_COLORMAP 1\n"
                + "#define HAS_LIGHTMAP 1\n"
                + "#define HAS_VERTEXCOLOR 1\n"
                + "#define HAS_COLOR 1\n"
                + "#define DISCARD_ALPHA 1\n"
                + "#define NUM_BONES 4\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Misc/Unshaded.vert"),
                defines + load("Common/MatDefs/Misc/Unshaded.frag"));

        assertNotNull(result, "Unshaded should not be detected as a native Vulkan shader");
        assertTrue(result.uboMembers.contains("mat4 g_WorldViewProjectionMatrix")
                        || result.pushConstantMembers.contains("mat4 g_WorldViewProjectionMatrix"),
                "WVP must be in the UBO or the per-object push constant block, got ubo="
                        + result.uboMembers + " pc=" + result.pushConstantMembers);
        assertTrue(result.uboMembers.contains("mat4 m_BoneMatrices[4]"),
                "UBO must keep the bone matrix array, got " + result.uboMembers);
        assertTrue(result.samplers.contains("m_ColorMap"), "missing ColorMap sampler: " + result.samplers);
        assertTrue(result.samplers.contains("m_LightMap"), "missing LightMap sampler: " + result.samplers);
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void lightingMaterialBecomesValidVulkanShader() {
        String defines = "#define DIFFUSEMAP 1\n"
                + "#define NORMALMAP 1\n"
                + "#define SPECULARMAP 1\n"
                + "#define DISCARD_ALPHA 1\n"
                + "#define NB_LIGHTS 4\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Light/Lighting.vert"),
                defines + load("Common/MatDefs/Light/Lighting.frag"));

        assertNotNull(result);
        assertTrue(result.uboMembers.contains("vec4 g_LightColor"),
                "UBO must contain the per-light color, got " + result.uboMembers);
        assertTrue(result.uboMembers.contains("float m_Shininess"),
                "UBO must contain material parameters, got " + result.uboMembers);
        assertTrue(result.samplers.contains("m_DiffuseMap"));
        assertTrue(result.samplers.contains("m_NormalMap"));
        assertTrue(result.samplers.contains("m_SpecularMap"));
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void singlePassLightingSharesUniformBlockAcrossStages() {
        String defines = "#define NB_LIGHTS 4\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Light/SPLighting.vert"),
                defines + load("Common/MatDefs/Light/SPLighting.frag"));

        assertNotNull(result);
        // g_LightData 只在片元着色器声明，但仍必须进入两个 stage 共用的 UBO。
        assertTrue(result.uboMembers.contains("vec4 g_LightData[4]"),
                "UBO must contain the light data array, got " + result.uboMembers);
        assertTrue(result.vertGlsl.contains("vec4 g_LightData[4]"),
                "vertex stage must declare the shared block member as well");
        assertTrue(result.fragGlsl.contains("vec4 g_LightData[4];"),
                "fragment stage must declare the array member");
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void unshadedWithEveryDefineStillAdapts() {
        String defines = "#define HAS_COLORMAP 1\n"
                + "#define HAS_LIGHTMAP 1\n"
                + "#define SEPARATE_TEXCOORD 1\n"
                + "#define HAS_VERTEXCOLOR 1\n"
                + "#define HAS_POINTSIZE 1\n"
                + "#define HAS_COLOR 1\n"
                + "#define DISCARD_ALPHA 1\n"
                + "#define NUM_BONES 4\n"
                + "#define NUM_MORPH_TARGETS 2\n"
                + "#define NUM_TARGETS_BUFFERS 2\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Misc/Unshaded.vert"),
                defines + load("Common/MatDefs/Misc/Unshaded.frag"));

        assertNotNull(result);
        assertTrue(result.uboMembers.contains("float m_PointSize"), result.uboMembers.toString());
        assertTrue(result.uboMembers.contains("float m_MorphWeights[2]"), result.uboMembers.toString());
        assertTrue(result.samplers.contains("m_ColorMap"));
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void tessellationMaterialBecomesValidVulkanStages() {
        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                load("TestJ3md/Tess/SimpleTess.vert"),
                load("TestJ3md/Tess/SimpleTess.tsctrl"),
                load("TestJ3md/Tess/SimpleTess.tseval"),
                null,
                load("TestJ3md/Tess/SimpleTess.frag"));

        assertNotNull(result);
        assertTrue(result.tescGlsl.contains("layout(vertices = 4) out"),
                "TESC execution mode must survive normalization:\n" + result.tescGlsl);
        assertTrue(result.teseGlsl.contains("gl_TessCoord"),
                "TESE must keep gl_TessCoord:\n" + result.teseGlsl);
        assertTrue(result.uboMembers.contains("mat4 g_WorldViewProjectionMatrix")
                        || result.pushConstantMembers.contains("mat4 g_WorldViewProjectionMatrix"),
                "TESE WVP must be in the shared UBO or push-constant block: ubo="
                        + result.uboMembers + " pc=" + result.pushConstantMembers);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.tescGlsl, VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.teseGlsl, VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void geometryMaterialBecomesValidVulkanStages() {
        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                load("TestJ3md/Geom/SimpleGeom.vert"),
                null, null,
                load("TestJ3md/Geom/SimpleGeom.geom"),
                load("TestJ3md/Geom/SimpleGeom.frag"));

        assertNotNull(result);
        assertTrue(result.geomGlsl.contains("EmitVertex"),
                "geometry shader body must survive normalization:\n" + result.geomGlsl);
        assertTrue(result.geomGlsl.contains("max_vertices"),
                "geometry output layout must survive normalization:\n" + result.geomGlsl);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.geomGlsl, VK_SHADER_STAGE_GEOMETRY_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void fiveStagePipelineBecomesValidVulkanStages() {
        String vert = "#version 450\n"
                + "layout(location = 0) in vec3 inPosition;\n"
                + "out vec3 vNormal;\n"
                + "void main() {\n"
                + "  vNormal = vec3(0.0, 0.0, 1.0);\n"
                + "  gl_Position = vec4(inPosition, 1.0);\n"
                + "}\n";
        String tesc = "#version 450\n"
                + "layout(vertices = 3) out;\n"
                + "in vec3 vNormal[];\n"
                + "out vec3 vNormalOut[];\n"
                + "void main() {\n"
                + "  gl_TessLevelOuter[0] = 1.0;\n"
                + "  gl_TessLevelOuter[1] = 1.0;\n"
                + "  gl_TessLevelOuter[2] = 1.0;\n"
                + "  gl_TessLevelInner[0] = 1.0;\n"
                + "  vNormalOut[gl_InvocationID] = vNormal[gl_InvocationID];\n"
                + "  gl_out[gl_InvocationID].gl_Position = gl_in[gl_InvocationID].gl_Position;\n"
                + "}\n";
        String tese = "#version 450\n"
                + "layout(triangles, equal_spacing, ccw) in;\n"
                + "in vec3 vNormalOut[];\n"
                + "out vec3 vNormalTese;\n"
                + "void main() {\n"
                + "  vNormalTese = vNormalOut[0];\n"
                + "  gl_Position = gl_in[0].gl_Position;\n"
                + "}\n";
        String geom = "#version 450\n"
                + "layout(triangles) in;\n"
                + "layout(triangle_strip, max_vertices = 3) out;\n"
                + "in vec3 vNormalTese[];\n"
                + "out vec3 vNormalGeom;\n"
                + "void main() {\n"
                + "  for (int i = 0; i < 3; i++) {\n"
                + "    vNormalGeom = vNormalTese[i];\n"
                + "    gl_Position = gl_in[i].gl_Position;\n"
                + "    EmitVertex();\n"
                + "  }\n"
                + "  EndPrimitive();\n"
                + "}\n";
        String frag = "#version 450\n"
                + "in vec3 vNormalGeom;\n"
                + "layout(location = 0) out vec4 fragColor;\n"
                + "void main() { fragColor = vec4(vNormalGeom, 1.0); }\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(vert, tesc, tese, geom, frag);
        assertNotNull(result);
        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.tescGlsl, VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.teseGlsl, VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.geomGlsl, VK_SHADER_STAGE_GEOMETRY_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);
    }

    @Test
    void fiveStageMaterialResourcesCompile() {
        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                load("TestJ3md/TessGeom/FiveStage.vert"),
                load("TestJ3md/TessGeom/FiveStage.tsctrl"),
                load("TestJ3md/TessGeom/FiveStage.tseval"),
                load("TestJ3md/TessGeom/FiveStage.geom"),
                load("TestJ3md/TessGeom/FiveStage.frag"));
        assertNotNull(result);
        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.tescGlsl, VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.teseGlsl, VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.geomGlsl, VK_SHADER_STAGE_GEOMETRY_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void nativeVulkanMaterialIsSkipped() {
        // 手写 Vulkan shader（自带 layout(set=...)）不经过适配流水线，保持快路径。
        // 这里内联最小样例，避免依赖任何随包发布的 VK* 材质资源。
        String vkFrag = "#version 450\n"
                + "layout(set = 0, binding = 0) uniform UBO { vec4 m_Color; };\n"
                + "layout(set = 1, binding = 0) uniform sampler2D m_Map;\n"
                + "layout(location = 0) in vec2 tc;\n"
                + "layout(location = 0) out vec4 outColor;\n"
                + "void main() {\n"
                + "    outColor = texture(m_Map, tc) * m_Color;\n"
                + "}\n";
        assertNull(VulkanShaderAdapter.adapt(null, vkFrag),
                "hand-written Vulkan shaders must keep the fast path");
    }

    // ===== C8 spike 问题 2：gl_InstanceIndex → FS 通道可行性（CPU-only，真实 shaderc）=====
    // 断言刻意落在 compileVulkan——最终 Vulkan 1.2 / SPIR-V 1.4 target 编译。SPIR-V 规格的
    // BuiltIn→execution model 允许集里 InstanceIndex 只有 Vertex/TessControl/TessEval/Geometry，
    // Fragment 不在内；若这里编译通过说明 glslang 放宽了校验，Layer 3 的通道选择要重估。

    @Test
    void instanceIndexIsRejectedInFragmentStage() {
        String frag = "void main() {\n"
                + "    float i = float(gl_InstanceIndex);\n"
                + "}\n";
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> GlslToSpirv.compileVulkan(frag, VK_SHADER_STAGE_FRAGMENT_BIT),
                "gl_InstanceIndex must be rejected in the fragment stage per the SPIR-V "
                        + "execution-model table — if this starts passing, re-evaluate Layer 3");
    }

    @Test
    void flatInstanceVaryingFromVertexIsTheWorkingChannel() {
        // 对照通道：VS 读 gl_InstanceIndex（合法）→ flat out int → FS 读 varying。
        // 这是 spike 预期结论「必须 VS 出 flat out int」的编译证据。
        // Vulkan target 编译 autoMapLocations=false：所有用户 I/O 必须显式 location
        // （适配流水线里这正是 normalizer 按名字重编号负责的）。
        String vert = "layout(location = 0) in vec3 aPos;\n"
                + "flat layout(location = 1) out int vInstanceId;\n"
                + "void main() {\n"
                + "    vInstanceId = gl_InstanceIndex;\n"
                + "    gl_Position = vec4(aPos, 1.0);\n"
                + "}\n";
        String frag = "flat layout(location = 1) in int vInstanceId;\n"
                + "layout(location = 0) out vec4 oColor;\n"
                + "void main() {\n"
                + "    oColor = vec4(float(vInstanceId), 0.0, 0.0, 1.0);\n"
                + "}\n";
        assertNotNull(GlslToSpirv.compileVulkan(vert, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(frag, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void fragmentPrimitiveIdTakesGeometryCapabilityShortcutDiesOnValueSemantics() {
        // 附录 2-A-2 本地自证（含一次判据翻转，如实记录）。省 flat varying 的捷径设想：
        // FS 读 gl_PrimitiveID ÷ 每实例三角形数 反推实例号。两层死因的复核结果：
        // ② 校验语义——**不成立（被本用例实测翻转）**：glslang 接受 FS 读 gl_PrimitiveID
        //    并**自动补 OpCapability Geometry(2)**（实测 capability 集 = {Shader, Geometry}），
        //    满足 VUID-PrimitiveId-Fragment-04333 ⇒ 验证层不会拒这个模块。
        // ① 值语义——**唯一剩余判据（引用级）**：docs.vulkan.org PrimitiveId refpage
        //    （2026-11-29 渲染页原文可查；Vulkan-Docs GitHub 源未独立核到，标未核实）称
        //    PrimitiveId「reset to zero between each instance drawn」⇒ FS 拿到的是本实例内
        //    三角形号，实例号不在其中，捷径依旧不可用。
        // 本用例钉住 ②（可证部分）：capability 集恰为 {Shader, Geometry}。①的引用若被推翻，
        // flat varying 设计要先过 GPU 语义复核才可重议。教训：上一版断言「caps 为空」来自
        // 把 Shader 操作数值 1 误当 OpCapability opcode 的坏扫描器（恒空=空断言）——
        // 负断言必须配正对照，见 capabilityScannerHasPositiveControls。
        // 注意区分：C9 已把同文件的 storageBufferBlocksAreNotYetReflected 翻转为
        // std140StorageBufferMembersEqualThePinnedUniformTable（反射缺口→等式断言）；
        // 本用例是 glslang 行为**钉针**，反射扩展不该动它——
        // 别一次「顺手修红」把对的断言也改掉。
        String frag = "layout(location = 0) out vec4 oColor;\n"
                + "void main() {\n"
                + "    oColor = vec4(float(gl_PrimitiveID), 0.0, 0.0, 1.0);\n"
                + "}\n";
        java.nio.ByteBuffer spv = GlslToSpirv.compileVulkan(frag, VK_SHADER_STAGE_FRAGMENT_BIT);
        assertNotNull(spv);
        assertEquals(java.util.List.of("Shader", "Geometry"), capabilityNames(spv),
                "glslang auto-adds Geometry for FS gl_PrimitiveID; if this changes, re-audit"
                        + " the flat-varying channel (per-instance value reset"
                        + " is the only remaining blocker)");
    }

    @Test
    void capabilityScannerHasPositiveControls() {
        // 「证明不存在」的断言必须配正对照（附录 2 教训：坏扫描器 + 负断言 = 永真空断言）。
        // TCS 必须扫出 Tessellation(3)、GS 必须扫出 Geometry(2)——证明扫描器不是瞎的。
        String tcs = "layout(vertices = 3) out;\n"
                + "void main() {\n"
                + "    gl_TessLevelOuter[0] = 1.0; gl_TessLevelOuter[1] = 1.0;\n"
                + "    gl_TessLevelOuter[2] = 1.0; gl_TessLevelOuter[3] = 0.0;\n"
                + "    gl_out[gl_InvocationID].gl_Position = gl_in[gl_InvocationID].gl_Position;\n}\n";
        assertTrue(capabilityNames(
                        GlslToSpirv.compileVulkan(tcs, VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT))
                        .contains("Tessellation"),
                "scanner must see OpCapability Tessellation in a TCS module");
        String geom = "layout(triangles) in;\nlayout(triangle_strip, max_vertices = 3) out;\n"
                + "void main() {\n"
                + "    for (int i = 0; i < 3; i++) { gl_Position = gl_in[i].gl_Position; EmitVertex(); }\n"
                + "    EndPrimitive();\n}\n";
        assertTrue(capabilityNames(
                        GlslToSpirv.compileVulkan(geom, VK_SHADER_STAGE_GEOMETRY_BIT))
                        .contains("Geometry"),
                "scanner must see OpCapability Geometry in a GS module");
    }

    /**
     * 全模块扫描 OpCapability（opcode 17，实测自 SPIR-V 头部 dump；上一版误用 1=OpUndef
     * 的编号导致永空）。枚举名对照 spirv.hpp：Matrix=0、Shader=1、Geometry=2、Tessellation=3。
     * 先自检 magic——按本类的「负断言」纪律，探针必须先证明自己是醒的再报告「看不见」。
     */
    private static java.util.List<String> capabilityNames(java.nio.ByteBuffer spv) {
        java.util.List<String> out = new java.util.ArrayList<>();
        java.nio.ByteBuffer le = spv.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int magic = le.getInt(0);
        if (magic != 0x07230203) {
            throw new IllegalStateException("not SPIR-V, magic=0x" + Integer.toHexString(magic));
        }
        int words = le.limit() / 4;
        int i = 5; // 5 字 header：magic/version/generator/bound/schema
        while (i < words) {
            int word = le.getInt(i * 4);
            int opcode = word & 0xFFFF;
            int wordCount = word >>> 16;
            if (wordCount < 1 || i + wordCount > words) {
                break;
            }
            if (opcode == 17) {
                out.add(describeCapability(le.getInt((i + 1) * 4)));
            }
            i += wordCount;
        }
        return out;
    }

    private static String describeCapability(int cap) {
        switch (cap) {
            case 0: return "Matrix";
            case 1: return "Shader";
            case 2: return "Geometry";
            case 3: return "Tessellation";
            default: return "cap" + cap;
        }
    }

    // ===== C8 spike 问题 1：SSBO 换 UBO 的「零成本」前提核查（CPU-only）=====
    // §8.1 声称 SSBO 复用同一成员集合 + 偏移表 ⇒ packUboForDraw / fromReflection 不用改。
    // 两个前提分别钉住：(a) uniform 块的反射偏移确实是 std140（uniformBlockReflectsStd140Offsets）；
    // (b) buffer 块能被同一条反射路径看见——C8 spike 时不成立（反射缺口成本项），C9 已由
    // reflectBlockMembers 补齐，翻转用例为 std140StorageBufferMembersEqualThePinnedUniformTable。

    private static String spikeBlockSource(String layoutQualifier) {
        // 每个成员都在 main() 里被引用，防止 glslang 裁剪未用成员干扰反射对比；
        // GLSL 块声明必须带实例名（} VkBlock;）。
        return layoutQualifier + " Block {\n"
                + "mat4 m;\nfloat f[2];\nvec3 v;\n} VkBlock;\n"
                + "void main() {\n"
                + "    float s = VkBlock.f[0] + VkBlock.f[1] + VkBlock.v.x;\n"
                + "    gl_Position = VkBlock.m * vec4(s, 0.0, 0.0, 1.0);\n}\n";
    }

    private static String offsetTable(com.jme3.renderer.vulkan.reflection.VkReflectionResult rr) {
        StringBuilder sb = new StringBuilder();
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember m : rr.uboMembers) {
            sb.append(m.memberName).append('@').append(m.offset).append('+').append(m.size).append(';');
        }
        return sb.toString();
    }

    @Test
    void uniformBlockReflectsStd140Offsets() {
        // 前提 (a)：union UBO（uniform 块）的反射偏移表。mat4=64B、float[2] 按 16B 步长占
        // 32B、vec3 对齐到 96——这是 §8.1「同一偏移表」的参照系。隐式 std140（uniform 块默认）
        // 与显式 layout(std140) uniform 必须反射出同一张表，三点共线：
        // implicit == explicit == (C9 落地后的) buffer——届时翻转用例退化为纯等式替换。
        var reflector = new com.jme3.renderer.vulkan.reflection.SpirvReflector();
        String expected = "m@0+64;f@64+32;v@96+12;";
        assertEquals(expected, offsetTable(reflector.reflect(
                GlslToSpirv.compileVulkan(spikeBlockSource("layout(set = 0, binding = 0) uniform "),
                        VK_SHADER_STAGE_VERTEX_BIT), null, 1, 0)));
        assertEquals(expected, offsetTable(reflector.reflect(
                GlslToSpirv.compileVulkan(spikeBlockSource("layout(std140, set = 0, binding = 0) uniform "),
                        VK_SHADER_STAGE_VERTEX_BIT), null, 2, 0)),
                "explicit layout(std140) on a uniform block must reflect identically to the implicit default");
    }

    @Test
    void instanceSsboVariantKeepsTheUnionOffsetTable() {
        // C10 验收（计划 §8.5）：同一 GLSL 在开/关 define 下走完整 adapt 链路
        // （glslang GL4.5 → SPIRV-Cross canonical → normalize → glslang Vulkan1.2），
        // 反射出的 union 成员偏移表必须逐字节相等（pad 成员除外——它是 C10 特意加到
        // 块尾、把 std140 ArrayStride 抬到 256B 切片的）。这是 §8.2 位等价论证里
        // “同一偏移、同一批 float”的机器证明。发射形态是 struct + 块内 runtime array
        // （block-instance 数组形态被 glslang 以 'variable index' 判死，由
        // blockInstanceArrayDynamicIndexNeedsNonuniformExtension 负断言钉住）。
        String vert = "#version 450\n"
                + "uniform mat4 g_WorldViewProjectionMatrix;\n"
                + "uniform vec4 m_Color;\n"
                + "uniform float m_Shininess;\n"
                + "in vec3 inPosition;\n"
                + "out vec4 vColor;\n"
                + "void main() {\n"
                + "    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);\n"
                + "    vColor = m_Color * m_Shininess;\n"
                + "}\n";
        String frag = "#version 450\n"
                + "uniform vec4 m_Color;\n"
                + "in vec4 vColor;\n"
                + "out vec4 oColor;\n"
                + "void main() {\n"
                + "    oColor = vColor + m_Color;\n"
                + "}\n";
        String marker = "#define VULKAN_INSTANCE_SSBO 1\n";

        // 磁盘缓存在本用例内关闭：C10 开发期中间态的 marker 条目可能已落盘（pad 修正前），
        // CPU 断言必须对着当场发射的文本，而不是任何持久状态（AGENTS 缓存纪律的测试形态）。
        String savedCache = System.getProperty("jme3.vulkan.shaderCache");
        System.setProperty("jme3.vulkan.shaderCache", "false");
        // push constant 预算对齐生产默认（VkContext 在 isPushConstantsEnabled()=false 时置 0；
        // 生产 dump 里 g_WorldViewProjectionMatrix 留在 union UBO 就是这个原因）。变体侧本
        // 就跳过 PC 分区（C9 定稿项 3），预算置 0 让 off 侧的 union 表与 struct 表可直接等式。
        int savedPc = VulkanShaderNormalizer.getMaxPushConstantBytes();
        VulkanShaderNormalizer.setMaxPushConstantBytes(0);
        try {
        VulkanShaderAdapter.Result off = VulkanShaderAdapter.adapt(vert, frag);
        assertNotNull(off);
        VulkanShaderAdapter.Result on = VulkanShaderAdapter.adapt(vert + marker, frag + marker);
        assertNotNull(on);

        // 变体确实被触发（若被静默忽略，下面的表对比就是 vacuous）。
        assertTrue(on.vertGlsl.contains("struct VkPerDrawInstData {"),
                "VS must emit the per-instance struct");
        assertTrue(on.vertGlsl.contains("layout(std140, set = 0, binding = 0) readonly buffer VkPerDrawInst {\n"
                + "    VkPerDrawInstData vkInstData[];"),
                "std140 READONLY block wrapping the runtime array (readonly => SPIR-V"
                        + " NonWritable; a writable SSBO read in VS/FS would demand the"
                        + " vertex/fragmentStoresAndAtomics features — gpuSmoke validation)");
        assertTrue(on.fragGlsl.contains("layout(std140, set = 0, binding = 0) readonly buffer VkPerDrawInst {"),
                "FS must emit the same block");
        assertTrue(on.vertGlsl.contains("flat out int vkInstanceIndex;"));
        assertTrue(on.fragGlsl.contains("flat in int vkInstanceIndex;"));
        assertTrue(on.vertGlsl.contains("vkInstanceIndex = int(gl_InstanceIndex);"),
                "VS main must write the flat channel (Q2: the only legal FS index path)");
        assertTrue(on.vertGlsl.contains("#define m_Color vkInstData[VkInstIdx].m_Color"),
                "member macro injection (after the struct/block declarations!)");
        assertTrue(on.fragGlsl.contains("#define VkInstIdx vkInstanceIndex"));
        assertTrue(on.vertGlsl.contains("#define VkInstIdx gl_InstanceIndex"));
        assertFalse(off.vertGlsl.contains("VkPerDrawInst"));
        assertFalse(off.vertGlsl.contains("vkInstanceIndex"));

        // 两侧都过最终 Vulkan-target 编译 + 反射。
        var reflector = new com.jme3.renderer.vulkan.reflection.SpirvReflector();
        var rrOff = reflector.reflect(
                GlslToSpirv.compileVulkan(off.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT),
                GlslToSpirv.compileVulkan(off.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT), 1, 2);
        var rrOn = reflector.reflect(
                GlslToSpirv.compileVulkan(on.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT),
                GlslToSpirv.compileVulkan(on.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT), 3, 4);
        assertFalse(rrOff.uboMembers.isEmpty(), "positive control: uniform path reflected");
        assertFalse(rrOn.ssboMembers.isEmpty(), "positive control: buffer path reflected");
        assertTrue(rrOn.uboMembers.isEmpty(),
                "the variant must not double-report members through the UBO list");
        assertTrue(rrOff.ssboMembers.isEmpty(), "no buffer block without the marker");
        assertEquals(memberTable(rrOff.uboMembers, null), memberTable(rrOn.ssboMembers, "_vkInstPad"),
                "define on/off must reflect the exact same member/offset table (§8.1 premise)");

        // 描述符侧：(0,0) 从 UNIFORM_BUFFER_DYNAMIC 换成 STORAGE_BUFFER_DYNAMIC
        // （C12 设计定稿项 3 的名称分流；C10 首版当时只到 STORAGE_BUFFER 静态形态）。
        assertTrue(hasBufferBinding(rrOff, "UNIFORM_BUFFER_DYNAMIC"),
                "uniform variant keeps the dynamic-UBO descriptor kind");
        assertTrue(hasBufferBinding(rrOn, "STORAGE_BUFFER_DYNAMIC"),
                "SSBO variant surfaces the DYNAMIC storage-buffer kind at set0/binding0"
                        + " (name-routed by the parser; app SSBOs stay static STORAGE_BUFFER)");

        // pad 的算术：块尾必须精确落到 256 对齐（合并路径的实例步长 = CPU slice）。
        int end = 0;
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember m : rrOn.ssboMembers) {
            if ("_vkInstPad".equals(m.memberName)) {
                assertEquals(0, (m.offset + m.size) % 256,
                        "_vkInstPad must bring the block end to a 256B multiple");
                end = m.offset + m.size;
            }
        }
        assertTrue(end > 0, "_vkInstPad present in the variant");

        // —— PC 启用区（远端审阅修正）：push constant 预算 >0 时 normal 变体会把 per-object
        // 成员挪进 push constant（其 std430 偏移与 union 表不同），此时「偏移表逐字节相等」
        // 不再成立，成立的是更强的结构关系：SSBO 全表名字 == normal UBO 表 ∪ normal PC 表。
        // 这钉死了 C12 的数据源约束——合并实例槽必须按【变体自己的布局】重新打包
        // （packUboForDraw 走 variant uboLayout），绝不能直接拷贝 normal 变体的 dc.uboData
        // （后者在 PC 区缺 per-object 成员，拷过去实例矩阵就是旧值/零）。
        VulkanShaderNormalizer.setMaxPushConstantBytes(256);
        try {
            VulkanShaderAdapter.Result offPc = VulkanShaderAdapter.adapt(vert, frag);
            VulkanShaderAdapter.Result onPc = VulkanShaderAdapter.adapt(vert + marker, frag + marker);
            assertNotNull(offPc);
            assertNotNull(onPc);
            var rrOffPc = reflector.reflect(
                    GlslToSpirv.compileVulkan(offPc.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT),
                    GlslToSpirv.compileVulkan(offPc.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT), 5, 6);
            var rrOnPc = reflector.reflect(
                    GlslToSpirv.compileVulkan(onPc.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT),
                    GlslToSpirv.compileVulkan(onPc.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT), 7, 8);
            // normal UBO 表在 PC 区确实少了 g_WorldViewProjectionMatrix（它进了 PC）——
            // 正对照，防下面的并集断言因“其实没分区”而假真空。
            java.util.Set<String> offUboNames = memberNames(rrOffPc.uboMembers, null);
            java.util.Set<String> offPcNames = memberNames(rrOffPc.pushConstantMembers, null);
            assertTrue(offUboNames.contains("m_Color") && offUboNames.contains("m_Shininess"),
                    "material members stay in the UBO under PC partitioning");
            assertTrue(offPcNames.contains("g_WorldViewProjectionMatrix"),
                    "positive control: PC budget 256 moved the per-object matrix out");
            java.util.Set<String> unionNames = new java.util.HashSet<>(offUboNames);
            unionNames.addAll(offPcNames);
            assertEquals(unionNames, memberNames(rrOnPc.ssboMembers, "_vkInstPad"),
                    "the SSBO variant carries the FULL union (UBO ∪ PC members)");
            assertNotEquals(memberTable(rrOffPc.uboMembers, null),
                    memberTable(rrOnPc.ssboMembers, "_vkInstPad"),
                    "with PC partitioning the normal UBO table is NOT the variant table"
                            + " - C12 must pack instance slots from the variant layout, not"
                            + " copy dc.uboData of the normal variant");
        } finally {
            VulkanShaderNormalizer.setMaxPushConstantBytes(0);
        }
        } finally {
            VulkanShaderNormalizer.setMaxPushConstantBytes(savedPc);
            if (savedCache == null) {
                System.clearProperty("jme3.vulkan.shaderCache");
            } else {
                System.setProperty("jme3.vulkan.shaderCache", savedCache);
            }
        }
    }

    /** 成员名集合（跳过指定名字）。 */
    private static java.util.Set<String> memberNames(
            java.util.List<com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember> members,
            String skipName) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember m : members) {
            if (!m.memberName.equals(skipName)) {
                out.add(m.memberName);
            }
        }
        return out;
    }

    @Test
    void variantUnionLayoutAndPlanFlagsForMergeExecution() {
        // C12 验收（CPU 面）：变体管线的三件事——
        //  ① VkUboLayout.fromReflection 把 (0,0) 的 VkPerDrawInst 摊平表并成 union
        //     （字段含 per-object 矩阵、pad 排除、sliceSize 仍是 256 对齐）；
        //  ② 解析器名称分流后 binding plan 标志 unionIsInstanceSsbo=true，
        //     动态属性由 contains("DYNAMIC") 自动成立（binder 就地改写快路径的入口）；
        //  ③ 应用级 SSBO（别的块名）保持静态 STORAGE_BUFFER、不进 union、flag 不受影响。
        String vert = "#version 450\n"
                + "uniform mat4 g_WorldViewProjectionMatrix;\n"
                + "uniform vec4 m_Color;\n"
                + "in vec3 inPosition;\n"
                + "void main() {\n"
                + "    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);\n"
                + "    gl_Position += m_Color;\n}\n";
        String frag = "#version 450\n"
                + "uniform vec4 m_Color;\n"
                + "out vec4 oColor;\n"
                + "void main() { oColor = m_Color; }\n";
        String marker = "#define VULKAN_INSTANCE_SSBO 1\n";

        String savedCache = System.getProperty("jme3.vulkan.shaderCache");
        System.setProperty("jme3.vulkan.shaderCache", "false");
        int savedPc = VulkanShaderNormalizer.getMaxPushConstantBytes();
        VulkanShaderNormalizer.setMaxPushConstantBytes(0);
        try {
            VulkanShaderAdapter.Result on = VulkanShaderAdapter.adapt(vert + marker, frag + marker);
            assertNotNull(on);
            var reflector = new com.jme3.renderer.vulkan.reflection.SpirvReflector();
            var rrOn = reflector.reflect(
                    GlslToSpirv.compileVulkan(on.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT),
                    GlslToSpirv.compileVulkan(on.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT), 31, 32);

            // ① 并表
            com.jme3.renderer.vulkan.resource.VkUboLayout layout =
                    com.jme3.renderer.vulkan.resource.VkUboLayout.fromReflection(rrOn);
            assertFalse(layout == com.jme3.renderer.vulkan.resource.VkUboLayout.empty(),
                    "variant reflection must yield a non-empty union (C12 data source)");
            java.util.Set<String> names = new java.util.HashSet<>();
            for (com.jme3.renderer.vulkan.resource.VkUboLayout.UboField f : layout.fields) {
                names.add(f.name);
            }
            assertTrue(names.contains("g_WorldViewProjectionMatrix"), "per-object in union: " + names);
            assertTrue(names.contains("m_Color"), "material in union: " + names);
            assertFalse(names.contains("_vkInstPad"), "pad excluded from fields: " + names);
            assertEquals(0, layout.sliceSize % 256, "slice stays 256-aligned");
            assertEquals(256, layout.sliceSize, "this shader's union rounds to one 256 slice");
            // 区段描述并行可用（C9）且 per-object 分类正确
            assertEquals(layout.fields.length, layout.fieldSegments.length);
            for (int i = 0; i < layout.fields.length; i++) {
                if ("g_WorldViewProjectionMatrix".equals(layout.fields[i].name)) {
                    assertEquals(com.jme3.renderer.vulkan.resource.VkUboLayout.SEGMENT_PER_OBJECT,
                            layout.fieldSegments[i]);
                }
            }

            // ② binding plan：SBD + dynamic + union 标志
            var plan = com.jme3.renderer.vulkan.descriptor.BindingPlanBuilder
                    .buildPipelineBindingPlan(rrOn);
            assertTrue(plan.unionIsInstanceSsbo(), "executor merge gate must open: " + plan);

            // ③ 应用级 SSBO 不受名称分流影响（块名不是 VkPerDrawInst ⇒ 静态 STORAGE_BUFFER，
            //    且它的摊平成员不进 union）
            String appSsbo = "#version 450\n"
                    + "layout(std140, set = 2, binding = 1) buffer AppData { vec4 lights[8]; };\n"
                    + "void main() { gl_Position = lights[0]; }\n";
            var rrApp = reflector.reflect(
                    GlslToSpirv.compileVulkan(appSsbo, VK_SHADER_STAGE_VERTEX_BIT), null, 33, 0);
            boolean sawStatic = false;
            for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.DescriptorBinding b
                    : rrApp.descriptorBindings) {
                if (b.set == 2 && b.binding == 1) {
                    assertEquals("STORAGE_BUFFER", b.type,
                            "app SSBO must NOT be re-mapped to the dynamic union kind");
                    sawStatic = true;
                }
            }
            assertTrue(sawStatic, "app SSBO binding reflected at all (positive control)");
            var appPlan = com.jme3.renderer.vulkan.descriptor.BindingPlanBuilder
                    .buildPipelineBindingPlan(rrApp);
            assertFalse(appPlan.unionIsInstanceSsbo(),
                    "app SSBO in another set must not open the merge gate");
        } finally {
            VulkanShaderNormalizer.setMaxPushConstantBytes(savedPc);
            if (savedCache == null) {
                System.clearProperty("jme3.vulkan.shaderCache");
            } else {
                System.setProperty("jme3.vulkan.shaderCache", savedCache);
            }
        }
    }

    @Test
    void blockInstanceArrayDynamicIndexNeedsNonuniformExtension() {
        // 设计偏离 A 的负断言（钉死「为什么用 struct+块内数组，而不是 block-instance 数组」）：
        // `buffer Blk { ... } insts[];` 后 `insts[gl_InstanceIndex]` 被 glslang Vulkan 语义按
        // arrayed buffer block 的动态索引处理 ⇒ 'variable index' 需要 GL_EXT_nonuniform_qualifier
        // （或 descriptorIndexing），那是可选设备特性的入口，与 gl_PrimitiveID 捷径同族不可接受。
        // 正对照 = 本仓库实际采用的 struct-成员数组形态可编译（instanceSsboVariantKeeps… 全程
        // 走的就是它，另见 C10 用例的 glslang 通过）。
        String blockInstance = "#version 450\n"
                + "layout(std140, set = 0, binding = 0) buffer VkPerDrawInst {\n"
                + "    mat4 g_WorldViewProjectionMatrix;\n} vkInsts[];\n"
                + "layout(location = 0) in vec3 inPosition;\n"
                + "void main() {\n"
                + "    gl_Position = vkInsts[gl_InstanceIndex].g_WorldViewProjectionMatrix"
                + " * vec4(inPosition, 1.0);\n}\n";
        IllegalStateException ex = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> GlslToSpirv.compileVulkan(blockInstance, VK_SHADER_STAGE_VERTEX_BIT));
        assertTrue(ex.getMessage().contains("variable index")
                        || ex.getMessage().contains("nonuniform"),
                "must fail for the dynamic-index rule, got: " + ex.getMessage());

        // 同偏移语义的正对照：struct + 块内数组成员（C10 实际形态）编译通过。
        String memberArray = "#version 450\n"
                + "struct VkPerDrawInstData {\n    mat4 g_WorldViewProjectionMatrix;\n};\n"
                + "layout(std140, set = 0, binding = 0) buffer VkPerDrawInst {\n"
                + "    VkPerDrawInstData vkInstData[];\n};\n"
                + "layout(location = 0) in vec3 inPosition;\n"
                + "void main() {\n"
                + "    gl_Position = vkInstData[gl_InstanceIndex].g_WorldViewProjectionMatrix"
                + " * vec4(inPosition, 1.0);\n}\n";
        assertNotNull(GlslToSpirv.compileVulkan(memberArray, VK_SHADER_STAGE_VERTEX_BIT));
    }

    @Test
    void soleStructArrayUniformBlockIsNotFlattened() {
        // 远端审阅对 C9 的修正钉板：下探仅对 STORAGE_BUFFER 生效。一个
        // “uniform Blk { Data arr[2]; }”形态的应用 UBO 必须照常平铺报告唯一成员 arr，
        // 不得被摊平成 inner.x/inner.y——否则 uboMembers 变、fromReflection 输出变，
        // 「现有布局逐字节不变」的承诺破防。
        String src = "#version 450\n"
                + "struct Data { vec4 x; float y; };\n"
                + "layout(set = 0, binding = 3) uniform Blk { Data arr[2]; } blk;\n"
                + "void main() {\n"
                + "    gl_Position = blk.arr[0].x + blk.arr[1].y * vec4(1.0);\n}\n";
        var rr = new com.jme3.renderer.vulkan.reflection.SpirvReflector().reflect(
                GlslToSpirv.compileVulkan(src, VK_SHADER_STAGE_VERTEX_BIT), null, 11, 0);
        java.util.Set<String> names = memberNames(rr.uboMembers, null);
        assertTrue(names.contains("arr"),
                "sole struct-array member of a UNIFORM block must be reported as-is, got " + names);
        assertFalse(names.contains("x") || names.contains("y"),
                "the UBO path must NOT descend into the element struct, got " + names);
    }

    /** 成员表串（跳过指定名字）；用于 define on/off 的逐字节对比。 */
    private static String memberTable(
            java.util.List<com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember> members,
            String skipName) {
        StringBuilder sb = new StringBuilder();
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember m : members) {
            if (m.memberName.equals(skipName)) {
                continue;
            }
            sb.append(m.memberName).append('@').append(m.offset).append('+').append(m.size).append(';');
        }
        return sb.toString();
    }

    private static boolean hasBufferBinding(com.jme3.renderer.vulkan.reflection.VkReflectionResult rr,
            String type) {
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.DescriptorBinding b
                : rr.descriptorBindings) {
            if (b.set == 0 && b.binding == 0 && type.equals(b.type)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void instanceSsboFallsBackWhenVaryingBudgetIsTooSmall() {
        // Q2 成本项 1 的反向用例：maxVertexOutputComponents 预算不足 ⇒ 变体必须【可见地】
        // 回退 uniform 路径（WARNING + 输出与非变体一致），不得静默产出点不亮的管线。
        int saved = VulkanShaderNormalizer.getMaxVertexOutputComponents();
        String savedCache = System.getProperty("jme3.vulkan.shaderCache");
        System.setProperty("jme3.vulkan.shaderCache", "false");
        try {
            String vert = "#version 450\n"
                    + "uniform mat4 g_WorldViewProjectionMatrix;\n"
                    + "in vec3 inPosition;\n"
                    + "out vec4 vA; out vec4 vB; out vec4 vC; out vec4 vD; out vec4 vE;\n"
                    + "void main() {\n"
                    + "    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);\n"
                    + "    vA = vB = vC = vD = vE = vec4(1.0);\n}\n";
            String frag = "#version 450\n"
                    + "in vec4 vA; in vec4 vB; in vec4 vC; in vec4 vD; in vec4 vE;\n"
                    + "out vec4 oColor;\n"
                    + "void main() { oColor = vA + vB + vC + vD + vE; }\n";
            String marker = "#define VULKAN_INSTANCE_SSBO 1\n";
            VulkanShaderNormalizer.setMaxVertexOutputComponents(64);
            assertNotNull(VulkanShaderAdapter.adapt(vert + marker, frag + marker));
            // 20 个 varying 分量（5×vec4）+ flat int 4 ≤ 64：预算够 ⇒ 变体在场（防下面的
            // 回退断言因为“本来就没触发”而假真空）。
            assertTrue(VulkanShaderAdapter.adapt(vert + marker, frag + marker).vertGlsl
                    .contains("buffer VkPerDrawInst"), "positive control at budget=64");
            VulkanShaderNormalizer.setMaxVertexOutputComponents(16);
            VulkanShaderAdapter.Result small =
                    VulkanShaderAdapter.adapt(vert + marker, frag + marker);
            assertFalse(small.vertGlsl.contains("VkPerDrawInst"),
                    "budget exceeded must fall back to the uniform block (visible, never silent)");
            assertTrue(small.warnings.stream().anyMatch(w -> w.contains("[instanceSsbo] SKIPPED")),
                    "the fallback must be recorded in the result warnings");
        } finally {
            VulkanShaderNormalizer.setMaxVertexOutputComponents(saved);
            if (savedCache == null) {
                System.clearProperty("jme3.vulkan.shaderCache");
            } else {
                System.setProperty("jme3.vulkan.shaderCache", savedCache);
            }
        }
    }

    @Test
    void std140StorageBufferMembersEqualThePinnedUniformTable() {
        // C9 翻转点（原 storageBufferBlocksAreNotYetReflected，spike Q1 预告的正是这里）：
        // reflectBlockMembers 现在按资源类型分别枚举 UNIFORM_BUFFER 与 STORAGE_BUFFER 的
        // 成员/偏移，SSBO 成员落在独立的 ssboMembers（uboMembers 必须保持空——从Reflection
        // 只吃前者，现有布局输出因此逐字节不变）。断言三层：
        //   ① uniform 正对照（同一次调用里把同一段块体声明为 uniform，uboMembers 必须非空
        //      且等于钉住的表——防"两个列表都空"的假真空等式）；
        //   ② std140 buffer 的 ssboMembers 偏移表与 uniform 表逐字节相等（§8.1 的前提）；
        //   ③ 缺省 buffer 布局 = std430，偏移表必须<b>不等</b>——这既钉住"normalizer 发射
        //      SSBO 必须写显式 layout(std140)"的约束（spike Q1 第 2 条），也让 ② 不是
        //      "任何布局都反射同一张表"的空洞断言。
        var reflector = new com.jme3.renderer.vulkan.reflection.SpirvReflector();
        String pinned = "m@0+64;f@64+32;v@96+12;";

        var uniformRr = reflector.reflect(
                GlslToSpirv.compileVulkan(spikeBlockSource("layout(set = 0, binding = 0) uniform "),
                        VK_SHADER_STAGE_VERTEX_BIT), null, 1, 0);
        assertEquals(pinned, offsetTable(uniformRr), "positive control ①: uniform path unchanged");
        assertTrue(uniformRr.ssboMembers.isEmpty(), "uniform block must not leak into ssboMembers");

        var std140Rr = reflector.reflect(
                GlslToSpirv.compileVulkan(spikeBlockSource("layout(std140, set = 0, binding = 0) buffer "),
                        VK_SHADER_STAGE_VERTEX_BIT), null, 2, 0);
        assertTrue(std140Rr.uboMembers.isEmpty(),
                "buffer blocks stay out of uboMembers: VkUboLayout.fromReflection must not see them");
        assertEquals(pinned, ssboOffsetTable(std140Rr),
                "layout(std140) buffer must reflect the exact uniform offsets (§8.1 premise)");

        var std430Rr = reflector.reflect(
                GlslToSpirv.compileVulkan(spikeBlockSource("layout(set = 0, binding = 0) buffer "),
                        VK_SHADER_STAGE_VERTEX_BIT), null, 3, 0);
        assertFalse(ssboOffsetTable(std430Rr).isEmpty(),
                "positive control ③: default-layout buffer IS reflected");
        assertNotEquals(pinned, ssboOffsetTable(std430Rr),
                "std430 (buffer default) must differ (float[2] stride 4, not 16) — the normalizer"
                        + " has to emit explicit layout(std140) on the SSBO or packing silently misaligns");
    }

    private static String ssboOffsetTable(com.jme3.renderer.vulkan.reflection.VkReflectionResult rr) {
        StringBuilder sb = new StringBuilder();
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember m : rr.ssboMembers) {
            sb.append(m.memberName).append('@').append(m.offset).append('+').append(m.size).append(';');
        }
        return sb.toString();
    }

    @Test
    void normalizerUsesSharedVaryingLocationsAndFixedBindings() {
        String vert = "#version 450\n"
                + "layout(location = 7, set = 0) uniform mat4 g_World;\n"
                + "layout(location = 3) in vec3 inPosition;\n"
                + "layout(location = 2) out vec2 tc;\n"
                + "layout(location = 0) out vec4 color;\n"
                + "void main() {\n"
                + "    gl_Position = g_World * vec4(inPosition, 1.0);\n"
                + "    tc = vec2(0.0);\n"
                + "    color = vec4(1.0);\n"
                + "}\n";
        String frag = "#version 450\n"
                + "layout(location = 9, set = 0) uniform vec4 m_Color;\n"
                + "layout(location = 4, set = 0, binding = 0) uniform sampler2D m_Map;\n"
                + "layout(location = 6) in vec4 color;\n"
                + "layout(location = 5) in vec2 tc;\n"
                + "layout(location = 0) out vec4 outColor;\n"
                + "void main() {\n"
                + "    outColor = texture(m_Map, tc) * color * m_Color;\n"
                + "}\n";

        VulkanShaderNormalizer.Result result = VulkanShaderNormalizer.normalize(vert, frag);

        assertTrue(result.vertGlsl.startsWith("#version 450"));
        assertTrue(result.vertGlsl.contains("layout(location = 0) in vec3 inPosition;"),
                result.vertGlsl);
        assertTrue(result.vertGlsl.contains("layout(location = 0) out vec2 tc;"), result.vertGlsl);
        assertTrue(result.vertGlsl.contains("layout(location = 1) out vec4 color;"), result.vertGlsl);
        assertTrue(result.fragGlsl.contains("layout(location = 0) in vec2 tc;"), result.fragGlsl);
        assertTrue(result.fragGlsl.contains("layout(location = 1) in vec4 color;"), result.fragGlsl);
        assertTrue(result.fragGlsl.contains("layout(location = 0) out vec4 outColor;"), result.fragGlsl);
        assertTrue(result.fragGlsl.contains(
                "layout(set = 0, binding = 0) uniform " + VulkanShaderNormalizer.UBO_BLOCK_NAME),
                result.fragGlsl);
        assertTrue(result.fragGlsl.contains("layout(set = 1, binding = 0) uniform sampler2D m_Map;"),
                result.fragGlsl);
        assertTrue(result.uboMembers.contains("mat4 g_World"), result.uboMembers.toString());
        assertTrue(result.uboMembers.contains("vec4 m_Color"), result.uboMembers.toString());
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);
    }

    @Test
    void reflectionProvidesStd140LayoutMetadata() {
        String defines = "#define HAS_COLORMAP 1\n"
                + "#define DISCARD_ALPHA 1\n"
                + "#define NUM_BONES 4\n"
                + "#define NUM_MORPH_TARGETS 2\n"
                + "#define NUM_TARGETS_BUFFERS 2\n";

        VulkanShaderAdapter.Result adapted = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Misc/Unshaded.vert"),
                defines + load("Common/MatDefs/Misc/Unshaded.frag"));
        assertNotNull(adapted);

        java.nio.ByteBuffer vertSpv =
                GlslToSpirv.compileVulkan(adapted.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT);
        java.nio.ByteBuffer fragSpv =
                GlslToSpirv.compileVulkan(adapted.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT);

        com.jme3.renderer.vulkan.reflection.VkReflectionResult reflection =
                new com.jme3.renderer.vulkan.reflection.SpirvReflector().reflect(vertSpv, fragSpv, 1, 2);

        com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember bones = null;
        com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember weights = null;
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.UboMember member : reflection.uboMembers) {
            if ("m_BoneMatrices".equals(member.memberName)) {
                bones = member;
            } else if ("m_MorphWeights".equals(member.memberName)) {
                weights = member;
            }
        }

        assertNotNull(bones, "m_BoneMatrices missing from reflection: " + reflection.uboMembers);
        assertEquals(4, bones.arraySize);
        assertEquals(4, bones.vecSize);
        assertEquals(4, bones.columns);
        assertEquals(64, bones.arrayStride);

        assertNotNull(weights, "m_MorphWeights missing from reflection: " + reflection.uboMembers);
        assertEquals(2, weights.arraySize);
        assertEquals(1, weights.vecSize);
        assertEquals(16, weights.arrayStride, "std140 pads scalar arrays to 16 bytes");

        com.jme3.renderer.vulkan.resource.VkUboLayout layout =
                com.jme3.renderer.vulkan.resource.VkUboLayout.fromReflection(reflection);
        assertEquals(0, layout.bindingBaseOffsets.get(
                com.jme3.renderer.vulkan.resource.VkUboLayout.setBindingKey(
                        com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.UBO_SET,
                        com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.UBO_BINDING)));
        assertTrue(layout.sliceSize >= 256);
    }

    @Test
    void pbrLightingMaterialBecomesValidVulkanShader() {
        String defines = "#define NB_LIGHTS 4\n"
                + "#define NB_PROBES 1\n"
                + "#define NORMAL_TYPE 1\n"
                + "#define BASECOLORMAP 1\n"
                + "#define NORMALMAP 1\n"
                + "#define METALLICMAP 1\n"
                + "#define ROUGHNESSMAP 1\n"
                + "#define EMISSIVEMAP 1\n"
                + "#define DISCARD_ALPHA 1\n";

        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                defines + load("Common/MatDefs/Light/PBRLighting.vert"),
                defines + load("Common/MatDefs/Light/PBRLighting.frag"));

        assertNotNull(result);
        assertTrue(result.uboMembers.contains("vec3 g_ShCoeffs[9]"),
                "UBO must contain the SH probe coefficients, got " + result.uboMembers);
        assertTrue(result.uboMembers.contains("mat4 g_LightProbeData"),
                "UBO must contain the light probe data, got " + result.uboMembers);
        assertTrue(result.samplers.contains("g_PrefEnvMap"),
                "cube sampler must be bound as a sampler: " + result.samplers);
        assertTrue(result.samplers.contains("m_BaseColorMap"));
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);

        assertNotNull(GlslToSpirv.compileVulkan(result.vertGlsl, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    @Test
    void reflectionReportsImageDimensions() {
        String frag = "#version 450\n"
                + "layout(set = 0, binding = 0) uniform sampler2D tex2d;\n"
                + "layout(set = 2, binding = 0) uniform samplerCube texCube;\n"
                + "layout(set = 2, binding = 1) uniform sampler3D tex3d;\n"
                + "layout(location = 0) out vec4 outColor;\n"
                + "void main() {\n"
                + "    outColor = texture(tex2d, vec2(0.0))\n"
                + "        + texture(texCube, vec3(0.0, 0.0, 1.0))\n"
                + "        + texture(tex3d, vec3(0.0));\n"
                + "}\n";

        java.nio.ByteBuffer spv = GlslToSpirv.compileVulkan(frag, VK_SHADER_STAGE_FRAGMENT_BIT);
        com.jme3.renderer.vulkan.reflection.VkReflectionResult reflection =
                new com.jme3.renderer.vulkan.reflection.SpirvReflector().reflect(null, spv, 0, 1);

        int tex2d = 0;
        int cube = 0;
        int tex3d = 0;
        for (com.jme3.renderer.vulkan.reflection.VkReflectionResult.DescriptorBinding binding
                : reflection.descriptorBindings) {
            if ("tex2d".equals(binding.name)) {
                tex2d = binding.imageViewType;
            } else if ("texCube".equals(binding.name)) {
                cube = binding.imageViewType;
            } else if ("tex3d".equals(binding.name)) {
                tex3d = binding.imageViewType;
            }
        }
        assertEquals(org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D, tex2d);
        assertEquals(org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE, cube,
                "samplerCube must be reported as a cube view (reflection dimension mapping)");
        assertEquals(org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D, tex3d,
                "sampler3D must be reported as a 3D view");
    }

    @Test
    void largeShaderSourcesAreNotLimitedByTheThreadStack() {
        // LWJGL 的线程本地 MemoryStack 默认只有 64 KiB（Configuration.STACK_SIZE）。
        // shaderc_compile_into_spv 的 CharSequence 重载会把整份源码编码到该栈上，
        // 而标准 PBR 片元展开 #import 后已约 57 KiB，再多一点就会抛
        // "OutOfMemoryError: Out of stack space."。这里用 > 64 KiB 的源码守住该回归。
        String padding = commentPadding(96 * 1024);

        // 1) OpenGL 语义编译（真实 PBR 片元 + 填充），即用户报错的调用路径。
        String paddedJmeFrag = padding
                + "#define FRAGMENT_SHADER 1\n"
                + "#define BASECOLORMAP 1\n#define NB_LIGHTS 4\n"
                + load("Common/MatDefs/Light/PBRLighting.frag");
        assertTrue(paddedJmeFrag.length() > 64 * 1024,
                "test source must exceed the 64 KiB thread-local stack");
        assertNotNull(GlslToSpirv.compileOpenGl(paddedJmeFrag, VK_SHADER_STAGE_FRAGMENT_BIT));

        // 2) Vulkan 语义编译 + ShadercUtil 的 raw 路径，覆盖第二处栈分配。
        String paddedVulkanFrag = "#version 450\n" + padding
                + "layout(location = 0) out vec4 outColor;\n"
                + "void main() {\n    outColor = vec4(1.0);\n}\n";
        assertNotNull(GlslToSpirv.compileVulkan(paddedVulkanFrag, VK_SHADER_STAGE_FRAGMENT_BIT));
        assertNotNull(com.jme3.renderer.vulkan.util.ShadercUtil.glslToSpirvFromString(
                paddedVulkanFrag, "padded.frag", VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    private static String commentPadding(int bytes) {
        int lineLength = "// padding padding padding padding padding padding padding\n".length();
        StringBuilder out = new StringBuilder(bytes + lineLength);
        while (out.length() < bytes) {
            out.append("// padding padding padding padding padding padding padding\n");
        }
        return out.toString();
    }

    private static String load(String path) {
        Object source = assets.loadAsset(path);
        assertNotNull(source, "missing classpath shader: " + path);
        return (String) source;
    }

    @Test
    void multiTargetFragmentShaderKeepsBothOutputs() {
        VulkanShaderAdapter.Result result = VulkanShaderAdapter.adapt(
                load("TestJ3md/MRT.vert"),
                load("TestJ3md/MRT.frag"));

        assertNotNull(result, "MRT material must go through the adapter");
        assertTrue(result.fragGlsl.contains("layout(location = 0) out"),
                "first MRT output must get location 0:\n" + result.fragGlsl);
        assertTrue(result.fragGlsl.contains("layout(location = 1) out"),
                "second MRT output must get location 1:\n" + result.fragGlsl);
        assertTrue(result.warnings.isEmpty(), "unexpected warnings: " + result.warnings);
        assertNotNull(GlslToSpirv.compileVulkan(result.fragGlsl, VK_SHADER_STAGE_FRAGMENT_BIT));
    }
}
