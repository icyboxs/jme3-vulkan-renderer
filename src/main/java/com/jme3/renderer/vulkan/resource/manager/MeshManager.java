package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.mesh.VkMeshGpu;
import com.jme3.renderer.vulkan.resource.VkBuffer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;

/**
 * Mesh 资源管理器接口。
 * 负责 Mesh 对应 GPU 显存（VBO/IBO）的创建、缓存、更新与销毁。
 */
public interface MeshManager {

    VkMeshGpu getOrCreate(Mesh mesh);

    /**
     * 每次绘制前同步 jME 侧的 Mesh 变更。
     *
     * <p>覆盖 {@code VertexBuffer.updateData(...)} 以及
     * {@code Mesh.clearBuffer(...)} + {@code Mesh.setBuffer(...)} 这种整体替换
     * （地形 LOD 重写索引即属于后者）。</p>
     *
     * @param mesh 即将绘制的 mesh
     * @return refresh 后缓存条目仍有效时返回该 {@link VkMeshGpu}，调用方可直接用于提交；
     *         无缓存条目（首次上传 / 刚被销毁）或发生了整网格重建时返回 null，
     *         调用方必须经 {@link #getOrCreate(Mesh)} 重新解析。
     */
    VkMeshGpu refresh(Mesh mesh);

    /**
     * 获取（或更新）实例化渲染用的 per-instance 顶点缓冲。
     *
     * @param vb {@code VertexBuffer.Type.InstanceData} 缓冲
     */
    VkBuffer getOrCreateInstanceBuffer(VertexBuffer vb);

    /**
     * 获取用于“未提供属性”的默认顶点缓冲（配合 stride = 0 绑定）。
     */
    VkBuffer getDefaultVertexBuffer();

    boolean updateBufferDataFast(Mesh mesh, VertexBuffer vb);

    void updateOrDestroyByVertexBuffer(VertexBuffer vb);

    void destroyByVertexBuffer(VertexBuffer vb);

    void destroy(Mesh mesh);

    void destroyAll();

    /** 当前缓存的 mesh 数量（诊断/测试用）。 */
    default int meshCacheSize() {
        return 0;
    }

    /**
     * GPU mesh 缓存代数：任何失效/销毁操作都会自增。
     * 上层可据此安全地缓存 {@link VkMeshGpu} 引用（代数变化时需要重新解析）。
     *
     * @return 当前代数
     */
    default long generation() {
        return 0L;
    }
}
