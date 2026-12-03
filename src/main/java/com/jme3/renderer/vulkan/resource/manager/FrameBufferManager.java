package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkFrameBufferGpu;
import com.jme3.texture.FrameBuffer;

/**
 * 帧缓冲管理器接口。
 * 负责 jME3 FrameBuffer 对应 Vulkan 帧缓冲资源的创建、缓存与销毁。
 */
public interface FrameBufferManager {

    VkFrameBufferGpu getOrCreate(FrameBuffer fb);

    void deleteFrameBuffer(FrameBuffer fb);

    void destroyAll();
}
