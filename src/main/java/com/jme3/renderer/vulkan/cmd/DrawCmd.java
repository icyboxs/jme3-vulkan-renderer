package com.jme3.renderer.vulkan.cmd;

import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.renderer.vulkan.pipeline.VkVariantKey;
import com.jme3.renderer.vulkan.reflection.ParamBindingPlan;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.Texture;

/**
 * 封装了进行 Vulkan 绘制调用所需的所有每对象状态。
 *
 * <p>每个 {@code DrawCmd} 包含 mesh、其材质衍生出的 pipeline
 * 和 shaders、动态 uniform buffer 偏移量、texture / buffer 绑定，
 * 以及 scissor / viewport 参数。实例是通过 {@link #acquire()} /
 * {@link #recycle()} 取得并归归在 lock-free 对象池中，
 * 从而在帧构建过程中将内存分配到最小。
 *
 * <p>在排序阶段确定了绘制顺序之后，命令列表
 * 消耗由 Vulkan command-buffer 记录代码，其重播放
 * 每一个 {@code DrawCmd} 作为一个或多个 {@code vkCmdDraw} /
 * {@code vkCmdDrawIndexed} 调用。
 */
public final class DrawCmd {

    /** 用于 lock-free 资源重循环的预分配对象池。 */
    private static final DrawCmd[] POOL = new DrawCmd[65536];
    /** 池中下一个可用的 slot 索引 (-1 时为空)。 */
    private static int poolPtr = -1;

    /** Viewport 像素矩形 (top-left x, top-left y, width, height)。 */
    public int vpX, vpY, vpW, vpH;
    /** 是否此绘制启了动态 scissor。 */
    public boolean clipEnabled;
    /** Pixel 坐标系的 scissor 矩形。 */
    public int clipX, clipY, clipW, clipH;
    /** 写入深度范围 (min, max)，通常为 0..1。 */
    public float depthRangeStart, depthRangeEnd;

    /**
     * 从池中获取一个可回收或新创建 {@code DrawCmd} 实例。
     *
     * @return 重设置或新创建绘制命令实例
     */
    public static DrawCmd acquire() {
        if (poolPtr >= 0) {
            return POOL[poolPtr--];
        }
        return new DrawCmd();
    }

    /**
     * 重设置所有字段并回收此实例到池，以便未来 {@link #acquire()} 调用可以重使用它。
     * 必须在回收后不要保留对该命令的引用。
     */
    public void recycle() {
        mesh = null; instanceData = null; renderState = null;
        instanceCount = 1;
        frameBuffer = null; backgroundColor = null;
        frameBufferLayer = 0; frameBufferLevel = 0;
        frameBufferDepthLayer = 0; frameBufferDepthLevel = 0;
        clearColor = false; clearDepth = false; clearStencil = false;
        vertSrc = null; tescSrc = null; teseSrc = null; geomSrc = null; fragSrc = null;
        finalVertSrc = null; finalTescSrc = null; finalTeseSrc = null;
        finalGeomSrc = null; finalFragSrc = null;
        shaderStages = null;
        jmeTex0Snapshot = null; jmeLightSnapshot = null; jmeExtraSnapshot = null;
        materialKeySnapshot = null; materialResolvePlan = null;
        variant = null; pipelineKey = null; materialBatchKey = null;
        pipeline = null; uboLayout = null; bindingPlan = null; pushConstantSize = 0;
        meshGpu = null;
        pcFloats = 0; pcLayout = null; uboIsStatic = false; timeFromJme = false;
        for (int i = 0; i < customImageCount; i++) { customImageSlots[i] = null; customImageTextures[i] = null; }
        customImageCount = 0;

        // ssbos/ubos/images 每帧都会被 DrawCmdBuilder 全量 arraycopy(16) 覆盖，无需清零

        vpX = 0; vpY = 0; vpW = 0; vpH = 0; clipEnabled = false; clipX = 0; clipY = 0; clipW = 0; clipH = 0;
        depthRangeStart = 0f; depthRangeEnd = 0f;
        profileTaskId = -1; profileBegin = false; profileEnd = false;
        java.util.Arrays.fill(this.uboData, 0, Math.min(uboUsedFloats, this.uboData.length), 0f);
        uboUsedFloats = 0;
        if (poolPtr < POOL.length - 1) {
            POOL[++poolPtr] = this;
        }
    }

