package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.resource.VkBuffer;

import com.jme3.renderer.vulkan.mesh.MeshBufferState;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

import static org.lwjgl.system.MemoryUtil.memAlloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.vulkan.VK10.*;

public final class VulkanMeshManager implements MeshManager {

    /**
     * 诊断计数：IBO 因为索引数据变化而重建的次数。
     *
     * <p>地形 LOD 每帧都可能替换索引缓冲，回归 demo（{@code VulkanTerrainTest}）
     * 用它断言 LOD 索引确实到达了 GPU，而不是停留在第一帧的缓存上。</p>
     */
    private static final java.util.concurrent.atomic.AtomicLong INDEX_UPLOADS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 诊断计数：mesh VBO/IBO 的 VMA 创建与销毁次数（{@code [stats]} 用）。 */
    private static final java.util.concurrent.atomic.AtomicLong MESH_VBO_CREATE =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong MESH_VBO_DESTROY =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong MESH_UPLOAD_BYTES =
            new java.util.concurrent.atomic.AtomicLong();
    /** 诊断计数：因属性布局不兼容等原因降级为「整网格重建」的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong MESH_FULL_REBUILD =
            new java.util.concurrent.atomic.AtomicLong();
    /** 诊断计数：Mesh 被 GC 后从缓存中剔除并释放 GPU 缓冲的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong MESH_GPU_EVICTED =
            new java.util.concurrent.atomic.AtomicLong();

    public static long meshFullRebuildCount() {
        return MESH_FULL_REBUILD.get();
    }

    /** @return 自进程启动以来因 Mesh 被回收而释放的 GPU mesh 数量 */
    public static long meshGpuEvictedCount() {
        return MESH_GPU_EVICTED.get();
    }

    /** 当前缓存的 mesh 数量（诊断/测试用）。 */
    public int meshCacheSize() {
        return meshCache.size();
    }

    public static long meshVboCreateCount() {
        return MESH_VBO_CREATE.get();
    }

    public static long meshVboDestroyCount() {
        return MESH_VBO_DESTROY.get();
    }

    public static long meshUploadBytes() {
        return MESH_UPLOAD_BYTES.get();
    }

    /** 复位全部 mesh 诊断计数（仅测试/demo 使用；C7：补上 FULL_REBUILD/EVICTED，断言可取增量基线）。 */
    public static void resetMeshCounters() {
        MESH_VBO_CREATE.set(0L);
        MESH_VBO_DESTROY.set(0L);
        MESH_UPLOAD_BYTES.set(0L);
        INDEX_UPLOADS.set(0L);
        MESH_FULL_REBUILD.set(0L);
        MESH_GPU_EVICTED.set(0L);
    }

    /** 环形缓冲槽数：在飞的帧数 + 1，保证上一帧仍在用的槽不会被提前覆写。 */
    private static final int RING_SLOTS =
            com.jme3.renderer.vulkan.render.VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT + 1;

    /** @return 自进程启动（或上次 {@link #resetIndexUploadCount()}）以来的 IBO 重建次数 */
    public static long indexUploadCount() {
        return INDEX_UPLOADS.get();
    }

    /** 复位诊断计数（仅测试/demo 使用）。 */
    public static void resetIndexUploadCount() {
        INDEX_UPLOADS.set(0L);
    }

    private final VulkanDeferredReleaseQueue deferredReleaseQueue;
    private final IntSupplier frameIndexSupplier;

    private final VkResourceFactory rf;

    /**
     * Mesh → GPU 资源缓存。键是弱引用：场景图/几何体不再引用某个 Mesh 后，
     * 它会被 GC 回收，引用队列在下一帧把对应的 VkMeshGpu 释放掉。
     * （强引用缓存会让所有临时网格永久滞留，RTS 的战斗特效/单位拖尾曾因此慢泄漏。）
     */
    private final Map<MeshKey, VkMeshGpu> meshCache = new HashMap<>();
    private final ReferenceQueue<Mesh> collectedMeshes = new ReferenceQueue<>();

    /** GPU mesh 缓存代数：任何失效操作都会自增，供上层安全缓存 VkMeshGpu 引用。 */
    private long generation;

    public long generation() {
        return generation;
    }

    /**
     * VertexBuffer → 引用它的 MeshKey。值同样是弱引用，否则反向索引会强引用 Mesh，
     * 让 meshCache 的弱键永远无法回收。
     */
    private final Map<VertexBuffer, Set<MeshKey>> vbToMeshes = new IdentityHashMap<>();

    /** 实例化渲染的 per-instance 数据缓冲缓存（按 VertexBuffer 身份）。 */
    private final Map<VertexBuffer, VkBuffer> instanceBufferCache = new IdentityHashMap<>();

