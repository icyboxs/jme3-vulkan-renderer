package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.texture.Image;
import com.jme3.texture.Texture;

/**
 * 纹理资源管理器接口。
 * 负责 jME3 Texture → Vulkan 纹理（VkImage + ImageView）的缓存与生命周期管理。
 */
public interface TextureManager {

    void setWhiteTex(com.jme3.renderer.vulkan.resource.VkTexture whiteTex);

    com.jme3.renderer.vulkan.resource.VkTexture getOrCreate(Texture tex);

    /**
     * 局部更新纹理矩形（jME {@code Renderer.modifyTexture}）。
     *
     * @return false 表示不支持局部更新，调用方应回退整图替换
     */
    boolean modifyTexture(Texture tex, Image pixels, int x, int y);

    void destroyCachedTextures();

    void invalidate(Texture tex);

    void invalidateByImage(Image image);
}
