package com.jme3.renderer.vulkan.shader;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.shader.Shader;

import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 着色器源码提取与缓存器
 *
 * <p>从 {@link DrawCmdBuilder} 中抽取，负责：
 * <ul>
 *   <li>从 jME3 的 {@link Shader} 对象中提取顶点/片元/计算着色器源码和 defines</li>
 *   <li>将 defines 注入到源码中（保留 #version 指令在首行）</li>
 *   <li>使用 WeakHashMap 缓存已提取的着色器数据，避免重复解析</li>
 * </ul>
 */
public final class ShaderSourceExtractor {

    private static final Logger LOGGER = Logger.getLogger(ShaderSourceExtractor.class.getName());

    private final WeakHashMap<Shader, CachedShaderData> shaderCache = new WeakHashMap<>();

    private final com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats;

    /**
     * jME 的 {@code linearizeSrgbImages} 状态。GL 后端在开启伽马校正时会往所有 shader
     * 里注入 {@code #define SRGB 1}（见 {@code GLRenderer}），`Lighting.glsllib` 用它
     * 选择线性空间下的点光/聚光衰减公式。Vulkan 后端必须注入同一个宏，否则光照结果
     * 会和 GL/ANGLE 不一致。
     */
    private final java.util.function.BooleanSupplier srgbDefines;

    public ShaderSourceExtractor() {
        this(null, null);
    }

    public ShaderSourceExtractor(com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats) {
        this(stats, null);
    }

    public ShaderSourceExtractor(com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats,
            java.util.function.BooleanSupplier srgbDefines) {
        this.stats = stats;
        this.srgbDefines = srgbDefines;
    }

    private boolean isSrgbDefinesEnabled() {
        return srgbDefines != null && srgbDefines.getAsBoolean();
    }

    public void deleteShader(Shader shader) {
        if (shader != null) {
            shaderCache.remove(shader);
        }
    }

    /**
     * 获取或构建指定 Shader 的缓存数据。
     * 若缓存中不存在，则从 Shader 对象中提取源码并缓存。
     */
    public CachedShaderData getOrBuild(Shader shader) {
        boolean srgb = isSrgbDefinesEnabled();
        CachedShaderData csd = shaderCache.get(shader);
        // 伽马校正开关在运行时被切换时，注入的 SRGB 宏会变，缓存的源码必须失效。
        if (csd != null && csd.srgb != srgb) {
            csd = null;
        }
        if (csd == null) {
            csd = buildShaderData(shader, srgb);
            shaderCache.put(shader, csd);
        }
        return csd;
    }