    /** 用于未提供属性的默认顶点缓冲（64 字节 0，配合 stride = 0 绑定）。 */
    private VkBuffer defaultVertexBuffer;

    public VulkanMeshManager(VkResourceFactory rf,
            VulkanDeferredReleaseQueue deferredReleaseQueue,
            IntSupplier frameIndexSupplier) {
        if (rf == null) {
            throw new IllegalArgumentException("rf is null");
        }
        this.rf = rf;
        this.deferredReleaseQueue = deferredReleaseQueue;
        this.frameIndexSupplier = frameIndexSupplier;
    }

    private VkBuffer createOptimalBuffer(VertexBuffer vb, Buffer data, int sizeBytes, int vkUsage) {
        boolean isDynamic = false;
        if (vb != null) {
            VertexBuffer.Usage usage = vb.getUsage();
            if (usage == VertexBuffer.Usage.Dynamic || usage == VertexBuffer.Usage.Stream) {
                isDynamic = true;
            }
        }

        if (isDynamic) {
            return createHostVisibleBuffer(data, sizeBytes, vkUsage);
        } else {
            return createDeviceLocalBuffer(data, sizeBytes, vkUsage);
        }
    }

    private VkBuffer createHostVisibleBuffer(Buffer data, int sizeBytes, int usage) {
        VkBuffer buffer = rf.createBuffer(
                sizeBytes,
                usage,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );
        MESH_VBO_CREATE.incrementAndGet();
        if (data != null) {
            rf.writeToMemory(buffer, data, sizeBytes);
            MESH_UPLOAD_BYTES.addAndGet(sizeBytes);
        }
        return buffer;
    }

    private VkBuffer createDeviceLocalBuffer(Buffer data, int sizeBytes, int usage) {
        VkBuffer stagingBuffer = rf.createBuffer(
                sizeBytes,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );

        if (data != null) {
            rf.writeToMemory(stagingBuffer, data, sizeBytes);
            // C7：device-local 上传同样计入字节数——旧实现只统计 host-visible 路径，
            // Usage.Static 的网格（jME 形状类默认）会让 [stats] meshUpload bytes 恒为 0。
            MESH_UPLOAD_BYTES.addAndGet(sizeBytes);
        }

        VkBuffer deviceBuffer = rf.createBuffer(
                sizeBytes,
                usage | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
        );
        MESH_VBO_CREATE.incrementAndGet();

        // 利用 Factory 内置的全局 Batch 异步拷贝
        rf.copyBuffer(stagingBuffer, deviceBuffer, sizeBytes);

        // 托管给 Factory 随队列提交时一并释放
        rf.destroyStagingBuffer(stagingBuffer);

        return deviceBuffer;
    }

    // 辅助数据结构：持有转换后数据的包装
    private static class ConvertedData {
        Buffer data;
        int bytes;
        boolean needsFree;
    }

    private ConvertedData convertVbData(VertexBuffer vb, VertexBuffer.Type type, int vertexCount,
            VertexBuffer interleaved) {
        ConvertedData out = new ConvertedData();
        if (vb == null) {
            if (type == VertexBuffer.Type.Color && vertexCount > 0) {
                out.bytes = vertexCount * 4 * 4;
                ByteBuffer colBB = memAlloc(out.bytes);
                for (int i = 0; i < vertexCount * 4; i++) {
                    colBB.putFloat(1.0f);
                }
                colBB.flip();
                out.data = colBB;
                out.needsFree = true;
            } else if (type == VertexBuffer.Type.TexCoord && vertexCount > 0) {
                out.bytes = vertexCount * 2 * 4;
                ByteBuffer uvBB = memAlloc(out.bytes);
                for (int i = 0; i < vertexCount * 2; i++) {
                    uvBB.putFloat(0.0f);
                }
                uvBB.flip();
                out.data = uvBB;
                out.needsFree = true;
            }
            return out;
        }

        VertexDataConverter.Result converted =
                VertexDataConverter.convert(vb, type, interleaved, vertexCount);
        if (converted == null) {
            return out;
        }
        out.data = converted.data;
        out.bytes = converted.bytes;
        out.needsFree = converted.allocated;
        return out;
    }

