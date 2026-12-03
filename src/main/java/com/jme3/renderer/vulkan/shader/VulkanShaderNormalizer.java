package com.jme3.renderer.vulkan.shader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * 把 SPIRV-Cross 输出的规范化 GLSL 改写为 Vulkan 合法的 GLSL。
 *
 * <p>输入特征（由 {@link SpirvCrossGlsl} 产生）：</p>
 * <ul>
 *   <li>已经没有 {@code #import}/{@code #ifdef}/宏，全部是扁平代码；</li>
 *   <li>非 opaque uniform 被输出成 {@code layout(location = N, set = 0) uniform TYPE name;}</li>
 *   <li>sampler 被输出成 {@code layout(location = N, set = 0, binding = 0) uniform sampler2D name;}
 *       （binding 全部为 0，互相冲突）</li>
 *   <li>stage 变量带自动分配的 {@code layout(location = N)}。</li>
 * </ul>
 *
 * <p>改写目标（ANGLE 式固定资源布局）：</p>
 * <ul>
 *   <li>{@code set = 0, binding = 0}：一个 UBO，成员为两个 stage 全部非 opaque uniform 的并集，
 *       按名字排序，保证 VS/FS 的 std140 布局完全一致；</li>
 *   <li>{@code set = 1, binding = N}：sampler，按名字排序；</li>
 *   <li>stage 变量按名字统一重编 location（顶点输入 / varying / 片元输出三个独立命名空间）。</li>
 * </ul>
 */
public final class VulkanShaderNormalizer {

    private static final Logger LOGGER = Logger.getLogger(VulkanShaderNormalizer.class.getName());

    public static final int UBO_SET = 0;
    public static final int UBO_BINDING = 0;
    public static final int SAMPLER_SET = 1;
    public static final String UBO_BLOCK_NAME = "VkDefaultUniforms";
    /** 每个对象都会变化的 uniform 所在的 push constant 块（无实例名，成员直接可用）。 */
    public static final String PUSH_CONSTANT_BLOCK_NAME = "VkPerObject";

    // ===== C10：Layer 3 per-object 切片实例化的 normalizer 分支（计划 §8.1/§8.3）=====
    /**
     * 门控 define。纪律（spike Q2 禁令）：变体必须是 <b>defines/源文本级</b> 差异——
     * 本 marker 由调用方拼进 vertDefines/fragDefines（进 {@code ShaderAdapterDiskCache}
     * 的哈希输入），normalize() 只按<b>自身输入文本</b>是否含 marker 分支，
     * 绝不接受带外布尔参数；注入发生在 {@code dropUnreferencedUniforms} 与
     * {@code partitionPushConstants} 之前（此处只置标志，改写都在两者之后的 emit）。
     */
    public static final String INSTANCE_SSBO_MARKER = "VULKAN_INSTANCE_SSBO";
    static final String INSTANCE_SSBO_MARKER_LINE = "#define " + INSTANCE_SSBO_MARKER + " 1\n";
    /** SSBO 块名（C12 的 descriptor 侧按它识别 union 实例缓冲）。 */
    public static final String INSTANCE_SSBO_BLOCK_NAME = "VkPerDrawInst";
    /** per-instance 数据 struct 名（块内以 runtime array 成员 {@code vkInstData[]} 引用）。 */
    public static final String INSTANCE_SSBO_STRUCT_NAME = "VkPerDrawInstData";
    /** 块内 runtime array 成员名：{@code vkInstData[]}，元素步长 = 256 对齐后的 slice 尺寸。 */
    public static final String INSTANCE_SSBO_VAR_NAME = "vkInstData";
    /** VS 写、FS 读的 flat int varying（Q2 判定唯一可行通道；glslang 在 FS 直读 gl_InstanceIndex 会拒）。 */
    public static final String INSTANCE_VARYING_NAME = "vkInstanceIndex";
    /** 块尾 padding 成员：把 std140 的 ArrayStride 抬到 CPU 侧 256B 对齐切片（不得改清单 #5）。 */
    public static final String INSTANCE_SSBO_PAD_NAME = "_vkInstPad";

    /**
     * marker 条目的<b>变体版本</b>（远端审阅修正）：变体的发射形态（块结构、pad 算术、宏
     * 形态）在后续 commit 里还会变，而 marker 变体没有独立的 SCHEMA 数字可抬——这个常量
     * 就是它的 schema，随 {@code maxVertexOutputComponents} 一起只进 marker 条目的磁盘键。
     * 历史：v1 = C10 首发射（block-instance 数组 + pad/4 算术）；v2 = 修正为
     * struct+数组成员形态、pad 按 std140 float[] 16B 步长；
     * v3 = C12 gpuSmoke 验证层修正：块声明加 {@code readonly}（NonWritable，否则
     * 需要 vertex/fragmentStoresAndAtomics 特性）。
     */
    public static final int INSTANCE_SSBO_VARIANT_VERSION = 3;

    /** 内部别名（现有引用点保持短名）。 */
    private static final String INSTANCE_PAD_NAME = INSTANCE_SSBO_PAD_NAME;
    /** flat int varying 的分量预算开销（Q2 成本项 1 按 4 计，对 Metal 打包保守）。 */
    private static final int INSTANCE_VARYING_COMPONENTS = 4;

    /**
     * Layer 3 flat-varying 预算（{@code maxVertexOutputComponents}，启动 caps 日志已打印）。
     * 默认取 Vulkan 规格保底 64 的保守值；VkContext 在设备创建后用真数覆盖。
     * 该值参与 emit 决策 ⇒ 必须进 adapter 磁盘缓存键（仅 marker 在场时，见
     * {@code ShaderAdapterDiskCache.cacheFile}），否则跨机预算不同会互供错变体。
     */
    private static volatile int maxVertexOutputComponents = 64;

    public static void setMaxVertexOutputComponents(int components) {
        maxVertexOutputComponents = Math.max(0, components);
    }

    public static int getMaxVertexOutputComponents() {
        return maxVertexOutputComponents;
    }

    /**
     * jME 的 per-object uniform（每个 Geometry 都不同）。
     *
     * <p>这些量从 UBO 里挪到 push constant 后，UBO 只剩“每帧/每材质”常量，
     * 于是同一材质的连续绘制可以复用同一个 UBO 切片和同一次描述符集绑定，
     * 每次绘制只剩下 {@code vkCmdPushConstants} + {@code vkCmdDrawIndexed}。</p>
     *
     * <p>C9 起也是 Layer 3 合并谓词 6 的跳过名单：同一 run 内这些成员<b>允许不同</b>
     * （它们正是实例数组要携带的数据），只有其余区段必须逐字节相同。public 以便
     * {@code AutoInstanceMergeRule} 引用同一份名单，避免两处漂移。</p>
     */
    public static final java.util.Set<String> PER_OBJECT_UNIFORMS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    "g_WorldMatrix",
                    "g_WorldViewMatrix",
                    "g_WorldViewProjectionMatrix",
                    "g_NormalMatrix",
                    "g_WorldNormalMatrix",
                    "g_WorldMatrixInverse",
                    "g_WorldMatrixInverseTranspose")));

    /** push constant 可用字节数（Vulkan 保证至少 128）。 */
    private static volatile int maxPushConstantBytes = 128;

    /**
     * 由 Vulkan 设备查询结果设置（{@code maxPushConstantsSize}）。
     *
     * @param bytes 设备支持的 push constant 字节数
     */
    public static void setMaxPushConstantBytes(int bytes) {
        maxPushConstantBytes = Math.max(0, bytes);
    }

    public static int getMaxPushConstantBytes() {
        return maxPushConstantBytes;
    }

    private VulkanShaderNormalizer() {
    }

    /** 改写结果。 */
    public static final class Result {
        public final String vertGlsl;
        public final String tescGlsl;
        public final String teseGlsl;
        public final String geomGlsl;
        public final String fragGlsl;
        public final List<String> uboMembers;
        public final List<String> pushConstantMembers;
        public final List<String> samplers;
        public final List<String> warnings;

        Result(String vertGlsl, String tescGlsl, String teseGlsl, String geomGlsl,
                String fragGlsl,
                List<String> uboMembers, List<String> pushConstantMembers,
                List<String> samplers, List<String> warnings) {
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

        @Override
        public String toString() {
            return "Result{uboMembers=" + uboMembers
                    + ", pushConstantMembers=" + pushConstantMembers
                    + ", samplers=" + samplers
                    + ", warnings=" + warnings + '}';
        }
    }

    /**
     * 兼容旧调用：只规范化顶点/片元两个 stage。
     */
    public static Result normalize(String vertCanonical, String fragCanonical) {
        return normalize(vertCanonical, null, null, null, fragCanonical);
    }

    /**
     * 同时规范化最多五个图形 stage：
     * Vertex → TessellationControl → TessellationEvaluation → Geometry → Fragment。
     *
     * @param vertCanonical 顶点着色器的规范化 GLSL，可为 null
     * @param tescCanonical 细分控制着色器的规范化 GLSL，可为 null
     * @param teseCanonical 细分求值着色器的规范化 GLSL，可为 null
     * @param geomCanonical 几何着色器的规范化 GLSL，可为 null
     * @param fragCanonical 片元着色器的规范化 GLSL，可为 null
     */
    public static Result normalize(String vertCanonical, String tescCanonical,
            String teseCanonical, String geomCanonical, String fragCanonical) {
        List<String> warnings = new ArrayList<>();
        Stage vert = (vertCanonical != null) ? parse(vertCanonical, "vert", warnings) : null;
        Stage tesc = (tescCanonical != null) ? parse(tescCanonical, "tesc", warnings) : null;
        Stage tese = (teseCanonical != null) ? parse(teseCanonical, "tese", warnings) : null;
        Stage geom = (geomCanonical != null) ? parse(geomCanonical, "geom", warnings) : null;
        Stage frag = (fragCanonical != null) ? parse(fragCanonical, "frag", warnings) : null;
        if (vert == null && tesc == null && tese == null && geom == null && frag == null) {
            throw new IllegalArgumentException("all stages are null");
        }

        // ---------------- UBO / sampler 资源并集 ----------------
        TreeMap<String, Decl> ubo = new TreeMap<>();
        TreeMap<String, Decl> samplerDecls = new TreeMap<>();
        mergeUniforms(vert, ubo, samplerDecls, warnings);
        mergeUniforms(tesc, ubo, samplerDecls, warnings);
        mergeUniforms(tese, ubo, samplerDecls, warnings);
        mergeUniforms(geom, ubo, samplerDecls, warnings);
        mergeUniforms(frag, ubo, samplerDecls, warnings);

        // ---------------- 剔除声明了但没人用的 uniform ----------------
        dropUnreferencedUniforms(ubo, bodies(vert, tesc, tese, geom, frag));

        // ---------------- per-object uniform 拆到 push constant ----------------
        // C10：实例 SSBO 变体跳过 PC 分区（spike C9 定稿项 3）——per-object 成员必须留在
        // 块里，它们正是 u[instance] 要携带的实例数组数据；一次实例化 draw 无法携带 N 份
        // push constant。
        TreeMap<String, Decl> pcDecls = new TreeMap<>();
        boolean instanceSsbo = wantsInstanceSsbo(vertCanonical, tescCanonical, teseCanonical,
                geomCanonical, fragCanonical, vert, frag, tesc, tese, geom, ubo, warnings);
        if (!instanceSsbo) {
            partitionPushConstants(ubo, pcDecls, warnings, bodies(vert, tesc, tese, geom, frag));
        }

        Map<String, Integer> samplerBindings = new LinkedHashMap<>();
        int binding = 0;
        for (String name : samplerDecls.keySet()) {
            samplerBindings.put(name, binding++);
        }

        // ---------------- location 重编号 ----------------
        Map<String, Integer> vertexInputs = new LinkedHashMap<>();
        Map<String, Integer> varyings = new LinkedHashMap<>();
        Map<String, Integer> fragOutputs = new LinkedHashMap<>();

        // 三个独立的 location 命名空间：顶点输入、stage 间 varying、片元输出。
        // 同一名字在 VS/TESC/TESE/GS/FS 中复用同一个 location。
        int varyingCursor = 0;
        if (vert != null) {
            assignLocations(vert.ins, vertexInputs, 0);
            varyingCursor = assignLocations(vert.outs, varyings, varyingCursor);
        }
        if (tesc != null) {
            varyingCursor = assignLocations(tesc.ins, varyings, varyingCursor);
            varyingCursor = assignLocations(tesc.outs, varyings, varyingCursor);
        }
        if (tese != null) {
            varyingCursor = assignLocations(tese.ins, varyings, varyingCursor);
            varyingCursor = assignLocations(tese.outs, varyings, varyingCursor);
        }
        if (geom != null) {
            varyingCursor = assignLocations(geom.ins, varyings, varyingCursor);
            varyingCursor = assignLocations(geom.outs, varyings, varyingCursor);
        }
        if (frag != null) {
            varyingCursor = assignLocations(frag.ins, varyings, varyingCursor);
            assignLocations(frag.outs, fragOutputs, 0);
        }
        // C10 flat-varying 通道：走同一条“按名字跨 stage 共享 location”的重编号机制，
        // 取全部真实 varying 之后的空闲 location（Q2 成本项 1：不得硬编码，真实起点是
        // 7/3/2 这类任意值）。
        int instanceLoc = -1;
        if (instanceSsbo) {
            instanceLoc = varyingCursor;
            varyings.put(INSTANCE_VARYING_NAME, instanceLoc);
        }

        // ---------------- 输出 ----------------
        String vertOut = vert != null
                ? emit(vert, ubo, pcDecls, samplerDecls, samplerBindings, vertexInputs, varyings,
                        warnings, instanceSsbo, instanceLoc)
                : null;
        String tescOut = tesc != null
                ? emit(tesc, ubo, pcDecls, samplerDecls, samplerBindings, varyings, varyings,
                        warnings, false, -1)
                : null;
        String teseOut = tese != null
                ? emit(tese, ubo, pcDecls, samplerDecls, samplerBindings, varyings, varyings,
                        warnings, false, -1)
                : null;
        String geomOut = geom != null
                ? emit(geom, ubo, pcDecls, samplerDecls, samplerBindings, varyings, varyings,
                        warnings, false, -1)
                : null;
        String fragOut = frag != null
                ? emit(frag, ubo, pcDecls, samplerDecls, samplerBindings, varyings, fragOutputs,
                        warnings, instanceSsbo, instanceLoc)
                : null;

        // VS 的实例号赋值：emit 之后对最终文本做一次确定性手术——
        // “void main(” 的第一个 '{' 后插一行。canonical 输出必有 main
        // （wantsInstanceSsbo 预检），SPIRV-Cross 的写法固定为 "void main()\n{"。
        if (instanceSsbo && vertOut != null) {
            vertOut = injectInstanceWrite(vertOut);
        }

        List<String> uboMembers = new ArrayList<>();
        for (Decl d : ubo.values()) {
            uboMembers.add(d.text());
        }
        List<String> pcMembers = new ArrayList<>();
        for (Decl d : pcDecls.values()) {
            pcMembers.add(d.text());
        }
        if (!warnings.isEmpty()) {
            LOGGER.warning("Shader normalization warnings: " + warnings);
        }
        return new Result(vertOut, tescOut, teseOut, geomOut, fragOut,
                uboMembers, pcMembers, new ArrayList<>(samplerDecls.keySet()), warnings);
    }

    @SuppressWarnings("unchecked")
    private static List<String>[] bodies(Stage... stages) {
        List<String>[] result = new List[stages.length];
        for (int i = 0; i < stages.length; i++) {
            result[i] = stages[i] != null ? stages[i].body : null;
        }
        return result;
    }

    /**
     * 剔除声明了但没有任何阶段引用的 uniform。
     *
     * <p>glslang 不会裁剪未使用的 global uniform，而 jME 的 {@code Common/ShaderLib/*.glsl}
     * 会为可选特性声明 {@code g_WorldMatrix} / {@code g_NormalMatrix} 等。这些成员若继续留在
     * union UBO 里，就占着偏移并且每次 draw 都被打包一次，而着色器根本不会读取
     * （Unshaded 实测 10 个成员里有 5 个是死的，白写 64 个 float）。
     * GL 后端靠 {@code glGetUniformLocation == -1} 天然跳过，这里必须显式裁掉。</p>
     *
     * <p>判定用 {@link #isReferenced}（词边界匹配，基于预处理后的 stage 代码），
     * 与 {@code partitionPushConstants} 一致：只会多保留、不会误删。</p>
     */
    @SafeVarargs
    private static void dropUnreferencedUniforms(TreeMap<String, Decl> ubo,
            List<String>... bodies) {
        if (ubo.isEmpty()) {
            return;
        }
        List<String> drop = null;
        int kept = 0;
        for (Map.Entry<String, Decl> e : ubo.entrySet()) {
            if (isReferenced(e.getKey(), bodies)) {
                kept++;
            } else {
                if (drop == null) {
                    drop = new ArrayList<>(4);
                }
                drop.add(e.getKey());
            }
        }
        // 不能把 UBO 块裁空（GLSL 不允许空块），否则整条 per-draw UBO 绑定 / 切片路径都会消失。
        // 真遇到“一个都没用到”的 shader（例如 shader-nodes 生成的极简 stage）就原样保留。
        if (drop == null || kept == 0) {
            return;
        }
        for (String name : drop) {
            ubo.remove(name);
        }
        if (LOGGER.isLoggable(java.util.logging.Level.FINE)) {
            LOGGER.fine("dropped unused uniforms from UBO: " + drop);
        }
    }

    /**
     * 把 {@link #PER_OBJECT_UNIFORMS} 从 UBO 移到 push constant。
     *
     * <p>只有整组都能放下时才移动（要么全进 push constant，要么全部留在 UBO），
     * 避免出现“一半 push constant 一半 UBO”的半吊子布局。</p>
     */
    @SafeVarargs
    private static void partitionPushConstants(TreeMap<String, Decl> ubo,
            TreeMap<String, Decl> pcDecls, List<String> warnings,
            List<String>... bodies) {
        int limit = maxPushConstantBytes;
        if (limit <= 0) {
            return;
        }
        List<String> move = new ArrayList<>();
        int offset = 0;
        for (Map.Entry<String, Decl> e : ubo.entrySet()) {
            Decl d = e.getValue();
            if (!PER_OBJECT_UNIFORMS.contains(d.name) || d.sampler) {
                continue;
            }
            // 声明了但没在代码里用到（glslang 不裁剪未使用 uniform）→ 留在 UBO，
            // 不占 push constant 预算。
            if (!isReferenced(d.name, bodies)) {
                continue;
            }
            if (!d.arraySuffix.isEmpty()) {
                // 数组型 per-object uniform（骨骼矩阵等）体积不可控，整组留在 UBO。
                return;
            }
            int align = std430Align(d.type);
            int size = std430Size(d.type);
            if (align <= 0 || size <= 0) {
                return;
            }
            offset = roundUp(offset, align) + size;
            move.add(d.name);
        }
        if (move.isEmpty()) {
            return;
        }
        if (offset > limit) {
            // 正常回退：per-object 数据留在 UBO 里即可，不算问题。
            LOGGER.fine("per-object uniforms need " + offset
                    + " bytes of push constants (limit " + limit + "), keeping them in the UBO");
            return;
        }
        for (String name : move) {
            pcDecls.put(name, ubo.remove(name));
        }
    }

    /** 判断标识符是否真的出现在任意 stage 代码里（按词边界匹配）。 */
    @SafeVarargs
    private static boolean isReferenced(String name, List<String>... bodies) {
        if (bodies == null) {
            return false;
        }
        for (List<String> body : bodies) {
            if (isReferencedInBody(name, body)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReferencedInBody(String name, List<String> body) {
        if (body == null) {
            return false;
        }
        int nameLength = name.length();
        for (String line : body) {
            int from = 0;
            while (true) {
                int idx = line.indexOf(name, from);
                if (idx < 0) {
                    break;
                }
                boolean leftOk = idx == 0 || !isIdentifierChar(line.charAt(idx - 1));
                int end = idx + nameLength;
                boolean rightOk = end >= line.length() || !isIdentifierChar(line.charAt(end));
                if (leftOk && rightOk) {
                    return true;
                }
                from = idx + 1;
            }
        }
        return false;
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int roundUp(int value, int align) {
        if (align <= 1) {
            return value;
        }
        return ((value + align - 1) / align) * align;
    }

    /** std430 对齐（对本后端用到的类型足够精确）。 */
    private static int std430Align(String type) {
        switch (baseType(type)) {
            case "float":
            case "double":
            case "int":
            case "uint":
            case "bool":
            case "dvec2":
            case "vec2":
            case "ivec2":
            case "uvec2":
            case "bvec2":
                return 8;
            case "vec3":
            case "vec4":
            case "ivec3":
            case "ivec4":
            case "uvec3":
            case "uvec4":
            case "bvec3":
            case "bvec4":
            case "dvec3":
            case "dvec4":
            case "mat2":
            case "mat2x2":
            case "mat3":
            case "mat3x3":
            case "mat4":
            case "mat4x4":
            case "mat2x3":
            case "mat2x4":
            case "mat3x2":
            case "mat3x4":
            case "mat4x2":
            case "mat4x3":
                return 16;
            default:
                return -1;
        }
    }

    /** std430 大小（不含数组）。 */
    private static int std430Size(String type) {
        switch (baseType(type)) {
            case "float":
            case "int":
            case "uint":
            case "bool":
                return 4;
            case "double":
            case "vec2":
            case "ivec2":
            case "uvec2":
            case "bvec2":
                return 8;
            case "dvec2":
                return 16;
            case "vec3":
            case "ivec3":
            case "uvec3":
            case "bvec3":
                return 12;
            case "vec4":
            case "ivec4":
            case "uvec4":
            case "bvec4":
                return 16;
            case "dvec3":
            case "dvec4":
                return 32;
            case "mat2":
            case "mat2x2":
                return 16;
            case "mat3":
            case "mat3x3":
                return 48;
            case "mat4":
            case "mat4x4":
                return 64;
            default:
                return -1;
        }
    }

    private static String baseType(String type) {
        int bracket = type.indexOf('[');
        return bracket >= 0 ? type.substring(0, bracket) : type;
    }

    private static void mergeUniforms(Stage stage, Map<String, Decl> ubo,
            Map<String, Decl> samplers, List<String> warnings) {
        if (stage == null) {
            return;
        }
        for (Decl d : stage.uniforms.values()) {
            if (d.sampler) {
                samplers.putIfAbsent(d.name, d);
                continue;
            }
            Decl existing = ubo.get(d.name);
            if (existing == null) {
                ubo.put(d.name, d);
            } else if (!existing.type.equals(d.type) || !existing.arraySuffix.equals(d.arraySuffix)) {
                warnings.add("uniform type mismatch across stages: " + d.name
                        + " (" + existing.text() + " vs " + d.text() + ")");
            }
        }
    }

    private static int assignLocations(List<IfaceDecl> decls, Map<String, Integer> locations, int cursor) {
        if (decls == null) {
            return cursor;
        }
        for (IfaceDecl d : decls) {
            if (locations.containsKey(d.name)) {
                continue;
            }
            locations.put(d.name, cursor);
            cursor += d.locationWidth();
        }
        return cursor;
    }

    private static String emit(Stage stage,
            Map<String, Decl> ubo,
            Map<String, Decl> pcDecls,
            Map<String, Decl> samplerDecls,
            Map<String, Integer> samplerBindings,
            Map<String, Integer> inLocations,
            Map<String, Integer> outLocations,
            List<String> warnings,
            boolean instanceSsbo,
            int instanceLoc) {
        List<String> header = new ArrayList<>();
        header.add("#version 450");
        header.addAll(stage.extensions);

        StringBuilder resourceBlock = new StringBuilder(512);
        if (instanceSsbo && !ubo.isEmpty()) {
            // C10 union 块改写（spike 地图行 3a）：std140 buffer + runtime-sized 实例数组 +
            // 成员 #define 注入。成员顺序/偏移与 uniform 变体完全一致（同一 ubo TreeMap），
            // 尾块 pad 把 ArrayStride 抬到 256 对齐切片——偏移等式由
            // ShaderPipelineTest 的 define-on/off 用例钉住。
            emitInstanceSsboBlock(stage, resourceBlock, ubo, instanceLoc);
        } else if (!ubo.isEmpty()) {
            resourceBlock.append("layout(set = ").append(UBO_SET)
                    .append(", binding = ").append(UBO_BINDING)
                    .append(") uniform ").append(UBO_BLOCK_NAME).append(" {\n");
            for (Decl d : ubo.values()) {
                resourceBlock.append("    ").append(d.text()).append(";\n");
            }
            resourceBlock.append("};\n");
        }
        for (Map.Entry<String, Integer> e : samplerBindings.entrySet()) {
            Decl d = samplerDecls.get(e.getKey());
            if (d == null) {
                continue;
            }
            resourceBlock.append("layout(set = ").append(SAMPLER_SET)
                    .append(", binding = ").append(e.getValue()).append(") uniform ")
                    .append(d.type).append(' ').append(d.name).append(d.arraySuffix).append(";\n");
        }
        // 无实例名的 push constant 块：成员在全局作用域，shader 正文无需改写。
        if (!pcDecls.isEmpty()) {
            resourceBlock.append("layout(push_constant) uniform ").append(PUSH_CONSTANT_BLOCK_NAME)
                    .append(" {\n");
            for (Decl d : pcDecls.values()) {
                resourceBlock.append("    ").append(d.text()).append(";\n");
            }
            resourceBlock.append("};\n");
        }

        int insertAt = findInsertionIndex(stage);

        StringBuilder out = new StringBuilder(8192);
        for (String line : header) {
            out.append(line).append('\n');
        }
        for (int i = 0; i < insertAt; i++) {
            out.append(stage.body.get(i)).append('\n');
        }
        if (resourceBlock.length() > 0) {
            out.append(resourceBlock);
        }
        for (int i = insertAt; i < stage.body.size(); i++) {
            IfaceDecl iface = stage.ifaceByLine.get(i);
            if (iface == null) {
                out.append(stage.body.get(i)).append('\n');
                continue;
            }
            Map<String, Integer> table = "in".equals(iface.direction) ? inLocations : outLocations;
            Integer location = table.get(iface.name);
            if (location == null) {
                warnings.add("missing location for " + stage.name + " " + iface.direction
                        + " " + iface.name);
                out.append(stage.body.get(i)).append('\n');
                continue;
            }
            out.append("layout(location = ").append(location).append(") ");
            if (!iface.qualifiers.isEmpty()) {
                out.append(iface.qualifiers);
            }
            out.append(iface.direction).append(' ').append(iface.type).append(' ')
                    .append(iface.name).append(iface.arraySuffix).append(";\n");
        }
        return out.toString();
    }

    /**
     * 资源声明需要插在所有顶层 struct 定义之后（UBO 成员可能引用 struct 类型）。
     *
     * <p>SPIRV-Cross 可能把 "{@code struct Name}" 与 "{@code {}" 分成两行，
     * 因此这里必须找到左大括号所在行再累计深度。</p>
     */
    private static int findInsertionIndex(Stage stage) {
        int index = 0;
        int depth = 0;
        for (int i = 0; i < stage.body.size(); i++) {
            String trimmed = stage.body.get(i).trim();
            if (depth == 0 && trimmed.startsWith("struct")) {
                int j = i;
                while (j < stage.body.size() && stage.body.get(j).indexOf('{') < 0) {
                    j++;
                }
                if (j >= stage.body.size()) {
                    break;
                }
                depth += braceDelta(stage.body.get(j));
                j++;
                while (depth > 0 && j < stage.body.size()) {
                    depth += braceDelta(stage.body.get(j));
                    j++;
                }
                index = j;
                i = j - 1;
            }
        }
        return index;
    }

    // ==================================================================
    // 解析
    // ==================================================================

    private static Stage parse(String glsl, String name, List<String> warnings) {
        Stage stage = new Stage(name);
        int depth = 0;
        for (String raw : glsl.split("\n", -1)) {
            String trimmed = raw.trim();
            boolean topLevel = depth == 0 && !trimmed.startsWith("}");

            if (topLevel && trimmed.startsWith("#version")) {
                continue;
            }
            if (topLevel && trimmed.startsWith("#extension")) {
                stage.extensions.add(trimmed);
                continue;
            }
            if (topLevel && (trimmed.startsWith("layout(") || trimmed.startsWith("uniform "))) {
                if (handleGlobalDeclaration(stage, raw, trimmed, warnings)) {
                    continue;
                }
            }

            stage.body.add(raw);
            depth += braceDelta(raw);
        }
        return stage;
    }

    private static boolean handleGlobalDeclaration(Stage stage, String raw, String trimmed,
            List<String> warnings) {
        if (trimmed.startsWith("uniform ")) {
            Decl decl = parseUniform(trimmed.substring("uniform ".length()), warnings);
            if (decl != null) {
                stage.uniforms.put(decl.name, decl);
                return true;
            }
            return false;
        }

        int close = trimmed.indexOf(')');
        if (close < 0 || close + 1 >= trimmed.length()) {
            if (trimmed.contains(" uniform ")) {
                warnings.add("unparsed global declaration: " + trimmed);
            }
            return false;
        }
        String rest = trimmed.substring(close + 1).trim();
        if (rest.startsWith("uniform ")) {
            Decl decl = parseUniform(rest.substring("uniform ".length()), warnings);
            if (decl != null) {
                stage.uniforms.put(decl.name, decl);
                return true;
            }
            warnings.add("unparsed uniform declaration: " + trimmed);
            return false;
        }

        IfaceDecl iface = parseInterface(rest);
        if (iface == null) {
            if (rest.contains(" uniform ")) {
                warnings.add("unparsed global declaration: " + trimmed);
            }
            return false;
        }
        stage.body.add(raw);
        stage.ifaceByLine.put(stage.body.size() - 1, iface);
        if ("in".equals(iface.direction)) {
            stage.ins.add(iface);
        } else {
            stage.outs.add(iface);
        }
        return true;
    }

    private static Decl parseUniform(String declaration, List<String> warnings) {
        String[] tokens = declaration.trim().split("\\s+");
        int i = 0;
        while (i < tokens.length && isPrecision(tokens[i])) {
            i++;
        }
        if (i + 1 >= tokens.length) {
            warnings.add("cannot parse uniform: " + declaration);
            return null;
        }
        String type = tokens[i];
        String nameAndArray = tokens[i + 1];
        String suffix = "";
        int bracket = nameAndArray.indexOf('[');
        if (bracket >= 0) {
            suffix = stripTerminator(nameAndArray.substring(bracket));
            nameAndArray = nameAndArray.substring(0, bracket);
        }
        String name = stripTerminator(nameAndArray);
        if (name.isEmpty()) {
            return null;
        }
        boolean sampler = type.startsWith("sampler");
        if (!sampler && (type.startsWith("image") || type.startsWith("iimage")
                || type.startsWith("uimage") || type.startsWith("subpassInput"))) {
            warnings.add("opaque non-sampler uniform is not supported by the adapter: " + declaration);
        }
        return new Decl(type, name, suffix, sampler);
    }

    private static IfaceDecl parseInterface(String declaration) {
        String[] tokens = declaration.trim().split("\\s+");
        int i = 0;
        StringBuilder qualifiers = new StringBuilder();
        while (i < tokens.length && isInterfaceQualifier(tokens[i])) {
            qualifiers.append(tokens[i]).append(' ');
            i++;
        }
        if (i + 2 >= tokens.length) {
            return null;
        }
        String direction = tokens[i];
        if (!"in".equals(direction) && !"out".equals(direction)) {
            return null;
        }
        i++;
        while (i < tokens.length && isPrecision(tokens[i])) {
            i++;
        }
        if (i + 1 >= tokens.length) {
            return null;
        }
        String type = tokens[i];
        String nameAndArray = tokens[i + 1];
        String suffix = "";
        int bracket = nameAndArray.indexOf('[');
        if (bracket >= 0) {
            suffix = stripTerminator(nameAndArray.substring(bracket));
            nameAndArray = nameAndArray.substring(0, bracket);
        }
        String name = stripTerminator(nameAndArray);
        if (name.isEmpty()) {
            return null;
        }
        return new IfaceDecl(direction, qualifiers.toString(), type, name, suffix);
    }

    private static String stripTerminator(String value) {
        String result = value;
        int semicolon = result.indexOf(';');
        if (semicolon >= 0) {
            result = result.substring(0, semicolon);
        }
        return result.trim();
    }

    /**
     * C10 门控判定（纯输入函数，缓存安全的唯一形态）：marker 必须出现在 vert 与 frag
     * 的规范化输入文本里（由 {@code VulkanShaderAdapter.adapt} 在 canonical 前检测、
     * canonical 后重新拼入——见 adapt() 的注释），且管线不含 TCS/TES/GS（Q3/§8.4 谓词 9）、
     * 块非空（GLSL 禁空块）、成员类型全部可 std140 静态估算、VS 存在 {@code void main(}
     * （flat 通道赋值点）、varying 分量预算足够（Q2 成本项 1，超限记 WARNING 回退 uniform
     * 路径——不得静默）。任何一条不满足 ⇒ 返回 false ⇒ 输出与今日逐字节一致。
     */
    private static boolean wantsInstanceSsbo(String vertCanonical, String tescCanonical,
            String teseCanonical, String geomCanonical, String fragCanonical,
            Stage vert, Stage frag, Stage tesc, Stage tese, Stage geom,
            TreeMap<String, Decl> ubo, List<String> warnings) {
        if (vertCanonical == null || fragCanonical == null
                || !vertCanonical.contains(INSTANCE_SSBO_MARKER_LINE.trim())
                || !fragCanonical.contains(INSTANCE_SSBO_MARKER_LINE.trim())) {
            return false;
        }
        if (tesc != null || tese != null || geom != null) {
            warnings.add("[instanceSsbo] marker ignored: pipeline has TCS/TES/GS stages"
                    + " (spike Q3: such pipelines never merge and keep the union UBO path)");
            return false;
        }
        if (ubo.isEmpty()) {
            warnings.add("[instanceSsbo] marker ignored: union block would be empty"
                    + " (GLSL forbids empty interface blocks)");
            return false;
        }
        for (Decl d : ubo.values()) {
            if (INSTANCE_VARYING_NAME.equals(d.name) || INSTANCE_PAD_NAME.equals(d.name)
                    || "VkInstIdx".equals(d.name)
                    || INSTANCE_SSBO_VAR_NAME.equals(d.name)
                    || INSTANCE_SSBO_STRUCT_NAME.equals(d.name)) {
                warnings.add("[instanceSsbo] marker ignored: member name collision with " + d.name);
                return false;
            }
        }
        if (std140BlockEnd(ubo.values()) < 0) {
            warnings.add("[instanceSsbo] marker ignored: union member type outside the"
                    + " std140 static estimator (keeping the union UBO path)");
            return false;
        }
        if (!vertCanonical.contains("void main(") && !vertCanonical.contains("void main (")) {
            warnings.add("[instanceSsbo] marker ignored: no 'void main(' in canonical VS"
                    + " (cannot inject the flat instance-index write)");
            return false;
        }
        // 分量预算：instanceLoc 覆盖 VS/FS 全部 varying 槽位，按每槽 4 分量保守计
        // （Q2 成本项 1 的 flat int = 4 分量）。
        int projectedComponents = 0; // instanceLoc 尚未分配，这里按真实 varying 全集保守估算
        for (IfaceDecl d : vert.outs) {
            projectedComponents += d.locationWidth() * 4;
        }
        for (IfaceDecl d : frag.ins) {
            boolean shared = false;
            for (IfaceDecl o : vert.outs) {
                if (o.name.equals(d.name)) {
                    shared = true;
                    break;
                }
            }
            if (!shared) {
                projectedComponents += d.locationWidth() * 4;
            }
        }
        if (projectedComponents + INSTANCE_VARYING_COMPONENTS > maxVertexOutputComponents) {
            warnings.add("[instanceSsbo] SKIPPED (visible): vertex outputs need "
                    + projectedComponents + " + " + INSTANCE_VARYING_COMPONENTS
                    + " components > maxVertexOutputComponents=" + maxVertexOutputComponents
                    + "; keeping the union UBO path (draws of this program never merge)");
            LOGGER.warning("[instanceSsbo] varying budget exceeded ("
                    + projectedComponents + "+" + INSTANCE_VARYING_COMPONENTS + " > "
                    + maxVertexOutputComponents + "); variant disabled for this program");
            return false;
        }
        return true;
    }

    /**
     * std140 静态估算：块成员顺序末尾偏移；任何不可识别的类型返回 -1（变体整体拒绝）。
     * 数组规则（std140 #7/#9，实测钉死于本文件 C10 用例）：元素步长 roundUp(elem,align)→16
     * 的倍数，且 <b>数组自身的块内对齐 = 该步长（≥16）</b>——float[43] 不但 4 对齐。
     */
    private static int std140BlockEnd(Iterable<Decl> members) {
        int offset = 0;
        for (Decl d : members) {
            int size = std140Size(d.type);
            int align = std140Align(d.type);
            if (size <= 0 || align <= 0) {
                return -1;
            }
            if (!d.arraySuffix.isEmpty()) {
                int count = parseArrayLength(d.arraySuffix);
                if (count <= 0) {
                    return -1; // 多维/运行时数组成员：估算面外，拒绝变体
                }
                int elem = (size + align - 1) / align * align;
                int stride = Math.max(16, (elem + 15) / 16 * 16);
                size = stride * count;
                align = Math.max(align, 16); // 数组块内对齐 = 元素对齐，至少 vec4
            }
            offset = (offset + align - 1) / align * align;
            offset += size;
        }
        return offset;
    }

    /** 唯一的 {@code [N]} 定长数组后缀解析；{@code []}/{@code [N][M]}/非数字 → -1。 */
    private static int parseArrayLength(String suffix) {
        if (suffix == null) {
            return -1;
        }
        if (suffix.indexOf(']', suffix.indexOf(']') + 1) >= 0) {
            return -1; // 第二个 ']' 存在 = 多维
        }
        int open = suffix.indexOf('[');
        int close = suffix.indexOf(']');
        if (open < 0 || close < 0 || close <= open + 1) {
            return -1;
        }
        try {
            return Integer.parseInt(suffix.substring(open + 1, close).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** std140 分量大小（jME union 块出现过的标量/向量/矩阵；未知 → -1）。 */
    private static int std140Size(String type) {
        switch (type) {
            case "float": case "int": case "uint": case "bool":
                return 4;
            case "vec2": case "ivec2": case "uvec2": case "bvec2":
                return 8;
            case "vec3": case "ivec3": case "uvec3": case "bvec3":
                return 12;
            case "vec4": case "ivec4": case "uvec4": case "bvec4":
                return 16;
            case "mat2": case "mat2x2":
                return 32;
            case "mat3": case "mat3x3":
                return 48;
            case "mat4": case "mat4x4":
                return 64;
            default:
                return -1;
        }
    }

    /** std140 基对齐（vec3/mat 都到 16；未知 → -1，与 {@link #std140Size} 同域）。 */
    private static int std140Align(String type) {
        switch (type) {
            case "float": case "int": case "uint": case "bool":
                return 4;
            case "vec2": case "ivec2": case "uvec2": case "bvec2":
                return 8;
            case "vec3": case "vec4":
            case "ivec3": case "ivec4": case "uvec3": case "uvec4":
            case "bvec3": case "bvec4":
            case "mat2": case "mat2x2": case "mat3": case "mat3x3":
            case "mat4": case "mat4x4":
                return 16;
            default:
                return -1;
        }
    }

    /**
     * 发射实例 SSBO 变体（spike 地图行 3a）。形态选的是 GPU particle 的标准写法：
     * <b>struct + 块内 runtime array 成员</b>，不是 block instance 数组（{@code } vkInsts[];}）——
     * 后者被 glslang Vulkan 语义按“arrayed buffer block 的动态索引”处理，要求
     * {@code GL_EXT_nonuniform_qualifier}（C10 首测实测报 error: 'variable index'），
     * 而“块内数组成员”是 StorageBuffer 数据数组的常规动态索引，核心合法、零扩展。
     * 匿名块 ⇒ 成员 {@code vkInstData[]} 直接进全局作用域，实例寻址 {@code vkInstData[i].member}。
     * 顺序是硬约束：<b>成员宏必须排在 struct/块声明之后</b>——若反过来，声明行会被同名宏
     * 展开成非法代码；正文引用在宏之后，展开为 {@code vkInstData[VkInstIdx].member}，
     * 源文本本身不改（§8.1 第 3 条）。
     */
    private static void emitInstanceSsboBlock(Stage stage, StringBuilder rb,
            Map<String, Decl> ubo, int instanceLoc) {
        boolean isVert = "vert".equals(stage.name);
        int end = std140BlockEnd(ubo.values());
        // pad 是 float[N]：std140 下自身 16B 对齐、每元素步长 16B（不是 4B——C10 实测教训，
        // 见 ShaderPipelineTest.instanceSsboVariantKeepsTheUnionOffsetTable 的偏移断言）。
        int padStart = (end + 15) / 16 * 16;
        int aligned = Math.max(256, (padStart + 255) & ~255);
        int padUnits = (aligned - padStart) / 16;

        rb.append("struct ").append(INSTANCE_SSBO_STRUCT_NAME).append(" {\n");
        for (Decl d : ubo.values()) {
            rb.append("    ").append(d.text()).append(";\n");
        }
        if (padUnits > 0) {
            // 尾块 pad：把 struct 的 std140 ArrayStride 从 roundUp(end,16) 抬到 CPU 侧的
            // 256B 切片——实例寻址 vkInstData[i] 的字节步长必须与 CPU 写入完全一致。
            rb.append("    float ").append(INSTANCE_PAD_NAME).append('[')
                    .append(padUnits).append("];\n");
        }
        rb.append("};\n");
        // readonly（gpuSmoke 验证层实测教训）：GLSL 的 buffer 块默认 writable，
        // VS/FS 读可写 SSBO 需要 vertexPipelineStoresAndAtomics / fragmentStoresAndAtomics
        // 设备特性（我们按「支持才启用」没有开它）——`readonly` 映射到 SPIR-V
        // NonWritable，既合语义（实例数组只读）又零特性依赖。
        rb.append("layout(std140, set = ").append(UBO_SET)
                .append(", binding = ").append(UBO_BINDING)
                .append(") readonly buffer ").append(INSTANCE_SSBO_BLOCK_NAME).append(" {\n")
                .append("    ").append(INSTANCE_SSBO_STRUCT_NAME).append(' ')
                .append(INSTANCE_SSBO_VAR_NAME).append("[];\n")
                .append("};\n");

        rb.append("layout(location = ").append(instanceLoc)
                .append(") flat ").append(isVert ? "out " : "in ")
                .append("int ").append(INSTANCE_VARYING_NAME).append(";\n");
        rb.append("#define VkInstIdx ")
                .append(isVert ? "gl_InstanceIndex" : INSTANCE_VARYING_NAME).append('\n');
        for (Decl d : ubo.values()) {
            rb.append("#define ").append(d.name).append(' ')
                    .append(INSTANCE_SSBO_VAR_NAME).append("[VkInstIdx].").append(d.name).append('\n');
        }
    }

    /** VS main 序言注入：确定性文本手术，把实例号写进 flat varying。 */
    private static String injectInstanceWrite(String vertGlsl) {
        int m = vertGlsl.indexOf("void main(");
        if (m < 0) {
            m = vertGlsl.indexOf("void main (");
        }
        if (m < 0) {
            return vertGlsl; // wantsInstanceSsbo 已预检；防御性原样返回
        }
        int b = vertGlsl.indexOf('{', m);
        if (b < 0) {
            return vertGlsl;
        }
        return vertGlsl.substring(0, b + 1)
                + "\n    " + INSTANCE_VARYING_NAME + " = int(gl_InstanceIndex);"
                + vertGlsl.substring(b + 1);
    }

    private static boolean isPrecision(String token) {
        return "highp".equals(token) || "mediump".equals(token) || "lowp".equals(token);
    }

    private static boolean isInterfaceQualifier(String token) {
        switch (token) {
            case "flat":
            case "smooth":
            case "noperspective":
            case "centroid":
            case "sample":
            case "patch":
            case "invariant":
                return true;
            default:
                return false;
        }
    }

    private static int braceDelta(String line) {
        int delta = 0;
        int i = 0;
        int length = line.length();
        while (i < length) {
            char c = line.charAt(i);
            if (c == '/' && i + 1 < length) {
                char next = line.charAt(i + 1);
                if (next == '/') {
                    break;
                }
                if (next == '*') {
                    int end = line.indexOf("*/", i + 2);
                    if (end < 0) {
                        break;
                    }
                    i = end + 2;
                    continue;
                }
            }
            if (c == '{') {
                delta++;
            } else if (c == '}') {
                delta--;
            }
            i++;
        }
        return delta;
    }

    // ==================================================================
    // 数据结构
    // ==================================================================

    private static final class Stage {
        final String name;
        final List<String> extensions = new ArrayList<>();
        final List<String> body = new ArrayList<>();
        final Map<Integer, IfaceDecl> ifaceByLine = new LinkedHashMap<>();
        final Map<String, Decl> uniforms = new LinkedHashMap<>();
        final List<IfaceDecl> ins = new ArrayList<>();
        final List<IfaceDecl> outs = new ArrayList<>();

        Stage(String name) {
            this.name = name;
        }
    }

    private static final class Decl {
        final String type;
        final String name;
        final String arraySuffix;
        final boolean sampler;

        Decl(String type, String name, String arraySuffix, boolean sampler) {
            this.type = type;
            this.name = name;
            this.arraySuffix = arraySuffix;
            this.sampler = sampler;
        }

        String text() {
            return type + " " + name + arraySuffix;
        }
    }

    private static final class IfaceDecl {
        final String direction;
        final String qualifiers;
        final String type;
        final String name;
        final String arraySuffix;

        IfaceDecl(String direction, String qualifiers, String type, String name, String arraySuffix) {
            this.direction = direction;
            this.qualifiers = qualifiers;
            this.type = type;
            this.name = name;
            this.arraySuffix = arraySuffix;
        }

        int locationWidth() {
            int perElement;
            switch (type) {
                case "mat2":
                case "dmat2":
                    perElement = 2;
                    break;
                case "mat3":
                case "dmat3":
                    perElement = 3;
                    break;
                case "mat4":
                case "dmat4":
                    perElement = 4;
                    break;
                default:
                    perElement = 1;
                    break;
            }
            int elements = 1;
            if (arraySuffix.length() > 2) {
                try {
                    elements = Integer.parseInt(arraySuffix.substring(1, arraySuffix.length() - 1));
                } catch (NumberFormatException ignored) {
                    elements = 1;
                }
            }
            return perElement * elements;
        }
    }
}
