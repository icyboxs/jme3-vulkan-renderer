package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkOffscreenTarget;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.swapchain.VulkanSwapchain;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/**
 * 渲染目标管理器接口。
 * 管理 Swapchain 与离屏渲染目标的创建、重建与销毁。
 */
public interface RenderTargetManager {

    void init(int width, int height, boolean srgb);

    void recreate(int width, int height, boolean srgb);

    void cleanup();

    VulkanSwapchain getSwapchain();

    VkOffscreenTarget getOffscreen();

    Texture2D getOffscreenJmeTex();

    boolean isOffscreenCarrier(Texture tex);

    VkTexture getOffscreenColorOrWhite(VkTexture whiteTex);
}