    private CachedShaderData buildShaderData(Shader shader, boolean srgbDefines) {
        ExtractedShaderSources extracted = extractShaderSources(shader);
        if (extracted == null) {
            return new CachedShaderData(
                    null, null, null, null, null, null,
                    null, null, null, null, null, null,
                    null, null, null, null, null, null,
                    0, 0, 0, 0, 0, 0,
                    srgbDefines);
        }

        // 与 GLRenderer 一致：开启伽马校正时把 SRGB 宏并入 defines，
        // 这样 pipeline key / 着色器缓存都会跟着变化。
        String vertDefines = srgbDefines ? addDefine(extracted.vertDefines, "SRGB")
                : extracted.vertDefines;
        String tescDefines = srgbDefines ? addDefine(extracted.tescDefines, "SRGB")
                : extracted.tescDefines;
        String teseDefines = srgbDefines ? addDefine(extracted.teseDefines, "SRGB")
                : extracted.teseDefines;
        String geomDefines = srgbDefines ? addDefine(extracted.geomDefines, "SRGB")
                : extracted.geomDefines;
        String fragDefines = srgbDefines ? addDefine(extracted.fragDefines, "SRGB")
                : extracted.fragDefines;
        String compDefines = srgbDefines ? addDefine(extracted.compDefines, "SRGB")
                : extracted.compDefines;

        // C12 接线：autoInstance（启动期恒定）⇒ 把实例 SSBO marker 拼进 VS/FS defines。
        // 走的是 spike Q2 禁令规定的 defines/源文本通道：marker 流入 *WithDefines，
        // adapter 磁盘键、适配后文本、SpirvDiskCache、shader hash→VkPipelineKey 全链
        // 自然分维。native-Vulkan 着色器跳过（它们不经 normalizer，(0,0) 块由作者
        // 自定，执行侧的 unionIsInstanceSsbo 门永不为真——注入只会污染 defines 串）。
        if (VulkanRuntimeOptions.isAutoInstanceEnabled()
                && !VulkanShaderAdapter.isNativeVulkan(extracted.vertSource)
                && !VulkanShaderAdapter.isNativeVulkan(extracted.fragSource)) {
            vertDefines = addDefine(vertDefines, VulkanShaderNormalizer.INSTANCE_SSBO_MARKER);
            fragDefines = addDefine(fragDefines, VulkanShaderNormalizer.INSTANCE_SSBO_MARKER);
        }

        String fVert = composeFinalShaderSource(vertDefines, extracted.vertSource);
        String fTesc = composeFinalShaderSource(tescDefines, extracted.tescSource);
        String fTese = composeFinalShaderSource(teseDefines, extracted.teseSource);
        String fGeom = composeFinalShaderSource(geomDefines, extracted.geomSource);
        String fFrag = composeFinalShaderSource(fragDefines, extracted.fragSource);
        String fComp = composeFinalShaderSource(compDefines, extracted.compSource);

        // 点精灵在 Vulkan 里没有等价内建（gl_PointCoord 无 SPIR-V 内建），
        // 与其让 glslang 抛出难懂的编译错误，不如在这里给出明确诊断。
        checkPointSprites(shader, vertDefines, fVert, fragDefines, fFrag);

        boolean graphics = fVert != null || fTesc != null || fTese != null
                || fGeom != null || fFrag != null;
        if (VulkanRuntimeOptions.isShaderAdapterEnabled() && graphics) {
            long adaptStart = System.nanoTime();
            try {
                VulkanShaderAdapter.Result adapted = VulkanShaderAdapter.adapt(
                        fVert, fTesc, fTese, fGeom, fFrag);
                if (adapted != null) {
                    if (adapted.vertGlsl != null) {
                        fVert = adapted.vertGlsl;
                    }
                    if (adapted.tescGlsl != null) {
                        fTesc = adapted.tescGlsl;
                    }
                    if (adapted.teseGlsl != null) {
                        fTese = adapted.teseGlsl;
                    }
                    if (adapted.geomGlsl != null) {
                        fGeom = adapted.geomGlsl;
                    }
                    if (adapted.fragGlsl != null) {
                        fFrag = adapted.fragGlsl;
                    }
                }
            } catch (RuntimeException e) {
                LOGGER.log(Level.SEVERE,
                        "Vulkan shader adaptation failed; falling back to the raw jME3 GLSL source", e);
            } finally {
                if (stats != null) {
                    stats.shaderAdaptCount++;
                    stats.shaderAdaptNanos += System.nanoTime() - adaptStart;
                }
            }
        }

        return new CachedShaderData(
                extracted.vertSource, extracted.tescSource, extracted.teseSource,
                extracted.geomSource, extracted.fragSource, extracted.compSource,
                vertDefines, tescDefines, teseDefines, geomDefines, fragDefines, compDefines,
                fVert, fTesc, fTese, fGeom, fFrag, fComp,
                (fVert != null) ? fVert.hashCode() : 0,
                (fTesc != null) ? fTesc.hashCode() : 0,
                (fTese != null) ? fTese.hashCode() : 0,
                (fGeom != null) ? fGeom.hashCode() : 0,
                (fFrag != null) ? fFrag.hashCode() : 0,
                (fComp != null) ? fComp.hashCode() : 0,
                srgbDefines);
    }

    /** 往 defines 块末尾追一条 {@code #define NAME 1}。 */
    private static String addDefine(String defines, String name) {
        String line = "#define " + name + " 1\n";
        if (defines == null || defines.isEmpty()) {
            return line;
        }
        return defines.endsWith("\n") ? defines + line : defines + "\n" + line;
    }

    /**
     * 检测启用了 {@code POINT_SPRITE} 且采样 {@code gl_PointCoord} 的着色器并给出明确诊断。
     *
     * <p>Vulkan 没有 {@code gl_PointCoord} 的 SPIR-V 等价内建，直接交给 glslang 只会得到
     * 一条难以定位的编译错误。这里带着 shader 名字抛出，并给出可行的替代方案。</p>
     *
     * <p>只有当 defines 里真的出现了 {@code POINT_SPRITE}（即材质把 {@code PointSprite}
     * 设为 true）时才判定，因此普通粒子材质（{@code #ifdef} 分支未激活）不受影响。</p>
     */
    private void checkPointSprites(Shader shader, String vertDefines, String vert,
            String fragDefines, String frag) {
        if (!usesPointCoord(vertDefines, vert) && !usesPointCoord(fragDefines, frag)) {
            return;
        }
        throw new UnsupportedOperationException(
                "Point sprites are not supported by the Vulkan backend: shader \""
                + shaderSourceName(shader)
                + "\" defines POINT_SPRITE and samples gl_PointCoord, which has no SPIR-V "
                + "equivalent. Fix: use a quad/billboard particle mesh (Particle.j3md with "
                + "PointSprite=false), use the \"Glow\" technique (it does not sample "
                + "gl_PointCoord), or render this material with the OpenGL backend.");
    }

