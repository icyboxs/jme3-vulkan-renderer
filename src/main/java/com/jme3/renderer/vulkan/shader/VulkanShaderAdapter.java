package com.jme3.renderer.vulkan.shader;

import java.util.List;
import java.util.regex.Pattern;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_GEOMETRY_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * jME3 标准 GLSL → Vulkan GLSL 的适配入口（ANGLE 式流水线）。
 *
 * <pre>
 *   jME3 GLSL（GLSLCompat 已内联、defines 已注入）
 *     → glslang(OpenGL 4.5, auto_map_locations)     : 允许默认 uniform block
 *     → SPIRV-Cross(VULKAN_SEMANTICS)               : 得到扁平、无宏的 GLSL 450
 *     → VulkanShaderNormalizer                      : 固定 UBO/sampler/location 布局
 *   → 交给原有 ShadercUtil 编译为最终 SPIR-V
 * </pre>
 *
 * <p>支持 Vulkan 1.0 的五个图形阶段：Vertex、TessellationControl、
 * TessellationEvaluation、Geometry、Fragment。</p>
 */
public final class VulkanShaderAdapter {

    private static final Pattern LAYOUT_SET = Pattern.compile("layout\\s*\\(\\s*set\\s*=");

    private VulkanShaderAdapter() {
    }

    /** 适配结果；{@code nativeVulkan == true} 时表示无需改写。 */
    public static final class Result {
        public final String vertGlsl;
        public final String tescGlsl;
        public final String teseGlsl;
        public final String geomGlsl;
        public final String fragGlsl;
        public final List<String> uboMembers;
        /** 被拆到 {@code layout(push_constant)} 的 per-object uniform。 */
        public final List<String> pushConstantMembers;
        public final List<String> samplers;
        public final List<String> warnings;

        Result(String vertGlsl, String tescGlsl, String teseGlsl, String geomGlsl,
                String fragGlsl, List<String> uboMembers,
                List<String> pushConstantMembers, List<String> samplers,
                List<String> warnings) {
            this.vertGlsl = vertGlsl;
            this.tescGlsl = tescGlsl;
            this.teseGlsl = teseGlsl;
            this.geomGlsl = geomGlsl;
            this.fragGlsl = fragGlsl;
            this.uboMembers = uboMembers;
            this.pushConstantMembers = pushConstantMembers;
            this.samplers = samplers;
            this.warnings = warnings;
        }
    }

    /**
     * @return true 表示该源码已经是 Vulkan 语义，应直接走原始编译路径
     */
    public static boolean isNativeVulkan(String source) {
        if (source == null) {
            return false;
        }
        return source.contains("#define VULKAN_NATIVE") || LAYOUT_SET.matcher(source).find();
    }

    /**
     * 兼容旧调用：只适配顶点/片元。
     */
    public static Result adapt(String vertWithDefines, String fragWithDefines) {
        return adapt(vertWithDefines, null, null, null, fragWithDefines);
    }

    /**
     * 适配一组图形阶段。
     *
     * @param vertWithDefines 已注入 defines 的顶点着色器源码，可为 null
     * @param tescWithDefines 细分控制着色器源码，可为 null
     * @param teseWithDefines 细分求值着色器源码，可为 null
     * @param geomWithDefines 几何着色器源码，可为 null
     * @param fragWithDefines 片元着色器源码，可为 null
     * @return 适配结果；若任一 stage 已是 Vulkan 语义则返回 null（调用方保留原始源码）
     */
    public static Result adapt(String vertWithDefines, String tescWithDefines,
            String teseWithDefines, String geomWithDefines, String fragWithDefines) {
        if (isNativeVulkan(vertWithDefines) || isNativeVulkan(tescWithDefines)
                || isNativeVulkan(teseWithDefines) || isNativeVulkan(geomWithDefines)
                || isNativeVulkan(fragWithDefines)) {
            return null;
        }
        if (vertWithDefines == null && tescWithDefines == null && teseWithDefines == null
                && geomWithDefines == null && fragWithDefines == null) {
            return null;
        }

        Result cached = ShaderAdapterDiskCache.load(vertWithDefines, tescWithDefines,
                teseWithDefines, geomWithDefines, fragWithDefines);
        if (cached != null) {
            return cached;
        }

        String vertCanonical = canonical(vertWithDefines, VK_SHADER_STAGE_VERTEX_BIT, "vert");
        String tescCanonical = canonical(tescWithDefines,
                VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT, "tesc");
        String teseCanonical = canonical(teseWithDefines,
                VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT, "tese");
        String geomCanonical = canonical(geomWithDefines, VK_SHADER_STAGE_GEOMETRY_BIT, "geom");
        String fragCanonical = canonical(fragWithDefines, VK_SHADER_STAGE_FRAGMENT_BIT, "frag");

        // C10 门控桥：glslang 预处理会吃掉未使用的 #define，marker 活不过 canonical。
        // 这里按【适配前文本】检测结果、重新拼入 canonical 尾部，让 normalize() 只依据
        // 自身输入文本分支——变体选择因此始终是磁盘缓存键输入的纯函数（spike Q2 禁令的
        // 实现形态：文本级差异，不是带外布尔参数）。
        if (vertCanonical != null && containsInstanceSsboMarker(vertWithDefines)) {
            vertCanonical = vertCanonical + "\n" + VulkanShaderNormalizer.INSTANCE_SSBO_MARKER_LINE;
        }
        if (fragCanonical != null && containsInstanceSsboMarker(fragWithDefines)) {
            fragCanonical = fragCanonical + "\n" + VulkanShaderNormalizer.INSTANCE_SSBO_MARKER_LINE;
        }

        VulkanShaderNormalizer.Result normalized = VulkanShaderNormalizer.normalize(
                vertCanonical, tescCanonical, teseCanonical, geomCanonical, fragCanonical);
        Result adapted = new Result(normalized.vertGlsl, normalized.tescGlsl,
                normalized.teseGlsl, normalized.geomGlsl, normalized.fragGlsl,
                normalized.uboMembers, normalized.pushConstantMembers,
                normalized.samplers, normalized.warnings);
        ShaderAdapterDiskCache.save(vertWithDefines, tescWithDefines, teseWithDefines,
                geomWithDefines, fragWithDefines, adapted);
        return adapted;
    }

    /**
     * C10 marker 检测（适配前文本侧）。与 {@code isNativeVulkan} 同一形态：纯文本谓词，
     * 结果只影响 canonical 后重新拼入的 marker 行 ⇒ 磁盘缓存键（含 *WithDefines）与
     * 变体输出保持一致。
     */
    private static boolean containsInstanceSsboMarker(String source) {
        return source != null && source.contains("#define "
                + VulkanShaderNormalizer.INSTANCE_SSBO_MARKER);
    }

    private static String canonical(String source, int stage, String label) {
        if (source == null) {
            return null;
        }
        return SpirvCrossGlsl.toVulkanGlsl(
                GlslToSpirv.compileOpenGl(withStageDefine(source, label), stage), label);
    }

    private static String withStageDefine(String source, String stage) {
        String macro;
        switch (stage) {
            case "vert":
                macro = "VERTEX_SHADER";
                break;
            case "tesc":
                macro = "TESSELATION_CONTROL_SHADER";
                break;
            case "tese":
                macro = "TESSELATION_EVALUATION_SHADER";
                break;
            case "geom":
                macro = "GEOMETRY_SHADER";
                break;
            case "frag":
            default:
                macro = "FRAGMENT_SHADER";
                break;
        }
        return "#define " + macro + " 1\n" + source;
    }
}
