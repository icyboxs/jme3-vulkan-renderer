package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.texture.Texture;

/**
 * 采样器管理器接口。
 * 负责 Vulkan 采样器（VkSampler）的创建、缓存与销毁，
 * 将 jME3 纹理采样参数映射为 Vulkan 采样器对象。
 */
public interface SamplerManager {

    long getOrCreateSampler(Texture tex);

    void destroy();
}
