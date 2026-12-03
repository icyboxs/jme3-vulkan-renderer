package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.texture.Texture;

/**
 * 材质描述符集管理器接口。
 * 负责材质级别描述符集的分配与缓存，不负责描述符内容的写入。
 */
public interface MaterialManager {

    long getOrCreateMaterialSet(int frameIndex,
                                Texture jmeTex0,
                                Texture jmeLight,
                                VkTexture vkTex0,
                                VkTexture vkLight,
                                long setLayout);

    long getMaterialPoolGrowCount();

    int cacheSize();

    void destroy();
}
