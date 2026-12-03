package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.mesh.MeshBufferState;
import com.jme3.renderer.vulkan.mesh.MeshBufferState.RefreshAction;
import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.util.BufferUtils;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * {@link MeshBufferState#decideRefreshAction} 的 CPU 回归测试（C6）。
 *
 * <p>{@code VulkanMeshManager.refresh} 按本决策返回“原 VkMeshGpu”或 null：
 * REUSE / REFRESH_INDEX / REUPLOAD_VBOS 都复用原对象（后两者分别触发 IBO 重建、
 * VBO 增量重传），FULL_REBUILD 则 destroy 并让调用方经 getOrCreate 重新上传。
 * 这里只测决策本身，不创建任何 GPU 资源。</p>
 */
class MeshRefreshDecisionTest {

    private static Mesh newMesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f});
        mesh.setBuffer(VertexBuffer.Type.TexCoord, 2,
                new float[]{0f, 0f, 1f, 0f, 0f, 1f});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2});
        return mesh;
    }

    /** 模拟 getOrCreate 上传后缓存里保存的源快照。 */
    private static VkMeshGpu snapshotOf(Mesh mesh) {
        VkMeshGpu gpu = new VkMeshGpu();
        for (VertexBuffer vb : mesh.getBufferList()) {
            VertexBuffer.Type type = vb.getBufferType();
            if (type == null || type == VertexBuffer.Type.Index
                    || type == VertexBuffer.Type.InterleavedData) {
                continue;
            }
            gpu.vbSources.put(type, vb);
        }
        VertexBuffer index = mesh.getBuffer(VertexBuffer.Type.Index);
        gpu.indexSource = index;
        gpu.indexDataLimit = index.getData() != null ? index.getData().limit() : -1;
        gpu.interleavedSource = mesh.getBuffer(VertexBuffer.Type.InterleavedData);
        return gpu;
    }

    @Test
    void unchangedMeshReusesTheCachedGpu() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        assertEquals(RefreshAction.REUSE, MeshBufferState.decideRefreshAction(mesh, gpu),
                "buffer 身份未变 → 原 gpu，不重传任何缓冲");
    }

    @Test
    void inPlaceAttributeUpdateStillReusesTheCachedGpu() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 同一 VertexBuffer 对象上的 updateData：由 refresh 的 isUpdateNeeded 循环处理，
        // 决策层不应把它当成“属性被替换”。
        mesh.getBuffer(VertexBuffer.Type.Position)
                .updateData(BufferUtils.createFloatBuffer(0f, 0f, 0f, 3f, 0f, 0f, 0f, 3f, 0f));

        assertEquals(RefreshAction.REUSE, MeshBufferState.decideRefreshAction(mesh, gpu));
    }

    @Test
    void replacedIndexOnlyRebuildsTheIbo() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 地形 LOD 的更新方式：整体换掉索引 VertexBuffer。
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{2, 1, 0});

        assertEquals(RefreshAction.REFRESH_INDEX, MeshBufferState.decideRefreshAction(mesh, gpu),
                "index 被替换 → 只重建 IBO（indexUploadCount()+1），仍返回原 gpu");
    }

    @Test
    void removedIndexStillGoesThroughTheIboPath() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        mesh.clearBuffer(VertexBuffer.Type.Index);

        assertEquals(RefreshAction.REFRESH_INDEX, MeshBufferState.decideRefreshAction(mesh, gpu),
                "索引被删除也要走 refreshIndex（清掉旧 IBO），不能整网格重建");
    }

    @Test
    void compatibleAttributeReplacementReuploadsVbosOnly() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // BitmapText / 动态几何：换一批新的 VertexBuffer，但布局不变。
        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f});

        assertEquals(RefreshAction.REUPLOAD_VBOS, MeshBufferState.decideRefreshAction(mesh, gpu),
                "布局兼容的换缓冲 → 增量重建 VBO，仍返回原 gpu");
    }

    @Test
    void sameFrameIndexAndCompatibleAttributeReplacementStillReuploadsVbos() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 同帧既换属性（布局兼容）又换索引：决策层属性优先，返回 REUPLOAD_VBOS；
        // IBO 由执行层在 reupload 成功后补做（refreshIndex），不会漏到下一帧。
        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f});
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{1, 2, 0});

        assertEquals(RefreshAction.REUPLOAD_VBOS, MeshBufferState.decideRefreshAction(mesh, gpu),
                "属性优先是有意顺序（继承 pre-C6），不要改成索引优先");
    }

    @Test
    void sameFrameIndexAndIncompatibleAttributeReplacementForcesFullRebuild() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 同帧双换但属性布局不兼容：整网格重建，索引变更随 destroy + getOrCreate 一并覆盖。
        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 2, new float[]{0f, 0f, 1f, 0f, 0f, 1f});
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{1, 2, 0});

        assertEquals(RefreshAction.FULL_REBUILD, MeshBufferState.decideRefreshAction(mesh, gpu));
    }

    @Test
    void incompatibleAttributeReplacementForcesFullRebuild() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 分量数变了（vec3 → vec2）：GPU 布局不兼容，只能整网格重建。
        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 2, new float[]{0f, 0f, 1f, 0f, 0f, 1f});

        assertEquals(RefreshAction.FULL_REBUILD, MeshBufferState.decideRefreshAction(mesh, gpu),
                "顶点属性替换布局不兼容 → destroy，refresh 返回 null");
    }

    @Test
    void interleavedBlockRemovalForcesFullRebuild() {
        Mesh mesh = newMesh();
        VkMeshGpu gpu = snapshotOf(mesh);

        // 模拟“上传时 mesh 带交错块”：getOrCreate 会记下当时的 InterleavedData 对象。
        // （jME 的 setInterleaved() 会把属性数据置 null，CPU 测试里手工构造这个快照。）
        VertexBuffer oldInterleaved = new VertexBuffer(VertexBuffer.Type.InterleavedData);
        oldInterleaved.setupData(VertexBuffer.Usage.Static, 1,
                VertexBuffer.Format.UnsignedByte, BufferUtils.createByteBuffer(64));
        gpu.interleavedSource = oldInterleaved;

        // 交错块被移除：当前 mesh 上没有 InterleavedData，与快照身份不符 →
        // GPU 侧仍是旧的交错布局，只能整网格重建。
        assertFalse(mesh.getBuffer(VertexBuffer.Type.InterleavedData) == oldInterleaved);

        assertEquals(RefreshAction.FULL_REBUILD, MeshBufferState.decideRefreshAction(mesh, gpu));
    }
}
