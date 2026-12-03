package com.jme3.renderer.vulkan;

import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.*;
import com.jme3.renderer.opengl.GLFence;
import com.jme3.renderer.vulkan.binding.DefaultDescriptorSetBinder;
import com.jme3.renderer.vulkan.binding.FrameSetCache;
import com.jme3.renderer.vulkan.binding.ObjectHighBindingProvider;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmdBuilder;
import com.jme3.renderer.vulkan.cmd.RendererStateSnapshot;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.renderer.vulkan.render.DefaultFrameRecorder;
import com.jme3.renderer.vulkan.render.DrawExecutor;
import com.jme3.renderer.vulkan.render.VulkanFrameInfo;
import com.jme3.renderer.vulkan.render.DrawQueue;
import com.jme3.renderer.vulkan.runtime.GpuTaskProfiler;
import com.jme3.renderer.vulkan.state.FrontendStateTracker;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;

import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;
import com.jme3.util.NativeObject;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * @author icyboxs
 */
public final class VKRenderer implements Renderer, VkCommandRecorder {

    private static final Logger LOGGER = Logger.getLogger(VKRenderer.class.getName());

    private VulkanRuntime runtime;

    private final Statistics stats = new Statistics();
    private final EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);
    private final EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);

    private boolean initialized = false;

    // 用于统计 shader / texture / FBO 是否发生切换
    private Shader prevShader;
    private FrameBuffer prevFb;
    private final int[] prevTexId = new int[FrontendStateTracker.MAX_TEXTURE_UNITS];

    // --- 子系�?---
    private final FrontendStateTracker stateTracker = new FrontendStateTracker();
    private final DrawQueue drawQueue = new DrawQueue();

    private DrawCmdBuilder drawCmdBuilder;

    /** 每 draw 复用的状态快照（DrawCmdBuilder 只拷字段，不持有引用）。 */
    private final com.jme3.renderer.vulkan.cmd.RendererStateSnapshot reusableDrawSnapshot =
            new com.jme3.renderer.vulkan.cmd.RendererStateSnapshot();
    private DrawExecutor drawExecutor;
    private DefaultFrameRecorder frameRecorder;

    /**
     * 构�?VKRenderer�?
     * <p>
     * 采用构造函数注入方式接�?{@link DrawCmdBuilder} �?{@link DefaultDescriptorSetBinder}�?
     * 并自动组�?{@link DrawExecutor} �?{@link DefaultFrameRecorder}�?
     * 使依赖关系显式化，便于单元测试和重构�?
     * </p>
     *
     * @param runtime      Vulkan 运行时总控
     * @param drawCmdBuilder 绘制命令构建�?
     * @param binder        描述符绑定器
     */
    public VKRenderer(VulkanRuntime runtime,
                      DrawCmdBuilder drawCmdBuilder,
                      DefaultDescriptorSetBinder binder) {
        this.runtime = runtime;
        this.drawCmdBuilder = drawCmdBuilder;
        this.drawExecutor = new DrawExecutor(binder);
        this.frameRecorder = new DefaultFrameRecorder(stateTracker, drawQueue, drawExecutor);
    }

    /**
     * 上下文重启（{@code JmeContext.restart()}）时换绑到新的 {@link VulkanRuntime}，
     * <b>保持 Renderer 对象身份不变</b>。
     *
     * <p>jME 只在 {@code Application.initialize()} 里抓取一次
     * {@code context.getRenderer()}，{@code RenderManager} 与应用的其它持有者
     * （例如动态字体的 {@code Renderer::modifyTexture} 回调）之后一直引用同一个
     * 对象。OpenGL 后端重启时复用同一个 {@code GLRenderer}
     * （{@code LwjglContext.initContext(false)}），Vulkan 也必须如此：若换成新
     * 实例，旧实例仍会被渲染，而它绑定的 runtime 已经 cleanup
     * （{@code meshManager == null}），下一帧就会抛
     * {@code IllegalStateException: meshManager not initialized}。</p>
     *
     * <p>调用前应已执行 {@link #cleanup()}（清空绘制队列与绑定缓存），调用后需
     * 重新 {@link #initialize()} 以刷新 caps/limits 并注入统计。</p>
     *
     * @param runtime 新创建、尚未或已完成初始化的运行时
     */
    public int meshCacheSize() {
        return runtime != null ? runtime.meshCacheSize() : 0;
    }

    public void rebind(VulkanRuntime runtime) {
        if (runtime == null) {
            throw new IllegalArgumentException("runtime is null");
        }
        this.runtime = runtime;
        this.drawCmdBuilder = new DrawCmdBuilder(runtime);
        DefaultDescriptorSetBinder binder = new DefaultDescriptorSetBinder(
                runtime, new FrameSetCache(), new ObjectHighBindingProvider(runtime));
        this.drawExecutor = new DrawExecutor(binder);
        this.frameRecorder = new DefaultFrameRecorder(stateTracker, drawQueue, drawExecutor);
        this.initialized = false;
        this.prevShader = null;
        this.prevFb = null;
        Arrays.fill(prevTexId, 0);
    }

    /** 当前绑定的运行时（上下文重启后会指向新实例）。 */
    public VulkanRuntime getRuntime() {
        return runtime;
    }

    @Override
    public void initialize() {
        if (initialized) {
            return;
        }

        runtime.ensureInitialized();

        // �?Statistics 注入 VulkanRuntime，供资源管理器回�?
        runtime.s.rendererStats = stats;

        initCapsAndLimits();
        initialized = true;

        if (LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("LwjglVKRenderer initialized. Caps=" + caps + ", limits=" + limits);
        }
    }

    private void initCapsAndLimits() {
        // rebind() 后可能换了物理设备/采样数，先清空再按当前设备重建，避免能力叠加。
        caps.clear();
        limits.clear();
        VkContext vk = runtime.s.vk;
        if (vk != null) {
            VulkanCaps.populate(caps, limits, vk.deviceLimits(), runtime.s.mainSampleCount);
            // 只有真正实现了 per-task 计时（GpuTaskProfiler 可用）才声明该 cap。
            // 旧实现只返回整帧耗时，会让 jME 的 DetailedProfiler 把同一份数据
            // 填进每一行，GPU 列与总时间完全失真。
            if (vk.hasTimestampQueries() && runtime.getTaskProfiler() != null) {
                caps.add(Caps.GpuTimerQuery);
            } else if (LOGGER.isLoggable(Level.FINE)) {
                LOGGER.fine("[Vulkan] Caps.GpuTimerQuery not declared: per-task GPU timing unavailable");
            }
            if (LOGGER.isLoggable(Level.FINE)) {
                LOGGER.fine("[Vulkan] Device limits: " + vk.deviceLimits());
            }
        } else {
            VulkanCaps.populate(caps, limits);
        }
    }

    @Override
    public EnumSet<Caps> getCaps() {
        return caps;
    }

    @Override
    public EnumMap<Limits, Integer> getLimits() {
        return limits;
    }

    @Override
    public Statistics getStatistics() {
        return stats;
    }

    @Override
    public void renderMesh(Mesh mesh, int lod, int count, VertexBuffer[] instanceData) {
        if (drawQueue.isFull()) {
            // 丢弃发生在 enqueue 之前——不从这里补计，队列满就永远是静默的。
            DrawQueue.noteDrawDrop();
            return;
        }
        if (mesh == null) {
            return;
        }

        // 每帧绘制统计：顶点、三角形、物体数�?uniform 绑定次数
        if (mesh.getVertexCount() <= 0) {
            // 空网格不值得入队：BitmapText 会为字体图集的每个 page 各建一个
            // BitmapTextPage 几何体，没有字形落在该 page 时顶点数为 0；这类 draw
            // 在 GPU 上是空操作，却仍要付出一次完整的提交成本。
            if (runtime.getStats() != null) {
                runtime.getStats().emptyMeshSkipped++;
            }
            return;
        }

        // C2 build 计时窗口起点（phase1 §4.2）：空 mesh 丢弃之后、第一次真正的
        // 前端提交工作之前。幂等 + 每帧仅一次 nanoTime，热路径成本 = 布尔读 + 分支。
        runtime.getStats().markBuildStartIfFirst();

        stats.onMeshDrawn(mesh, lod, count);
        stats.onUniformSet();

        // ========================================================
        // 同步 jME3 的动态 Mesh 变更：
        // 1) BitmapText / 粒子等对同一 VertexBuffer 调 updateData(...)
        // 2) 地形 LOD 用 clearBuffer(Index) + setBuffer(Index, ...) 整体替换索引
        // 统一交给 MeshManager.refresh()，它按 buffer 身份判断并只重传需要的那一部分。
        // refresh 已做过一次 mesh 查找：缓存条目仍有效时直接返回 VkMeshGpu，
        // build 复用它，省掉每 draw 的第二次 MeshKey + HashMap 查找（C6）。
        // ========================================================
        VkMeshGpu meshGpu = runtime.refreshMeshBuffers(mesh);

        RendererStateSnapshot snap = stateTracker.createSnapshot(reusableDrawSnapshot);
        DrawCmd dc = drawCmdBuilder.build(mesh, lod, count, instanceData, snap, meshGpu);

        if (dc != null) {
            drawQueue.enqueue(dc);
        }
    }

    @Override
    public void recordFrame(VkCommandBuffer cmd, int swapchainIndex, int frameIndex, VulkanFrameInfo frame) {
        DrawCmdBuilder.beginDebugFrame();
        try {
            frameRecorder.recordFrame(cmd, swapchainIndex, frameIndex, frame);
        } finally {
            // 每帧结束清掉“正在进行的 task”，避免未 stopProfiling 的调用方把
            // 下一帧的绘制错误地记到上一帧的 task 上。
            drawQueue.setActiveProfileTask(-1);
            drawQueue.clearDeclaredProfileTasks();
        }
    }

    @Override
    public boolean hasOffscreenOnlyWork() {
        return !drawQueue.isEmpty() && drawQueue.isOffscreenOnly();
    }

    @Override
    public int recordOffscreenPasses(VkCommandBuffer cmd, int frameIndex, VulkanFrameInfo frame) {
        return frameRecorder.recordOffscreenPasses(cmd, frameIndex, frame);
    }

    @Override
    public void onOffscreenWorkFlushed() {
        drawQueue.clear();
    }

    @Override
    public void modifyTexture(Texture tex, Image pixels, int x, int y) {
        if (tex == null) {
            return;
        }
        if (pixels != null) {
            // 优先走子区域上传（动态字体图集等）：不重建 VkImage/描述符，也不等 GPU
            try {
                if (runtime.modifyTexture(tex, pixels, x, y)) {
                    return;
                }
            } catch (Throwable ex) {
                if (Boolean.getBoolean("jme3.vulkan.debug.partialUpdates")) {
                    System.out.println("[VulkanTexture] partial update threw for "
                            + tex.getName() + ": " + ex);
                }
            }
            // 注意：绝对不能 tex.setImage(pixels)。
            // jME 的契约是“把子图写进已有纹理”，pixels 只是局部矩形；动态字体图集
            // 一次只传一个字形（例如 36×34），若拿它替换整页 1024² 的 Image，
            // 之后所有字形 UV 都会落在页外，整屏文字会退化成色块且无法恢复。
        }
        // 回退：丢弃 GPU 纹理，下次采样时按 tex.getImage()（整页缓冲）重建。
        try {
            runtime.invalidateVkTexture(tex);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void deleteImage(Image image) {
        if (image == null) {
            return;
        }
        // 通知统计：活跃纹理数量减�?
        stats.onDeleteTexture();
        try {
            runtime.invalidateVkTextureByImage(image);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void updateBufferData(VertexBuffer vb) {
        if (vb == null) {
            return;
        }
        try {
            runtime.invalidateMeshGpuByVertexBuffer(vb);
        } catch (Throwable ignored) {
            runtime.invalidateAllMeshGpu();
        }
    }

    @Override
    public void deleteBuffer(VertexBuffer vb) {
        if (vb == null) {
            return;
        }
        try {
            runtime.invalidateMeshGpuByVertexBuffer(vb);
        } catch (Throwable ignored) {
            runtime.invalidateAllMeshGpu();
        }
    }

    @Override
    public void cleanup() {
        stateTracker.reset();
        drawQueue.clear();
        drawQueue.setActiveProfileTask(-1);
        drawQueue.clearDeclaredProfileTasks();

        drawExecutor.cleanup();

        // 重置统计追踪状�?
        prevShader = null;
        prevFb = null;
        for (int i = 0; i < prevTexId.length; i++) {
            prevTexId[i] = 0;
        }

        initialized = false;
    }

    public void discardPendingDraws() {
        drawQueue.clear();
    }

    // --- State Tracker 代理委派 ---
    @Override
    public void clearBuffers(boolean color, boolean depth, boolean stencil) {
        stateTracker.setClearBuffers(color, depth, stencil);
    }

    @Override
    public void setBackgroundColor(ColorRGBA color) {
        stateTracker.setBackgroundColor(color);
    }

    @Override
    public void applyRenderState(RenderState state) {
        stateTracker.applyRenderState(state);
    }

    @Override
    public void setViewPort(int x, int y, int width, int height) {
        stateTracker.setViewPort(x, y, width, height);
    }

    @Override
    public void setClipRect(int x, int y, int width, int height) {
        stateTracker.setClipRect(x, y, width, height);
    }

    @Override
    public void clearClipRect() {
        stateTracker.clearClipRect();
    }

    @Override
    public void setShader(Shader shader) {
        // 统计 shader 切换：与上一帧最后使用的 shader 比较
        if (shader != null) {
            boolean wasSwitched = (prevShader != shader);
            stats.onShaderUse(shader, wasSwitched);
            prevShader = shader;
        }
        stateTracker.setShader(shader);
    }

    @Override
    public void setFrameBuffer(FrameBuffer fb) {
        // 统计 FBO 切换
        if (fb != null) {
            // 只有�?null �?FrameBuffer 才算真正�?FBO 切换
            stats.onFrameBufferUse(fb, (prevFb != fb));
        } else {
            // 切回主帧缓冲视为�?FBO 绑定
            stats.onFrameBufferUse(null, false);
        }
        prevFb = fb;
        stateTracker.setFrameBuffer(fb);
    }

    @Override
    public FrameBuffer getCurrentFrameBuffer() {
        return stateTracker.getCurrentFb();
    }

    @Override
    public void setTexture(int unit, Texture tex) throws TextureUnitException {
        // 统计纹理绑定与切�?
        if (tex != null && tex.getImage() != null && unit >= 0
                && unit < FrontendStateTracker.MAX_TEXTURE_UNITS) {
            int imgId = tex.getImage().getId();
            boolean wasSwitched = (prevTexId[unit] != imgId);
            stats.onTextureUse(tex.getImage(), wasSwitched);
            if (wasSwitched) {
                prevTexId[unit] = imgId;
            }
        }
        stateTracker.setTexture(unit, tex);
    }

    // --- 空实现或未支持的方法 ---
    @Override
    @Deprecated
    public void invalidateState() {
        //用于清空 OpenGL 隐藏的驱动状态缓存。您�?DrawCmdBuilder 每次 Draw 都是全新构建�?RendererStateSnapshot 快照，天然免疫状态残留问题�?
    }

    @Override
    public void setDepthRange(float start, float end) {
        stateTracker.setDepthRange(start, end);
    }

    @Override
    @Deprecated
    public void postFrame() {
        DrawCmdBuilder.endDebugFrame();
    }

    @Override
    public void deleteShader(Shader shader) {
        if (shader == null) {
            return;
        }

        // 防止悬空指针
        if (stateTracker.getCurrentShader() == shader) {
            stateTracker.setShader(null);
        }

        // 从前端缓存中移除�?Shader
        drawCmdBuilder.deleteShader(shader);

        // 标记 jME3 NativeObject 已回�?
        shader.resetObject();

        // 通知统计：活�?shader 数量减少
        stats.onDeleteShader();
    }

    @Override
    public void deleteShaderSource(Shader.ShaderSource source) {
        if (source == null) {
            return;
        }

        // 单纯告知 jME3 引擎层该对象已被释放
        // Vulkan 后端不单独管理零碎的 ShaderSource 句柄（不�?OpenGL �?glCreateShader）�?
        // 我们是将完整�?Shader 提取组装后统一编译�?SPIR-V 并由 VulkanShaders 缓存的�?
        source.resetObject();
    }

    @Override
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyDepth) {
        copyFrameBuffer(src, dst, true, copyDepth);
    }

    @Override
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyColor, boolean copyDepth) {
        if (!copyColor && !copyDepth) {
            return;
        }

        // 生成命令并排入队列，等待 RecordFrame 阶段�?RenderPass 之外统一执行
        com.jme3.renderer.vulkan.cmd.CopyCmd cmd = com.jme3.renderer.vulkan.cmd.CopyCmd.acquire();
        cmd.src = src;
        cmd.dst = dst;
        cmd.copyColor = copyColor;
        cmd.copyDepth = copyDepth;
        drawQueue.enqueueCopy(cmd);
    }

    @Override
    @Deprecated
    public void setMainFrameBufferOverride(FrameBuffer fb) {
        stateTracker.setMainFrameBufferOverride(fb);
    }

    @Override
    public void readFrameBuffer(FrameBuffer fb, ByteBuffer byteBuf) {
        // 如果 JME3 没有要求特定格式，就默认按最标准�?RGBA8 返回
        readFrameBufferWithFormat(fb, byteBuf, Image.Format.RGBA8);
    }

    @Override
    public void readFrameBufferWithFormat(FrameBuffer fb, ByteBuffer byteBuf, Image.Format format) {
        if (byteBuf == null || format == null) {
            return;
        }
        try {
            // readFrameBuffer 是同步语义：先把这个 FrameBuffer 相关的待提交绘制
            // 单独录制并提交（只支持离屏目标），否则 AppState 里的离屏渲染 +
            // 立刻回读会读到上一帧甚至未初始化的内容。
            runtime.flushOffscreenDraws(this);
            runtime.readFrameBuffer(fb, byteBuf, format);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Failed to read FrameBuffer pixels", t);
        }
    }

    @Override
    public void deleteFrameBuffer(FrameBuffer fb) {
        if (fb == null) {
            return;
        }

        // 如果前端刚好正在绑定这块即将被销毁的 FrameBuffer，强制将其解�?
        if (stateTracker.getCurrentFb() == fb) {
            stateTracker.setFrameBuffer(null);
        }

        // 通知统计：活�?FBO 数量减少
        stats.onDeleteFrameBuffer();

        try {
            // 委托�?Runtime 进行底层显存的安全销�?
            runtime.deleteFrameBuffer(fb);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Failed to delete FrameBuffer", t);
        }
    }

    @Override
    @Deprecated
    public void popDebugGroup() {
        //Vulkan 原生支持 vkCmdBeginDebugUtilsLabelEXT，但性价比极低。现�?Vulkan 开发严重依�?RenderDoc / Nsight 等外部工具，引擎层的标签打点可以省略。保持为�?
    }

    @Override
    @Deprecated
    public void pushDebugGroup(String name) {
        //Vulkan 原生支持 vkCmdBeginDebugUtilsLabelEXT，但性价比极低。现�?Vulkan 开发严重依�?RenderDoc / Nsight 等外部工具，引擎层的标签打点可以省略。保持为�?
    }

    @Override
    @Deprecated
    public void resetGLObjects() {
        //用于处理 OpenGL Context 丢失。您�?Vulkan 架构中，设备丢失恢复完全�?VulkanFrameDriver 触发 Swapchain Recreate，且 VMA 统一管理内存，不需要这种全局的旧�?ID 重置�?
    }

    @Override
    public void setDefaultAnisotropicFilter(int level) {
        runtime.setDefaultAnisotropicFilter(level);
    }

    @Override
    public int getDefaultAnisotropicFilter() {
        return runtime.getDefaultAnisotropicFilter();
    }

    @Override
    public void setAlphaToCoverage(boolean value) {
        stateTracker.setAlphaToCoverage(value);
    }

    @Override
    public boolean getAlphaToCoverage() {
        return stateTracker.getAlphaToCoverage();
    }

    @Override
    public void setMainFrameBufferSrgb(boolean srgb) {
        runtime.setMainFrameBufferSrgb(srgb);
    }

    @Override
    public boolean isMainFrameBufferSrgb() {
        return runtime.isMainFrameBufferSrgb();
    }

    @Override
    public void setLinearizeSrgbImages(boolean linearize) {
        runtime.setLinearizeSrgbImages(linearize);
    }

    @Override
    public boolean isLinearizeSrgbImages() {
        return runtime.isLinearizeSrgbImages();
    }

    @Override
    @Deprecated
    public int[] generateProfilingTasks(int numTasks) {
        GpuTaskProfiler profiler = runtime.getTaskProfiler();
        if (profiler == null || numTasks <= 0 || !runtime.hasGpuTimestamps()) {
            return new int[0];
        }
        // 真正的 per-task 计时：id 0..capacity-1 各对应一对 query。
        int count = Math.min(numTasks, profiler.capacity());
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = i;
        }
        return ids;
    }

    @Override
    @Deprecated
    public void startProfiling(int taskId) {
        // 只记录“入队时正在进行的 task”；时间戳由 DefaultFrameRecorder 在
        // 该 task 的首个/末个 draw 前后写入（绘制是延迟录制的）。
        drawQueue.setActiveProfileTask(taskId);
    }

    @Override
    @Deprecated
    public void stopProfiling() {
        drawQueue.setActiveProfileTask(-1);
    }

    @Override
    @Deprecated
    public long getProfilingTime(int taskId) {
        GpuTaskProfiler profiler = runtime.getTaskProfiler();
        return profiler == null ? 0L : profiler.lastNanos(taskId);
    }

    @Override
    @Deprecated
    public boolean isTaskResultAvailable(int taskId) {
        GpuTaskProfiler profiler = runtime.getTaskProfiler();
        return profiler != null && profiler.hasResult(taskId);
    }

    @Override
    public float getMaxLineWidth() {
        //现代 Vulkan 推荐线宽永远固定�?1.0f。大�?1 的线宽需要显卡支�?wideLines 特性（Mac 和移动端大多不支持）。直接保�?return 1.0f;
        return 1.0f;
    }

    @Override
    public void setTextureImage(int unit, TextureImage tex) throws TextureUnitException {
        stateTracker.setTextureImage(unit, tex);
    }

    @Override
    public void updateShaderStorageBufferObjectData(com.jme3.shader.bufferobject.BufferObject bo) {
        if (bo != null) {
            runtime.updateBufferObjectData(bo);
        }
    }

    @Override
    public void setShaderStorageBufferObject(int bindingPoint, com.jme3.shader.bufferobject.BufferObject bufferObject) {
        stateTracker.setShaderStorageBufferObject(bindingPoint, bufferObject);
    }

    @Override
    @Deprecated
    public void updateUniformBufferObjectData(com.jme3.shader.bufferobject.BufferObject bo) {
        if (bo != null) {
            runtime.updateBufferObjectData(bo);
        }
    }

    @Override
    @Deprecated
    public void setUniformBufferObject(int bindingPoint, com.jme3.shader.bufferobject.BufferObject bufferObject) {
        stateTracker.setUniformBufferObject(bindingPoint, bufferObject);
    }

    @Override
    public void deleteBuffer(BufferObject bo) {
        if (bo != null) {
            runtime.deleteBufferObject(bo);
        }
    }
    
    public void dispatchCompute(int numGroupsX, int numGroupsY, int numGroupsZ) {
        if (drawQueue.isFull()) {
            DrawQueue.noteDrawDrop();
            return;
        }
        com.jme3.renderer.vulkan.cmd.RendererStateSnapshot snap = stateTracker.createSnapshot();
        com.jme3.renderer.vulkan.cmd.ComputeCmd cmd = drawCmdBuilder.buildCompute(numGroupsX, numGroupsY, numGroupsZ, snap);
        if (cmd != null) {
            drawQueue.enqueueCompute(cmd);
        }
    }

    @Override
    public void deleteFence(GLFence fence) {
    
    }

    @Override
    public void registerNativeObject(NativeObject nativeObject) {
    
    }

    @Override
    public Image.Format getBestColorTargetFormat(boolean floatingPoint) {
        return floatingPoint ? Image.Format.RGBA16F : Image.Format.RGBA8;
    }

    @Override
    public Image.Format getBestColorTargetFormat(boolean floatingPoint, boolean highPrecision, boolean withAlpha) {
        return getBestColorTargetFormat(floatingPoint || highPrecision);
    }

    @Override
    public Image.Format getBestColorTargetFormat(boolean floatingPoint, boolean highPrecision,
            boolean withAlpha, boolean supportPackedFloat) {
        return getBestColorTargetFormat(floatingPoint || highPrecision);
    }

    @Override
    public Image.Format getBestDepthTargetFormat() {
        return runtime.getPreferredDepthFormat();
    }

    @Override
    public Image.Format getBestDepthTargetFormat(boolean floatingPoint, boolean highPrecision, boolean withStencil) {
        return runtime.getPreferredDepthFormat();
    }
}