    /** 将要绘制的 mesh 几何体。 */
    public Mesh mesh;
    /** mesh 上的 LOD (level-of-detail) 索引。 */
    public int lod;
    /** 要绘制的顶点/索引数 (从 {@link #lod} 派生)。 */
    public int count;
    /** 可选的 per-instance vertex buffers 用于实例化渲染。 */
    public VertexBuffer[] instanceData;
    /** 本次绘制的实例数（1 = 非实例化）。 */
    public int instanceCount = 1;
    /** Face-culling、depth、blend 及其他固定功能状态。 */
    public RenderState renderState;

    /** 本绘制所属的渲染目标（null = 主帧缓冲 / Swapchain）。 */
    public com.jme3.texture.FrameBuffer frameBuffer;

    /** 颜色附件 0 的 mip / array-layer（cube face 也编码在 layer 里）。 */
    public int frameBufferLayer;

    /** 颜色附件 0 的 mip 级别。 */
    public int frameBufferLevel;

    /** 深度附件的 array-layer / mip 级别。 */
    public int frameBufferDepthLayer;
    public int frameBufferDepthLevel;
    /** 本次 Pass 是否清空颜色/深度/模板。 */
    public boolean clearColor;
    public boolean clearDepth;
    public boolean clearStencil;
    /** 清屏颜色快照。 */
    public ColorRGBA backgroundColor;
    /** 背景色快照（复用，避免每 draw 克隆 ColorRGBA）。 */
    public final ColorRGBA backgroundColorSnapshot = new ColorRGBA();

    /** 原始 vertex shader GLSL 源码 (预处理前)。 */
    public String vertSrc;
    /** 原始 tessellation control shader GLSL 源码。 */
    public String tescSrc;
    /** 原始 tessellation evaluation shader GLSL 源码。 */
    public String teseSrc;
    /** 原始 geometry shader GLSL 源码。 */
    public String geomSrc;
    /** 原始 fragment shader GLSL 源码 (预处理前)。 */
    public String fragSrc;
    /** 应用于 vertex shader 的预处理器定义。 */
    public String vertDefines;
    /** 应用于 fragment shader 的预处理器定义。 */
    public String fragDefines;
    /** 完全预处理的 vertex shader 源码，准备用于 SPIR-V 编译。 */
    public String finalVertSrc;
    /** 完全预处理的 tessellation control shader 源码。 */
    public String finalTescSrc;
    /** 完全预处理的 tessellation evaluation shader 源码。 */
    public String finalTeseSrc;
    /** 完全预处理的 geometry shader 源码。 */
    public String finalGeomSrc;
    /** 完全预处理的 fragment shader 源码，准备用于 SPIR-V 编译。 */
    public String finalFragSrc;
    /** 原始 vertex 源码的哈希值，用于着色器缓存。 */
    public int vertHash;
    /** 原始 fragment 源码的哈希值，用于着色器缓存。 */
    public int fragHash;
    /** 本次绘制实际使用的 shader stage 集合（null 表示非图形绘制）。 */
    public com.jme3.renderer.vulkan.shader.ShaderStageSet shaderStages;

