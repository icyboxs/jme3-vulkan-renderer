package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.mesh.MeshBufferState;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.util.BufferUtils;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MeshBufferState} 的 CPU 回归测试。
 *
 * <p>重点覆盖 jME 的两种“数据变了”路径：</p>
 * <ul>
 *   <li>同一 {@link VertexBuffer} 上 {@code updateData(...)} → 只标记
 *       {@code isUpdateNeeded()}，对象身份不变；</li>
 *   <li>{@code clearBuffer(type)} + {@code setBuffer(type, ...)} → 换了一个新的
 *       {@link VertexBuffer} 对象。地形 LOD（{@code UpdatedTerrainPatch.updateAll()}）
 *       用的是后一种，后端必须按身份比较才能发现。</li>
 * </ul>
 */
class MeshBufferStateTest {

    private static Mesh newMesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f});
        mesh.setBuffer(VertexBuffer.Type.TexCoord, 2,
                new float[]{0f, 0f, 1f, 0f, 0f, 1f});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2});
        return mesh;
    }

    private static Map<VertexBuffer.Type, VertexBuffer> captureSources(Mesh mesh) {
        Map<VertexBuffer.Type, VertexBuffer> sources =
                new EnumMap<>(VertexBuffer.Type.class);
        for (VertexBuffer vb : mesh.getBufferList()) {
            VertexBuffer.Type type = vb.getBufferType();
            if (type != VertexBuffer.Type.Index
                    && type != VertexBuffer.Type.InterleavedData) {
                sources.put(type, vb);
            }
        }
        return sources;
    }

    private static int indexLimit(Mesh mesh) {
        return mesh.getBuffer(VertexBuffer.Type.Index).getData().limit();
    }

    @Test
    void unchangedMeshMatchesItsSnapshot() {
        Mesh mesh = newMesh();
        Map<VertexBuffer.Type, VertexBuffer> sources = captureSources(mesh);

        assertTrue(MeshBufferState.vertexSourcesMatch(mesh, sources,
                mesh.getBuffer(VertexBuffer.Type.InterleavedData)));
        assertFalse(MeshBufferState.indexChanged(mesh,
                mesh.getBuffer(VertexBuffer.Type.Index), indexLimit(mesh)));
    }

    @Test
    void replacingTheIndexBufferIsDetected() {
        Mesh mesh = newMesh();
        VertexBuffer oldIndex = mesh.getBuffer(VertexBuffer.Type.Index);
        int oldLimit = indexLimit(mesh);

        // 地形的 LOD 更新方式：先删掉，再塞一个新的 VertexBuffer
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{2, 1, 0, 0, 1, 2});

        VertexBuffer newIndex = mesh.getBuffer(VertexBuffer.Type.Index);
        assertFalse(newIndex == oldIndex, "jME must create a new VertexBuffer");
        assertTrue(newIndex.isUpdateNeeded(),
                "setupData() already flags the new buffer, but the reverse index does not know it");
        assertTrue(MeshBufferState.indexChanged(mesh, oldIndex, oldLimit));
    }

    @Test
    void inPlaceIndexDataUpdateKeepsTheSameSource() {
        Mesh mesh = newMesh();
        VertexBuffer index = mesh.getBuffer(VertexBuffer.Type.Index);
        int limit = indexLimit(mesh);

        // 同样长度、同一对象，只是内容变了：由 isUpdateNeeded() 路径处理
        index.updateData(BufferUtils.createIntBuffer(2, 1, 0));

        assertTrue(index.isUpdateNeeded());
        assertFalse(MeshBufferState.indexChanged(mesh, index, limit));
    }

    @Test
    void indexLengthChangeIsDetectedEvenForTheSameObject() {
        Mesh mesh = newMesh();
        VertexBuffer index = mesh.getBuffer(VertexBuffer.Type.Index);
        int limit = indexLimit(mesh);

        index.updateData(BufferUtils.createIntBuffer(0, 1, 2, 2, 3, 0));

        assertTrue(MeshBufferState.indexChanged(mesh, index, limit),
                "indexCount must follow the new limit (LOD strips change length)");
    }

    @Test
    void removingTheIndexBufferIsDetected() {
        Mesh mesh = newMesh();
        VertexBuffer index = mesh.getBuffer(VertexBuffer.Type.Index);
        int limit = indexLimit(mesh);

        mesh.clearBuffer(VertexBuffer.Type.Index);

        assertTrue(MeshBufferState.indexChanged(mesh, index, limit));
    }

    @Test
    void replacingAVertexAttributeIsDetected() {
        Mesh mesh = newMesh();
        Map<VertexBuffer.Type, VertexBuffer> sources = captureSources(mesh);
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);

        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f});

        assertFalse(MeshBufferState.vertexSourcesMatch(mesh, sources, interleaved));
    }

    @Test
    void removingAVertexAttributeIsDetected() {
        Mesh mesh = newMesh();
        Map<VertexBuffer.Type, VertexBuffer> sources = captureSources(mesh);
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);

        mesh.clearBuffer(VertexBuffer.Type.TexCoord);

        assertFalse(MeshBufferState.vertexSourcesMatch(mesh, sources, interleaved));
    }

    @Test
    void inPlaceAttributeUpdateIsNotAReplacement() {
        Mesh mesh = newMesh();
        Map<VertexBuffer.Type, VertexBuffer> sources = captureSources(mesh);
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);

        mesh.getBuffer(VertexBuffer.Type.Position)
                .updateData(BufferUtils.createFloatBuffer(0f, 0f, 0f, 3f, 0f, 0f, 0f, 3f, 0f));

        assertTrue(MeshBufferState.vertexSourcesMatch(mesh, sources, interleaved),
                "same VertexBuffer object -> the isUpdateNeeded() fast path handles it");
    }
}