    /** 取 jME 为这个 Shader 记录的名字（技术名），用于诊断信息。 */
    private static String shaderSourceName(Shader shader) {
        if (shader == null || shader.getSources() == null) {
            return "unknown";
        }
        for (Shader.ShaderSource source : shader.getSources()) {
            if (source != null && source.getName() != null && !source.getName().isEmpty()) {
                return source.getName();
            }
        }
        return "unknown";
    }

    private static boolean usesPointCoord(String defines, String composedSource) {
        return composedSource != null
                && composedSource.contains("gl_PointCoord")
                && defines != null
                && defines.contains("POINT_SPRITE");
    }

    private static ExtractedShaderSources extractShaderSources(Shader shader) {
        if (shader == null || shader.getSources() == null) {
            return null;
        }
        String vert = null;
        String tesc = null;
        String tese = null;
        String geom = null;
        String frag = null;
        String comp = null;
        String vertDefines = null;
        String tescDefines = null;
        String teseDefines = null;
        String geomDefines = null;
        String fragDefines = null;
        String compDefines = null;

        for (Shader.ShaderSource ss : shader.getSources()) {
            if (ss == null) {
                continue;
            }
            Shader.ShaderType type = ss.getType();
            if (type == Shader.ShaderType.Vertex) {
                vert = ss.getSource();
                vertDefines = ss.getDefines();
            } else if (type == Shader.ShaderType.TessellationControl) {
                tesc = ss.getSource();
                tescDefines = ss.getDefines();
            } else if (type == Shader.ShaderType.TessellationEvaluation) {
                tese = ss.getSource();
                teseDefines = ss.getDefines();
            } else if (type == Shader.ShaderType.Geometry) {
                geom = ss.getSource();
                geomDefines = ss.getDefines();
            } else if (type == Shader.ShaderType.Fragment) {
                frag = ss.getSource();
                fragDefines = ss.getDefines();
            } else if ("Compute".equals(type.name())) {
                comp = ss.getSource();
                compDefines = ss.getDefines();
            }
        }

        if (vert == null && tesc == null && tese == null && geom == null
                && frag == null && comp == null) {
            return null;
        }
        return new ExtractedShaderSources(vert, tesc, tese, geom, frag, comp,
                vertDefines, tescDefines, teseDefines, geomDefines, fragDefines, compDefines);
    }

    /**
     * 将 defines 和 source 合并为最终着色器源码。
     * 若 source 以 #version 开头，则将 defines 插入到 #version 之后。
     */
    private static String composeFinalShaderSource(String defines, String source) {
        if (source == null) {
            return null;
        }
        String d = normalizeShaderChunk(defines);
        String s = normalizeShaderChunk(source);
        if (d.isEmpty()) {
            return s;
        }
        if (s.isEmpty()) {
            return d;
        }

        int versionLineEnd = findLeadingVersionDirectiveLineEnd(s);
        if (versionLineEnd >= 0) {
            String firstPart = s.substring(0, versionLineEnd);
            String restPart = s.substring(versionLineEnd);
            StringBuilder out = new StringBuilder(s.length() + d.length() + 8);
            out.append(firstPart);
            if (!firstPart.endsWith("\n")) {
                out.append('\n');
            }
            out.append(d);
            if (!d.endsWith("\n")) {
                out.append('\n');
            }
            out.append(restPart);
            return out.toString();
        } else {
            return d + (d.endsWith("\n") ? "" : "\n") + s;
        }
    }

    /**
     * 规范化着色器文本块：统一换行符、移除 BOM。
     */
    private static String normalizeShaderChunk(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        String out = s.replace("\r\n", "\n").replace('\r', '\n');
        if (!out.isEmpty() && out.charAt(0) == '\ufeff') {
            out = out.substring(1);
        }
        return out;
    }

