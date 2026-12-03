package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkBuffer;
import com.jme3.shader.bufferobject.BufferObject;

/**
 * SSBO/UBO 缓冲区对象管理器接口。
 * 负责 jME3 BufferObject 到 VMA 显存块的映射、更新与销毁。
 */
public interface BufferObjectManager {

    VkBuffer getOrCreate(BufferObject bo);

    void updateData(BufferObject bo);

    void destroy(BufferObject bo);

    void destroyAll();
}