    /** 命令构建时绑定的 diffuse (Tex0) 纹理的快照。 */
    public Texture jmeTex0Snapshot;
    /** 命令构建时绑定的 light-map 纹理的快照。 */
    public Texture jmeLightSnapshot;
    /** 命令构建时绑定的额外纹理 (例如 normal map) 的快照。 */
    public Texture jmeExtraSnapshot;
    /**
     * 用于创建或查找 Vulkan descriptor set 的 material-uniform keys 的快照。
     */
    public MaterialSnapshotKey materialKeySnapshot;
    /**
     * 描述哪些 material 参数映射到此绘制的 descriptor-set 绑定。
     */
    public MaterialResolvePlan materialResolvePlan;
    /** 用白色纹理替换缺失的 diffuse。 */
    public boolean useWhiteTex0;
    /** 用白色纹理替换缺失的 light-map。 */
    public boolean useWhiteLight;
    /** 用白色纹理替换缺失的额外纹理。 */
    public boolean useWhiteExtra;

    /**
     * 绑定到 pipeline 的 Shader Storage Buffer Objects。
     * 索引对应于 GLSL 中的 set/binding 声明。
     */
    public final com.jme3.shader.bufferobject.BufferObject[] ssbos = new com.jme3.shader.bufferobject.BufferObject[16];
    /** 应用级 UBO（{@code Renderer.setUniformBufferObject}），索引为 binding point。 */
    public final com.jme3.shader.bufferobject.BufferObject[] ubos = new com.jme3.shader.bufferobject.BufferObject[16];
    /**
     * 绑定到 pipeline 的 Storage images。
     * 索引对应于 GLSL 中的 set/binding 声明。
     */
    public final com.jme3.texture.TextureImage[] images = new com.jme3.texture.TextureImage[16];

    /**
     * 命令构建时获取的 World-view-projection 矩阵快照。
     * 用于填充每个对象的 uniform buffer。
     */
    public final Matrix4f wvpSnapshot = new Matrix4f();
    /**
     * 命令构建时获取的 base color 快照。
     * 用于填充每个对象的 uniform buffer。
     */
    public final ColorRGBA colorSnapshot = new ColorRGBA();
    /**
     * 原始 per-object uniform buffer 数据（初始 1024 floats = 4 KiB）。
     * 在上传前由 {@code VulkanUniformHandler} 进行序列化。
     * 骨骼蒙皮等大数组会触发扩容，扩容后随对象池复用。
     */
    public float[] uboData = new float[1024];
    /** 本 draw 实际使用的 UBO float 数（recycle 时只清这一段，不再全量 1024）。 */
    public int uboUsedFloats;

    /**
     * 确保 uniform 数据缓冲区至少能容纳指定数量的 float。
     */
    public void ensureUboCapacity(int floatCount) {
        if (floatCount > uboData.length) {
            uboData = new float[floatCount];
        }
    }

    /**
     * 为此绘制选择的 Vulkan pipeline 变体 (着色器组合)，
     * 或者 {@code null} 如果尚未解析。
     */
    public VkVariantKey variant;
    /**
     * 从 {@link #variant} 和 {@link #renderState} 派生的
     * 具体 Vulkan 图形 pipeline key。
     */
    public VkPipelineKey pipelineKey;

