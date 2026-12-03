package com.jme3.renderer.vulkan.mesh;

import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;

import java.nio.Buffer;
import java.util.Map;

/**
 * 判断 jME {@link Mesh} 当前的 buffer 组成，相对“上次上传 GPU 时的快照”是否变化。
 *
 * <p>后端按 {@link Mesh} 身份缓存 {@link VkMeshGpu}，而 jME 允许应用整体替换
 * 一个 {@link VertexBuffer}：</p>
 *
 * <pre>
 *   mesh.clearBuffer(VertexBuffer.Type.Index);
 *   mesh.setBuffer(VertexBuffer.Type.Index, 3, newIndexData);
 * </pre>
 *
 * <p>这正是 {@code TerrainPatch} 的 LOD 更新方式（{@code UpdatedTerrainPatch.updateAll()}）。
 * 新 buffer 与旧 buffer 不是同一个对象，且 {@code VertexBuffer.isUpdateNeeded()}
 * 无法把“谁被换掉了”告诉后端，因此必须按对象身份比较。本类只做纯 CPU 比较，
 * 便于单元测试。</p>
 */
public final class MeshBufferState {

    private MeshBufferState() {
    }

    /**
     * 顶点属性（除 {@code Index} / {@code InterleavedData} 外）与交错块是否仍与快照一致。
     *
     * @param mesh              当前 mesh
     * @param sources           上次上传时每个属性使用的 {@link VertexBuffer}
     * @param interleavedSource 上次上传时使用的 {@code Type.InterleavedData}
     * @return true 表示无需重建任何顶点缓冲
     */
    public static boolean vertexSourcesMatch(Mesh mesh,
            Map<VertexBuffer.Type, VertexBuffer> sources,
            VertexBuffer interleavedSource) {
        if (mesh == null) {
            return true;
        }
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);
        if (interleaved != interleavedSource) {
            return false;
        }

        Map<VertexBuffer.Type, VertexBuffer> snapshot = sources != null ? sources : Map.of();
        int seen = 0;
        for (VertexBuffer vb : mesh.getBufferList()) {
            if (vb == null) {
                continue;
            }
            VertexBuffer.Type type = vb.getBufferType();
            if (type == null
                    || type == VertexBuffer.Type.Index
                    || type == VertexBuffer.Type.InterleavedData) {
                continue;
            }
            if (snapshot.get(type) != vb) {
                return false;
            }
            seen++;
        }
        // buffer 被删除：快照里多出来的类型同样意味着 GPU 侧有陈旧属性。
        return seen == snapshot.size();
    }

    /**
     * 索引缓冲是否被整体替换，或同一对象的数据长度发生变化。
     *
     * <p>同一对象上的 {@code VertexBuffer.updateData(...)} 会把 {@code limit()}
     * 设为新值并标记 {@code isUpdateNeeded()}；长度变化（地形 LOD 索引长度不同）
     * 必须重传，否则 {@code indexCount} 会停留在旧值。</p>
     *
     * @param mesh        当前 mesh
     * @param indexSource 上次上传 IBO 时使用的 {@link VertexBuffer}
     * @param indexLimit  上次上传时的 {@code data.limit()}（-1 表示无数据）
     * @return true 表示需要重新上传索引缓冲
     */
    public static boolean indexChanged(Mesh mesh, VertexBuffer indexSource, int indexLimit) {
        VertexBuffer current = mesh != null ? mesh.getBuffer(VertexBuffer.Type.Index) : null;
        if (current != indexSource) {
            return true;
        }
        if (current == null) {
            return false;
        }
        Buffer data = current.getData();
        if (data == null) {
            return false;
        }
        return data.limit() != indexLimit;
    }

    /**
     * 对“已缓存”的 mesh，{@code VulkanMeshManager.refresh} 应采取的动作。
     *
     * <p>纯 CPU 决策（无 GPU 副作用），执行层把每个值映射到对应操作：</p>
     * <ul>
     *   <li>{@link #REUSE} → 直接复用原 {@link VkMeshGpu}，不重传任何缓冲；</li>
     *   <li>{@link #REFRESH_INDEX} → 只重建 IBO（{@code indexUploadCount()} +1），仍复用原对象；</li>
     *   <li>{@link #REUPLOAD_VBOS} → 增量重建被替换的 VBO，仍复用原对象；执行层在 reupload
     *       成功后还会检查同帧索引变更并补 IBO（见 {@link #decideRefreshAction} 的优先级说明）；</li>
     *   <li>{@link #FULL_REBUILD} → destroy 整个网格并返回 null，调用方必须经
     *       {@code getOrCreate} 重新上传。</li>
     * </ul>
     */
    public enum RefreshAction {
        REUSE,
        REFRESH_INDEX,
        REUPLOAD_VBOS,
        FULL_REBUILD
    }

    /**
     * 组合 {@link #vertexSourcesMatch} / {@link #indexChanged} /
     * {@link #vertexReplacementIsCompatible}，给出 refresh 的完整决策。
     *
     * <p><b>优先级（有意为之，继承 pre-C6 内联顺序）</b>：属性不匹配先于索引变更判定。
     * 同帧既换属性又换索引时返回 {@link RefreshAction#REUPLOAD_VBOS}（兼容）或
     * {@link RefreshAction#FULL_REBUILD}（不兼容），索引变更由执行层在 reupload 成功后补做
     * （destroy 路径则随整网格重建一并覆盖）。不要把这个顺序“修正”成索引优先——
     * 属性替换是 BitmapText/动态几何的每帧常态，索引同帧双换才是罕见路径。</p>
     */
    public static RefreshAction decideRefreshAction(Mesh mesh, VkMeshGpu gpu) {
        if (!vertexSourcesMatch(mesh, gpu.vbSources, gpu.interleavedSource)) {
            return vertexReplacementIsCompatible(mesh, gpu)
                    ? RefreshAction.REUPLOAD_VBOS : RefreshAction.FULL_REBUILD;
        }
        if (indexChanged(mesh, gpu.indexSource, gpu.indexDataLimit)) {
            return RefreshAction.REFRESH_INDEX;
        }
        return RefreshAction.REUSE;
    }

    /**
     * 顶点属性被整体替换时，能否“换缓冲”增量重建（而不是整网格重建）。
     *
     * <p>条件：交错块身份不变，且每个仍存在的属性与旧源布局一致
     * （分量数 / 格式 / stride）。新增、删除的属性不在此列——它们按类型增量处理。</p>
     */
    public static boolean vertexReplacementIsCompatible(Mesh mesh, VkMeshGpu gpu) {
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);
        if (interleaved != gpu.interleavedSource) {
            return false;
        }
        for (VertexBuffer vb : mesh.getBufferList()) {
            if (vb == null) {
                continue;
            }
            VertexBuffer.Type type = vb.getBufferType();
            if (type == null
                    || type == VertexBuffer.Type.Index
                    || type == VertexBuffer.Type.InterleavedData) {
                continue;
            }
            VertexBuffer old = gpu.vbSources.get(type);
            if (old != null && old != vb && !sameBufferLayout(old, vb)) {
                return false;
            }
        }
        return true;
    }

    /** 两个 VertexBuffer 的 GPU 布局（分量/格式/stride）是否相同。 */
    public static boolean sameBufferLayout(VertexBuffer a, VertexBuffer b) {
        return a.getNumComponents() == b.getNumComponents()
                && a.getFormat() == b.getFormat()
                && a.getStride() == b.getStride();
    }
}