    /**
     * 获取（或更新）实例化渲染的 per-instance 数据缓冲。
     *
     * <p>jME 的 {@code InstancedGeometry} 通过     * {@code Renderer.renderMesh(mesh, lod, instanceCount, instanceData[])} 把
     * {@code Type.InstanceData} 缓冲单独传入，它并不挂在 Mesh 上，因此需要独立缓存。</p>
     */
    @Override
    public VkBuffer getOrCreateInstanceBuffer(VertexBuffer vb) {
        if (vb == null) {
            return null;
        }
        VkBuffer cached = instanceBufferCache.get(vb);
        if (cached != null && !vb.isUpdateNeeded()) {
            return cached;
        }

        VertexDataConverter.Result cd = VertexDataConverter.convert(
                vb, VertexBuffer.Type.InstanceData, null, 0);
        if (cd == null || cd.data == null) {
            return cached;
        }

        VkBuffer buffer = createOptimalBuffer(vb, cd.data, cd.bytes,
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (cd.allocated) {
            memFree((ByteBuffer) cd.data);
        }
        vb.clearUpdateNeeded();

        if (cached != null) {
            deferDestroyBuffer(cached);
        }
        instanceBufferCache.put(vb, buffer);
        return buffer;
    }

    @Override
    public VkBuffer getDefaultVertexBuffer() {
        if (defaultVertexBuffer == null) {
            ByteBuffer zeros = memAlloc(64);
            try {
                for (int i = 0; i < 64; i++) {
                    zeros.put(i, (byte) 0);
                }
                defaultVertexBuffer = rf.createBuffer(
                        64,
                        VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                rf.writeToMemory(defaultVertexBuffer, zeros, 64);
            } finally {
                memFree(zeros);
            }
        }
        return defaultVertexBuffer;
    }

    public VkMeshGpu getOrCreate(Mesh mesh) {
        if (mesh == null) {
            throw new IllegalArgumentException("mesh is null");
        }
        drainCollectedMeshes();

        MeshKey lookup = new MeshKey(mesh);
        VkMeshGpu cached = meshCache.get(lookup);
        if (cached != null) {
            return cached;
        }

        VkMeshGpu gpu = new VkMeshGpu();
        gpu.vertexCount = mesh.getVertexCount();

        // 【开启批量异步传输】：一次性向 GPU 队列抛过去所有的 Mesh Upload
        rf.beginTransferBatch();

        try {
            VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);
            gpu.interleavedSource = interleaved;
            for (VertexBuffer vb : mesh.getBufferList()) {
                VertexBuffer.Type type = vb.getBufferType();
                if (type == null || type == VertexBuffer.Type.Index
                        || type == VertexBuffer.Type.InterleavedData) {
                    continue;
                }

                ConvertedData cd = convertVbData(vb, type, gpu.vertexCount, interleaved);
                // 源缓冲必须无条件登记：转换不出数据（例如属性本身没有 data、靠
                // stride=0 默认绑定）也要记录，否则 vertexSourcesMatch() 永远认为
                // “属性被替换”，每帧都会 destroy + 重新上传。
                gpu.vbSources.put(type, vb);
                if (cd.data != null) {
                    VkBuffer vbo = createOptimalBuffer(vb, cd.data, cd.bytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
                    gpu.vbos.put(type, vbo);
                    if (cd.needsFree) {
                        memFree((ByteBuffer) cd.data);
                    }
                }
            }

            VertexBuffer idxVb = mesh.getBuffer(VertexBuffer.Type.Index);
            if (idxVb != null) {
                IndexBuffer ib = mesh.getIndexBuffer();
                if (ib != null && ib.getBuffer() != null) {
                    VertexBuffer.Format fmt = ib.getFormat();
                    int bytesPerIndex = (fmt == VertexBuffer.Format.UnsignedShort) ? 2 : 4;
                    int vkIndexType = (fmt == VertexBuffer.Format.UnsignedShort) ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32;
                    int indexCount = ib.size();
                    int indexBytes = indexCount * bytesPerIndex;

                    Buffer src = ib.getBuffer();
                    if (src instanceof ByteBuffer) {
                        src = ((ByteBuffer) src).duplicate();
                    } else if (src instanceof ShortBuffer) {
                        src = ((ShortBuffer) src).duplicate();
                    } else if (src instanceof IntBuffer) {
                        src = ((IntBuffer) src).duplicate();
                    }

                    // C7：空索引（size 0）不建 IBO——Vulkan 要求 VkBufferCreateInfo.size > 0，
                    // 0 字节分配会触发验证层报错。gpu.ibo 保持 null ⇒ 走非索引绘制路径。
                    if (src != null && indexCount > 0) {
                        src.clear();
                        gpu.ibo = createOptimalBuffer(idxVb, src, indexBytes, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
                        gpu.indexCount = indexCount;
                        gpu.vkIndexType = vkIndexType;
                        gpu.indexSource = idxVb;
                        gpu.indexDataLimit = idxVb.getData() != null ? idxVb.getData().limit() : -1;
                    }
                }
            }
        } finally {
            // 提交全部复制指令，让 GPU 在后台干活，杜绝死锁卡死主线程
            rf.endTransferBatch();
        }

        MeshKey key = new MeshKey(mesh, collectedMeshes);
        meshCache.put(key, gpu);
        indexMeshBuffers(key, mesh, gpu);
        return gpu;
    }

    /**
     * 每次绘制前同步 jME 侧的 Mesh 变更（取代旧的“只扫描 isUpdateNeeded”逻辑）。
     *
     * <p>覆盖三种情况：</p>
     * <ol>
     *   <li>同一个 {@link VertexBuffer} 对象被 {@code updateData(...)}：走
     *       {@link #updateBufferDataFast}，失败才降级完整重建；</li>
     *   <li>整个 buffer 被替换（{@code Mesh.clearBuffer(...)} + {@code Mesh.setBuffer(...)}，
     *       地形 LOD 就是这样重写索引）：布局兼容 → 按属性换单个 VBO（必要时同帧补 IBO），
     *       不兼容才 destroy；</li>
     *   <li>属性被删除 / 交错块身份变化：完整重建，避免 GPU 侧继续绑定已不存在的属性。</li>
     * </ol>
     *
     * @return refresh 后缓存条目仍有效时返回该 {@link VkMeshGpu}（调用方可直接用于提交，
     *         省去一次 mesh 查找）；无缓存条目或发生了整网格重建时返回 null，
     *         调用方必须经 {@link #getOrCreate(Mesh)} 重新解析。
     */
    @Override
    public VkMeshGpu refresh(Mesh mesh) {
        if (mesh == null) {
            return null;
        }
        drainCollectedMeshes();
        MeshKey lookup = new MeshKey(mesh);
        VkMeshGpu gpu = meshCache.get(lookup);
        if (gpu == null) {
            // 还没上传过（或刚被销毁）：上传时会读取当前数据，这里只需清标记。
            clearUpdateFlags(mesh);
            return null;
        }

        // 1) 同一 VertexBuffer 对象内的数据更新
        for (VertexBuffer vb : mesh.getBufferList()) {
            if (vb == null || !vb.isUpdateNeeded()) {
                continue;
            }
            updateOrDestroyByVertexBuffer(vb);
            vb.clearUpdateNeeded();
            if (!meshCache.containsKey(lookup)) {
                // updateBufferDataFast 失败 → 已降级为完整重建，交给 getOrCreate
                clearUpdateFlags(mesh);
                return null;
            }
        }

        // 2) buffer 被整体替换 / 删除。缓存条目只会被移除、不会被替换（put 仅发生在
        //    getOrCreate），所以上面的 gpu 引用全程有效，无需第二次查找。
        switch (MeshBufferState.decideRefreshAction(mesh, gpu)) {
            case REUSE:
                clearUpdateFlags(mesh);
                return gpu;

            case REFRESH_INDEX:
                if (!refreshIndex(mesh, gpu)) {
                    MESH_FULL_REBUILD.incrementAndGet();
                    destroy(mesh);
                    clearUpdateFlags(mesh);
                    return null;
                }
                // 索引 VertexBuffer 可能被整体替换（地形 LOD），反向索引要跟着换，
                // 否则 updateData() 的 fast-path 找不到这个网格。
                indexMeshBuffers(mesh, gpu);
                clearUpdateFlags(mesh);
                return gpu;

            case REUPLOAD_VBOS:
                // jME 的 BitmapText / 动态几何每次刷新都会用新的 VertexBuffer 覆盖属性。
                // 只要属性集合与布局不变，就按“换缓冲”重建单个 VBO，而不是销毁整个网格
                // —— 整网格重建会触发一次 vkQueueSubmit + fence 等待，每帧重建几个网格
                // 就能把帧率压到十几帧（RTS 的小地图/BitmapText 都踩过）。
                if (!reuploadReplacedVertexBuffers(mesh, gpu)) {
                    // 决策认为兼容但执行失败：防御性降级为整网格重建。
                    MESH_FULL_REBUILD.incrementAndGet();
                    destroy(mesh);
                    clearUpdateFlags(mesh);
                    return null;
                }
                // 决策层属性优先（继承 pre-C6 的短路顺序，有意为之）：索引若也在同帧被换，
                // 这里补上 IBO，否则本帧会用旧 indexCount 绘制、下一帧才自愈。
                // reupload 尾部已调 indexMeshBuffers 更新反向索引，refreshIndex 成功后无需再调。
                if (MeshBufferState.indexChanged(mesh, gpu.indexSource, gpu.indexDataLimit)
                        && !refreshIndex(mesh, gpu)) {
                    MESH_FULL_REBUILD.incrementAndGet();
                    destroy(mesh);
                    clearUpdateFlags(mesh);
                    return null;
                }
                clearUpdateFlags(mesh);
                return gpu;

            case FULL_REBUILD:
            default:
                MESH_FULL_REBUILD.incrementAndGet();
                destroy(mesh);
                clearUpdateFlags(mesh);
                return null;
        }
    }

    /**
     * 顶点属性被整批替换时，只重建发生变化的 VBO。
     *
     * <p>对应 jME 的常见写法（{@code BitmapText} 每次刷新文字、动态几何每帧重建都
     * 会 {@code Mesh.setBuffer(...)} 一批新 {@link VertexBuffer}）：只要布局兼容，
     * 就没必要丢掉整个 {@link VkMeshGpu}。这里直接创建 host-visible 缓冲并写内存，
     * 避免走 device-local 的 staging + 队列提交（那种路径每次都要等 fence）。</p>
     *
     * <p>属性集合本身变化（新增/删除类型、空网格第一次写出数据）也按类型增量处理：
     * 新增类型上传、删除类型销毁对应 VBO，不再降级为整网格重建。</p>
     *
     * @return false 表示交错块或属性布局不兼容，调用方应降级为完整重建
     */
    private boolean reuploadReplacedVertexBuffers(Mesh mesh, VkMeshGpu gpu) {
        if (!MeshBufferState.vertexReplacementIsCompatible(mesh, gpu)) {
            return false;
        }
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);

        java.util.EnumMap<VertexBuffer.Type, VertexBuffer> current =
                new java.util.EnumMap<>(VertexBuffer.Type.class);
        for (VertexBuffer vb : mesh.getBufferList()) {
            if (vb == null) {
                continue;
            }
            VertexBuffer.Type type = vb.getBufferType();
            if (type == null || type == VertexBuffer.Type.Index
                    || type == VertexBuffer.Type.InterleavedData) {
                continue;
            }
            current.put(type, vb);
        }

        int vertexCount = mesh.getVertexCount();

        // 1) 删除已经不在 mesh 上的属性
        for (java.util.Iterator<VertexBuffer.Type> it = gpu.vbSources.keySet().iterator();
                it.hasNext();) {
            VertexBuffer.Type type = it.next();
            if (current.containsKey(type)) {
                continue;
            }
            VkBuffer stale = gpu.vbos.remove(type);
            if (stale != null) {
                deferDestroyBuffer(stale);
            }
            it.remove();
            generation++;
        }

        // 2) 新增/替换的属性：有数据就上传，没数据只登记源缓冲（stride=0 默认绑定）
        for (java.util.Map.Entry<VertexBuffer.Type, VertexBuffer> e : current.entrySet()) {
            VertexBuffer.Type type = e.getKey();
            VertexBuffer now = e.getValue();
            if (gpu.vbSources.get(type) == now) {
                continue;
            }

            ConvertedData cd = convertVbData(now, type, vertexCount, interleaved);
            VkBuffer previous = gpu.vbos.get(type);
            if (cd.data == null) {
                // 当前没有可上传的数据：不能继续绑定旧 VBO（否则采样到过期顶点）
                if (previous != null) {
                    gpu.vbos.remove(type);
                    gpu.vboRings.remove(type);
                    deferDestroyBuffer(previous);
                }
            } else {
                VkBuffer vbo = writeToRing(gpu, type, cd, false);
                if (cd.needsFree) {
                    memFree((ByteBuffer) cd.data);
                }
                if (vbo != null) {
                    gpu.vbos.put(type, vbo);
                }
                if (type == VertexBuffer.Type.Position) {
                    gpu.vertexCount = now.getNumElements() > 0
                            ? now.getNumElements() : vertexCount;
                }
            }
            gpu.vbSources.put(type, now);
            generation++;
        }

        gpu.interleavedSource = interleaved;
        // 属性对象整体换了：反向索引同步（O(属性数)），保证 updateData() 快路径可用
        indexMeshBuffers(mesh, gpu);
        return true;
    }

    /**
     * 只重建索引缓冲（地形 LOD 每帧都可能触发，不能重传整套顶点属性）。
     *
     * @return false 表示索引数据不可用，调用方应降级为完整重建
     */
    private boolean refreshIndex(Mesh mesh, VkMeshGpu gpu) {
        VertexBuffer idxVb = mesh.getBuffer(VertexBuffer.Type.Index);
        if (idxVb == null) {
            if (gpu.ibo != null) {
                deferDestroyBuffer(gpu.ibo);
                gpu.ibo = null;
            }
            gpu.indexCount = 0;
            gpu.indexSource = null;
            gpu.indexDataLimit = -1;
            return true;
        }

        IndexBuffer ib = mesh.getIndexBuffer();
        if (ib == null || ib.getBuffer() == null) {
            return false;
        }
        int bytesPerIndex = (ib.getFormat() == VertexBuffer.Format.UnsignedShort) ? 2 : 4;
        int count = ib.size();
        if (count <= 0) {
            return false;
        }

        Buffer src = dupAndClear(ib.getBuffer());
        if (src == null) {
            return false;
        }
        ConvertedData cd = new ConvertedData();
        cd.data = src;
        cd.bytes = count * bytesPerIndex;
        // 索引同样走环形槽：地形 LOD / 动态索引每帧替换时不再 VMA 分配
        VkBuffer newIbo = writeToRing(gpu, VertexBuffer.Type.Index, cd, true);
        if (newIbo == null) {
            return false;
        }
        gpu.ibo = newIbo;
        gpu.indexCount = count;
        gpu.vkIndexType = (bytesPerIndex == 2) ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32;
        gpu.indexSource = idxVb;
        gpu.indexDataLimit = idxVb.getData() != null ? idxVb.getData().limit() : -1;
        INDEX_UPLOADS.incrementAndGet();
        return true;
    }

    private static void clearUpdateFlags(Mesh mesh) {
        for (VertexBuffer vb : mesh.getBufferList()) {
            if (vb != null) {
                vb.clearUpdateNeeded();
            }
        }
    }

    /**
     * 【核心 Fast-Path】: 无损原地刷新动态顶点内容
     */
    @Override
    public boolean updateBufferDataFast(Mesh mesh, VertexBuffer vb) {
        VkMeshGpu gpu = meshCache.get(new MeshKey(mesh));
        if (gpu == null) {
            return false;
        }

        boolean isIndex = (vb.getBufferType() == VertexBuffer.Type.Index);
        VkBuffer vbo = isIndex ? gpu.ibo : gpu.vbos.get(vb.getBufferType());

        if (vbo == null) {
            // 属性没有 GPU 缓冲（无数据，走 stride=0 默认绑定）：只有确实没有可上传
            // 数据时才视为“无需更新”，否则降级重建（数据是后补的同一对象）。
            if (!isIndex && gpu.vbSources.get(vb.getBufferType()) == vb) {
                boolean hasData = vb.getData() != null
                        || mesh.getBuffer(VertexBuffer.Type.InterleavedData) != null;
                if (!hasData) {
                    return true;
                }
            }
            return false;
        }

        int bytes;
        Buffer finalData = null;
        boolean needFree = false;

        if (isIndex) {
            IndexBuffer ib = mesh.getIndexBuffer();
            if (ib == null || ib.getBuffer() == null) {
                return false;
            }
            int bytesPerIndex = (ib.getFormat() == VertexBuffer.Format.UnsignedShort) ? 2 : 4;
            bytes = ib.size() * bytesPerIndex;

            Buffer src = ib.getBuffer();
            if (src instanceof ByteBuffer) {
                finalData = ((ByteBuffer) src).duplicate();
            } else if (src instanceof ShortBuffer) {
                finalData = ((ShortBuffer) src).duplicate();
            } else if (src instanceof IntBuffer) {
                finalData = ((IntBuffer) src).duplicate();
            }
            if (finalData != null) {
                finalData.clear();
            }
        } else {
            ConvertedData cd = convertVbData(vb, vb.getBufferType(), mesh.getVertexCount(),
                    mesh.getBuffer(VertexBuffer.Type.InterleavedData));
            if (cd.data == null) {
                return false;
            }
            bytes = cd.bytes;
            finalData = cd.data;
            needFree = cd.needsFree;
        }

        if (finalData == null) {
            return false;
        }

        // 【环形槽】：动态数据写入当前帧槽，稳态下不再创建/销毁 VMA 分配。
        // 注意：这里不要求 vbo 原本就是 host-visible。jME 的 VertexBuffer 默认 usage=Static，
        // 初始上传会落到 device-local；如果只在 host-visible 时才走快路径，那么
        // 「每帧 updateData」会一直回落到 destroy+重建（RTS 的 MeshTrail 就是这样，
        // 实测 ~120 次 VMA 创建/帧）。首次更新时升级为 host-visible 环形槽即可。
        {
            ConvertedData cd = new ConvertedData();
            cd.data = finalData;
            cd.bytes = bytes;
            VkBuffer newVbo = writeToRing(gpu, vb.getBufferType(), cd, isIndex);
            if (newVbo != null) {
                if (isIndex) {
                    gpu.ibo = newVbo;
                    gpu.indexCount = mesh.getIndexBuffer().size();
                    gpu.indexSource = vb;
                    gpu.indexDataLimit = vb.getData() != null ? vb.getData().limit() : -1;
                    INDEX_UPLOADS.incrementAndGet();
                } else {
                    gpu.vbos.put(vb.getBufferType(), newVbo);
                    gpu.vbSources.put(vb.getBufferType(), vb);
                    if (vb.getBufferType() == VertexBuffer.Type.Position) {
                        gpu.vertexCount = vb.getNumElements() > 0
                                ? vb.getNumElements()
                                : mesh.getVertexCount();
                    }
                }
                if (needFree) {
                    memFree((ByteBuffer) finalData);
                }
                return true;
            }
        }

        if (needFree) {
            memFree((ByteBuffer) finalData);
        }
        return false;
    }

    // 提供给上层的智能判定入口
    public void updateOrDestroyByVertexBuffer(VertexBuffer vb) {
        if (vb == null) {
            return;
        }
        generation++;
        Set<MeshKey> keys = vbToMeshes.get(vb);
        if (keys == null || keys.isEmpty()) {
            return;
        }

        java.util.ArrayList<Mesh> affected = new java.util.ArrayList<>(keys.size());
        java.util.Iterator<MeshKey> it = keys.iterator();
        while (it.hasNext()) {
            MeshKey key = it.next();
            Mesh mesh = key.get();
            if (mesh == null) {
                // Mesh 已被 GC：从反向索引里剔除，GPU 资源交给引用队列回收
                it.remove();
                continue;
            }
            affected.add(mesh);
        }
        if (keys.isEmpty()) {
            vbToMeshes.remove(vb);
        }

        for (Mesh mesh : affected) {
            // 如果不能原址复写，就暴力销毁触发下次重建（降级）
            if (!updateBufferDataFast(mesh, vb)) {
                destroy(mesh);
            }
        }
    }

    // 以前旧的接口，现直接路由到智能更新
    public void destroyByVertexBuffer(VertexBuffer vb) {
        updateOrDestroyByVertexBuffer(vb);
    }

    public void destroy(Mesh mesh) {
        generation++;
        VkMeshGpu gpu = meshCache.remove(new MeshKey(mesh));
        if (gpu == null) {
            return;
        }
        destroyGpuBuffers(gpu);
        unindexMesh(mesh, gpu);
    }

    /**
     * 回收所有 Mesh 已被 GC 的 GPU 资源。
     *
     * <p>在渲染线程的 {@link #getOrCreate}/{@link #refresh} 入口调用；VkBuffer 的
     * 实际销毁仍走 {@link VulkanDeferredReleaseQueue}，避免在飞帧仍引用旧缓冲。</p>
     */
    private void drainCollectedMeshes() {
        Reference<? extends Mesh> reference;
        while ((reference = collectedMeshes.poll()) != null) {
            MeshKey key = (MeshKey) reference;
            VkMeshGpu gpu = meshCache.remove(key);
            if (gpu == null) {
                continue;
            }
            generation++;
            MESH_GPU_EVICTED.incrementAndGet();
            destroyGpuBuffers(gpu);
            unindexMeshKey(key, gpu);
        }
    }

    /** 释放一个 VkMeshGpu 的 VBO/IBO（环形槽只释放槽本身，避免重复销毁别名）。 */
    private void destroyGpuBuffers(VkMeshGpu gpu) {
        for (Map.Entry<VertexBuffer.Type, VkBuffer> e : gpu.vbos.entrySet()) {
            if (!gpu.vboRings.containsKey(e.getKey())) {
                deferDestroyBuffer(e.getValue());
            }
        }
        for (VkBuffer[] ring : gpu.vboRings.values()) {
            for (VkBuffer b : ring) {
                deferDestroyBuffer(b);
            }
        }
        gpu.vboRings.clear();
        if (gpu.iboRing != null) {
            for (VkBuffer b : gpu.iboRing) {
                deferDestroyBuffer(b);
            }
            gpu.iboRing = null;
        } else if (gpu.ibo != null) {
            deferDestroyBuffer(gpu.ibo);
        }
    }

    public void destroyAll() {
        generation++;
        for (VkMeshGpu gpu : meshCache.values()) {
            if (gpu == null) {
                continue;
            }
            destroyGpuBuffers(gpu);
            gpu.indexedBuffers.clear();
        }
        meshCache.clear();
        vbToMeshes.clear();
        // 已注册但尚未 poll 的弱引用没有对应 GPU 资源了，清空避免后续误处理
        while (collectedMeshes.poll() != null) {
            // discard
        }
        for (VkBuffer b : instanceBufferCache.values()) {
            deferDestroyBuffer(b);
        }
        instanceBufferCache.clear();
        if (defaultVertexBuffer != null) {
            deferDestroyBuffer(defaultVertexBuffer);
            defaultVertexBuffer = null;
        }
    }

    private static Buffer dupAndClear(Buffer src) {
        if (src == null) {
            return null;
        }
        Buffer copy = src.duplicate();
        copy.clear();
        return copy;
    }

    private void indexMeshBuffers(Mesh mesh, VkMeshGpu gpu) {
        if (mesh == null || gpu == null) {
            return;
        }
        indexMeshBuffers(new MeshKey(mesh), mesh, gpu);
    }

    private void indexMeshBuffers(MeshKey key, Mesh mesh, VkMeshGpu gpu) {
        if (key == null || mesh == null || gpu == null) {
            return;
        }
        unindexMeshKey(key, gpu);
        for (VertexBuffer vb : mesh.getBufferList().getArray()) {
            if (vb == null) {
                continue;
            }
            vbToMeshes.computeIfAbsent(vb, k -> new HashSet<>()).add(key);
            gpu.indexedBuffers.add(vb);
        }
    }

    /**
     * 只摘掉这个网格自己登记过的 {@link VertexBuffer}（O(属性数)）。
     *
     * <p>旧实现遍历整个 {@code vbToMeshes}（所有缓存网格的所有 VB），每次
     * destroy/getOrCreate 都是 O(全部 VB)。大型场景（RTS 的舰队/小地图/图标）
     * 里这一处会吃掉 80% 以上的 CPU。</p>
     */
    private void unindexMesh(Mesh mesh, VkMeshGpu gpu) {
        if (mesh == null) {
            return;
        }
        unindexMeshKey(new MeshKey(mesh), gpu);
    }

    private void unindexMeshKey(MeshKey key, VkMeshGpu gpu) {
        if (gpu == null || gpu.indexedBuffers.isEmpty()) {
            return;
        }
        for (VertexBuffer vb : gpu.indexedBuffers) {
            Set<MeshKey> set = vbToMeshes.get(vb);
            if (set == null) {
                continue;
            }
            if (key != null) {
                set.remove(key);
            }
            set.removeIf(collected -> collected.get() == null);
            if (set.isEmpty()) {
                vbToMeshes.remove(vb);
            }
        }
        gpu.indexedBuffers.clear();
    }

    private void deferDestroyBuffer(VkBuffer b) {
        if (b == null) {
            return;
        }
        MESH_VBO_DESTROY.incrementAndGet();
        if (deferredReleaseQueue == null || frameIndexSupplier == null) {
            rf.destroyBuffer(b);
            return;
        }
        deferredReleaseQueue.enqueue(frameIndexSupplier.getAsInt(), () -> rf.destroyBuffer(b));
    }

    /** 当前帧槽位（0..RING_SLOTS-1）。 */
    private int ringSlot() {
        if (frameIndexSupplier == null) {
            return 0;
        }
        return Math.floorMod(frameIndexSupplier.getAsInt(), RING_SLOTS);
    }

    /**
     * 把动态数据写进 {@code (mesh, type)} 的环形槽并返回该槽。
     *
     * <p>取代「销毁旧 buffer + 新建 buffer」的孤儿化：稳态下每帧只做一次
     * {@code memCopy}，不再有 VMA 分配/释放。槽数 = 在飞帧数 + 1，因此上一帧
     * 命令缓冲仍在引用的槽不会被提前覆写。</p>
     */
    private VkBuffer writeToRing(VkMeshGpu gpu, VertexBuffer.Type type, ConvertedData cd,
            boolean index) {
        if (cd == null || cd.data == null || cd.bytes <= 0) {
            return null;
        }
        int usage = index ? VK_BUFFER_USAGE_INDEX_BUFFER_BIT : VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
        VkBuffer[] ring = index ? gpu.iboRing : gpu.vboRings.get(type);
        if (ring == null) {
            ring = new VkBuffer[RING_SLOTS];
            if (index) {
                gpu.iboRing = ring;
                if (gpu.ibo != null) {
                    VkBuffer stale = gpu.ibo;
                    gpu.ibo = null;
                    deferDestroyBuffer(stale);
                }
            } else {
                gpu.vboRings.put(type, ring);
                // 首次建立环形槽时，把初始上传的独立 buffer 退役
                VkBuffer stale = gpu.vbos.remove(type);
                if (stale != null) {
                    deferDestroyBuffer(stale);
                }
            }
        }
        int slot = ringSlot();
        VkBuffer target = ring[slot];
        if (target == null || target.capacity < cd.bytes) {
            VkBuffer fresh = createHostVisibleBuffer(null, cd.bytes, usage);
            if (target != null) {
                deferDestroyBuffer(target);
            }
            ring[slot] = fresh;
            target = fresh;
        }
        rf.writeToMemory(target, cd.data, cd.bytes);
        MESH_UPLOAD_BYTES.addAndGet(cd.bytes);
        return target;
    }

    /**
     * 弱引用 Mesh 键：按引用身份比较（Mesh 未覆写 equals/hashCode）。
     *
     * <p>注册到 {@link #collectedMeshes} 的键在 Mesh 被 GC 后进入引用队列，
     * {@link #drainCollectedMeshes()} 据此释放对应的 GPU 缓冲。</p>
     */
    private static final class MeshKey extends WeakReference<Mesh> {

        private final int hash;

        MeshKey(Mesh mesh) {
            super(mesh);
            this.hash = System.identityHashCode(mesh);
        }

        MeshKey(Mesh mesh, ReferenceQueue<Mesh> queue) {
            super(mesh, queue);
            this.hash = System.identityHashCode(mesh);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof MeshKey)) {
                return false;
            }
            Mesh mesh = get();
            return mesh != null && mesh == ((MeshKey) other).get();
        }
    }
}