    /** 构建期查好的管线对象，录制时直接用，避免每 draw 重复查表。 */
    public com.jme3.renderer.vulkan.pipeline.VulkanPipeline pipeline;
    /** 构建期查好的 UBO 布局（含 per-draw 切片大小与字段偏移）。 */
    public com.jme3.renderer.vulkan.resource.VkUboLayout uboLayout;
    /** 构建期查好的 push constant 大小。 */
    public int pushConstantSize;
    /**
     * per-object push constant 写缓冲（{@code null} 表示该管线没有 per-object 块，
     * 沿用旧的 time/resolution 约定）。
     */
    public java.nio.ByteBuffer pcBuffer;
    /** {@link #pcBuffer} 的持久视图，避免每 draw duplicate() 产生临时对象。 */
    public java.nio.ByteBuffer pcView;
    /** per-object push constant 的 float 暂存区。 */
    public float[] pcData = new float[64];
    /** {@link #pcBuffer} 中实际有效的 float 数。 */
    public int pcFloats;
    /** per-object push constant 布局（没有则为空）。 */
    public com.jme3.renderer.vulkan.resource.VkPushConstantLayout pcLayout;
    /**
     * UBO 是否只含“每帧/每材质”常量（per-object 数据已全部进 push constant）。
     * 为 {@code true} 时连续同材质的绘制可以复用同一个 UBO 切片与描述符集绑定。
     */
    public boolean uboIsStatic;
    /**
     * {@code g_Time} 是否由 jME 的 {@code UniformBinding.Time} 提供。
     *
     * <p>为 {@code true} 时 {@link #uboData} 里打包的已经是 jME 的
     * {@code Timer.getTimeInSeconds()}（与 GL 后端完全同源），录制期不应再用后端
     * 自己的时间覆盖它——否则 {@code Time} 驱动材质的相位/精度会与 GL 分叉。</p>
     */
    public boolean timeFromJme;
    /** 构建期解析好的 GPU mesh（省掉录制期每 draw 的 HashMap 查找）。 */
    public com.jme3.renderer.vulkan.mesh.VkMeshGpu meshGpu;
    /** 构建期查好的描述符绑定计划。 */
    public com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan bindingPlan;

    /**
     * 动态 uniform buffer 范围中的字节偏移量，表示此
     * 对象的 per-draw 数据开始位置。
     */
    public int uboDynamicOffset;
    /**
     * 批处理 key，用于分组可以共享相同 descriptor set 的绘制。
     * 相等的 key 表示 pipeline + 纹理相同，可以进行批处理。
     */
    public MaterialBatchKey materialBatchKey;
    /** 用户分配的对象 ID，用于拾取 / 识别。 */
    public int objectId;
    /**
     * 提交索引，用于对帧内的绘制进行排序。
     * 较小的索引首先被处理。
     */
    public int submissionIndex;
    /**
     * 入队时正在进行的 profiler task（-1 = 未剖析）。
     *
     * <p>录制阶段用它把 draw 归属到 jME 的 {@code AppProfiler} 步骤：
     * 每个 task 的第一个 draw 之前 / 最后一个 draw 之后各写一个 GPU 时间戳。</p>
     */
    public int profileTaskId = -1;
    /** 本 draw 是所属 task 在录制顺序中的第一个（写开始时间戳）。 */
    public boolean profileBegin;
    /** 本 draw 是所属 task 在录制顺序中的最后一个（写结束时间戳）。 */
    public boolean profileEnd;
    /**
     * 由 material / 透明度排序阶段生成的 64 位排序 key。
     * 将 bucket、着色器 hash 和 depth 编码为单个可比较的值。
     */
    public long sortKey;

    /** diffuse 纹理的 sampler handle 快照。 */
    public long tex0SamplerSnapshot;
    /** light-map 纹理的 sampler handle 快照。 */
    public long lightSamplerSnapshot;
    /** 额外纹理的 sampler handle 快照。 */
    public long extraSamplerSnapshot;
    /** 用户注册的自定义图像的 descriptor-set binding 插槽。 */
    public final ParamBindingPlan.BindingSlot[] customImageSlots = new ParamBindingPlan.BindingSlot[32];
    /** 用户注册的自定义纹理映射到相应的绑定插槽。 */
    public final Texture[] customImageTextures = new Texture[32];
    /** {@link #customImageSlots} / {@link #customImageTextures} 中活动条目数量。 */
    public int customImageCount = 0;

    /**
     * 此命令是否已完全解析并可以发送到 GPU。
     * 需要 pipeline key、mesh 和编译后的 shaders。
     *
     * @return 如果命令已准备就绪可以进行录制则返回 {@code true}
     */
    public boolean isRenderable() {
        return pipelineKey != null && mesh != null && shaderStages != null
                && shaderStages.hasVertex() && shaderStages.hasFragment();
    }
}