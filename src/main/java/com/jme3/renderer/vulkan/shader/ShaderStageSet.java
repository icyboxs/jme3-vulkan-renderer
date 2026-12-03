package com.jme3.renderer.vulkan.shader;

/**
 * 一个图形管线实际使用的 shader stage 集合。
 *
 * <p>Vulkan 1.0 图形管线最多包含五个可编程阶段：
 * {@code Vertex → TessellationControl → TessellationEvaluation → Geometry → Fragment}。
 * 其中 TCS/TES 必须成对出现，GS 可选。本类只保存源码和哈希，不保存 jME 的 defines；
 * defines 已在 {@link ShaderSourceExtractor} 里展开。</p>
 */
public final class ShaderStageSet {

    public final String vert;
    public final String tesc;
    public final String tese;
    public final String geom;
    public final String frag;

    public final int vertHash;
    public final int tescHash;
    public final int teseHash;
    public final int geomHash;
    public final int fragHash;

    /**
     * C11（候选 14 的定案形态）：VS 源码是否<b>用户自己</b>引用 {@code gl_InstanceIndex}/
     * {@code gl_BaseInstance}（合并后它们的值从恒 0 变成 0..N-1，任何依赖它的输出都会错位）。
     * 一次构造期扫描、per-draw 只读标志——源文本可达几十 KB，逐 draw 扫描不可接受。
     *
     * <p>{@code VULKAN_INSTANCE_SSBO} 变体注入的两行（{@code #define VkInstIdx
     * gl_InstanceIndex} 与 {@code vkInstanceIndex = int(gl_InstanceIndex);}）按精确前缀
     * 排除；其余任何出现都算用户引用。</p>
     *
     * <p>数据驱动的顶点位移（ShaderNode WorldPositionOffset）<b>不需要</b>单独谓词：位移
     * 读的是 uniform，而 uniform 在实例数组里逐实例解析（u[inst]），合并路径与逐 draw 路径
     * 算出的位移天然一致；材质间不同的位移值已被谓词 6（材质级区段逐字节相同）拦截。
     * 这正是 spike 附录 B「UE 需要 WPO 谓词而我们不一定」的差异化结论的落地。</p>
     */
    public final boolean usesInstanceBuiltin;

    public ShaderStageSet(String vert, String tesc, String tese, String geom, String frag,
            int vertHash, int tescHash, int teseHash, int geomHash, int fragHash) {
        this.vert = vert;
        this.tesc = tesc;
        this.tese = tese;
        this.geom = geom;
        this.frag = frag;
        this.vertHash = vertHash;
        this.tescHash = tescHash;
        this.teseHash = teseHash;
        this.geomHash = geomHash;
        this.fragHash = fragHash;
        this.usesInstanceBuiltin = scanInstanceBuiltin(vert);
    }

    /** 构造期一次扫描：除注入的两行精确形态外，VS 文本里还有实例内建即为 true。 */
    private static boolean scanInstanceBuiltin(String vert) {
        if (vert == null) {
            return false;
        }
        // gl_InstanceID：Vulkan GLSL 已移除该拼写（规范名 gl_InstanceIndex），但
        // 经 OpenGL-4.5 canonical 路径的防御性覆盖不赌前端行为（审阅修正）。
        return outsideInjection(vert, "gl_InstanceIndex")
                || outsideInjection(vert, "gl_InstanceID")
                || outsideInjection(vert, "gl_BaseInstance");
    }

    /**
     * token 是否出现在「非注入」位置。注入形态只有两种，token 前恰为：
     * {@code "#define VkInstIdx "} 或 {@code "vkInstanceIndex = int("}。
     */
    private static boolean outsideInjection(String src, String token) {
        final int form1 = "#define VkInstIdx ".length();          // 18
        final int form2 = "vkInstanceIndex = int(".length();       // 22
        int i = 0;
        while ((i = src.indexOf(token, i)) >= 0) {
            boolean injected =
                    (i >= form1 && src.regionMatches(i - form1, "#define VkInstIdx ", 0, form1))
                            || (i >= form2 && src.regionMatches(i - form2, "vkInstanceIndex = int(", 0, form2));
            if (!injected) {
                return true;
            }
            i += token.length();
        }
        return false;
    }

    public boolean hasVertex() {
        return vert != null;
    }

    public boolean hasFragment() {
        return frag != null;
    }

    public boolean hasTessellation() {
        return tesc != null || tese != null;
    }

    public boolean hasGeometry() {
        return geom != null;
    }

    public int stageCount() {
        int count = 0;
        if (vert != null) count++;
        if (tesc != null) count++;
        if (tese != null) count++;
        if (geom != null) count++;
        if (frag != null) count++;
        return count;
    }

    /**
     * @return 与 {@code stage} 对应的源码；没有该 stage 时返回 {@code null}
     */
    public String source(com.jme3.shader.Shader.ShaderType stage) {
        if (stage == null) {
            return null;
        }
        switch (stage) {
            case Vertex:
                return vert;
            case TessellationControl:
                return tesc;
            case TessellationEvaluation:
                return tese;
            case Geometry:
                return geom;
            case Fragment:
                return frag;
            default:
                return null;
        }
    }

    public int hash(com.jme3.shader.Shader.ShaderType stage) {
        if (stage == null) {
            return 0;
        }
        switch (stage) {
            case Vertex:
                return vertHash;
            case TessellationControl:
                return tescHash;
            case TessellationEvaluation:
                return teseHash;
            case Geometry:
                return geomHash;
            case Fragment:
                return fragHash;
            default:
                return 0;
        }
    }

    @Override
    public String toString() {
        return "ShaderStageSet{vert=" + (vert != null) + ", tesc=" + (tesc != null)
                + ", tese=" + (tese != null) + ", geom=" + (geom != null)
                + ", frag=" + (frag != null) + '}';
    }
}