    /**
     * 查找源码开头的 #version 指令的结束位置。
     * 用于将 defines 正确插入到 #version 之后。
     */
    private static int findLeadingVersionDirectiveLineEnd(String source) {
        if (source == null || source.isEmpty()) {
            return -1;
        }
        int len = source.length();
        int i = 0;
        while (i < len) {
            char c = source.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n') {
                i++;
                continue;
            }
            break;
        }
        if (i >= len) {
            return -1;
        }
        if (!source.startsWith("#version", i)) {
            return -1;
        }
        int lineEnd = source.indexOf('\n', i);
        return lineEnd < 0 ? len : lineEnd + 1;
    }

    /**
     * 缓存的着色器数据，包含原始源码、defines、合并后的最终源码及其哈希值。
     */
    public static final class CachedShaderData {
        public final String vertSrc;
        public final String tescSrc;
        public final String teseSrc;
        public final String geomSrc;
        public final String fragSrc;
        public final String compSrc;
        public final String vertDefines;
        public final String tescDefines;
        public final String teseDefines;
        public final String geomDefines;
        public final String fragDefines;
        public final String compDefines;
        public final String finalVertSrc;
        public final String finalTescSrc;
        public final String finalTeseSrc;
        public final String finalGeomSrc;
        public final String finalFragSrc;
        public final String finalCompSrc;
        public final int vertHash;
        public final int tescHash;
        public final int teseHash;
        public final int geomHash;
        public final int fragHash;
        public final int compHash;
        /** 生成这份缓存时是否注入了 {@code #define SRGB 1}。 */
        public final boolean srgb;

        CachedShaderData(String vertSrc, String tescSrc, String teseSrc, String geomSrc,
                String fragSrc, String compSrc,
                String vertDefines, String tescDefines, String teseDefines,
                String geomDefines, String fragDefines, String compDefines,
                String finalVertSrc, String finalTescSrc, String finalTeseSrc,
                String finalGeomSrc, String finalFragSrc, String finalCompSrc,
                int vertHash, int tescHash, int teseHash, int geomHash,
                int fragHash, int compHash,
                boolean srgb) {
            this.vertSrc = vertSrc;
            this.tescSrc = tescSrc;
            this.teseSrc = teseSrc;
            this.geomSrc = geomSrc;
            this.fragSrc = fragSrc;
            this.compSrc = compSrc;
            this.vertDefines = vertDefines;
            this.tescDefines = tescDefines;
            this.teseDefines = teseDefines;
            this.geomDefines = geomDefines;
            this.fragDefines = fragDefines;
            this.compDefines = compDefines;
            this.srgb = srgb;
            this.finalVertSrc = finalVertSrc;
            this.finalTescSrc = finalTescSrc;
            this.finalTeseSrc = finalTeseSrc;
            this.finalGeomSrc = finalGeomSrc;
            this.finalFragSrc = finalFragSrc;
            this.finalCompSrc = finalCompSrc;
            this.vertHash = vertHash;
            this.tescHash = tescHash;
            this.teseHash = teseHash;
            this.geomHash = geomHash;
            this.fragHash = fragHash;
            this.compHash = compHash;
        }

        public ShaderStageSet stageSet() {
            return new ShaderStageSet(finalVertSrc, finalTescSrc, finalTeseSrc,
                    finalGeomSrc, finalFragSrc,
                    vertHash, tescHash, teseHash, geomHash, fragHash);
        }
    }

    /**
     * 从 Shader 对象中提取的原始着色器源码。
     */
    private static final class ExtractedShaderSources {
        final String vertSource;
        final String tescSource;
        final String teseSource;
        final String geomSource;
        final String fragSource;
        final String compSource;
        final String vertDefines;
        final String tescDefines;
        final String teseDefines;
        final String geomDefines;
        final String fragDefines;
        final String compDefines;

        ExtractedShaderSources(String vertSource, String tescSource, String teseSource,
                String geomSource, String fragSource, String compSource,
                String vertDefines, String tescDefines, String teseDefines,
                String geomDefines, String fragDefines, String compDefines) {
            this.vertSource = vertSource;
            this.tescSource = tescSource;
            this.teseSource = teseSource;
            this.geomSource = geomSource;
            this.fragSource = fragSource;
            this.compSource = compSource;
            this.vertDefines = vertDefines;
            this.tescDefines = tescDefines;
            this.teseDefines = teseDefines;
            this.geomDefines = geomDefines;
            this.fragDefines = fragDefines;
            this.compDefines = compDefines;
        }
    }
}
