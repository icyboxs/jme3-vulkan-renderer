package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.BufferUtils;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE;

/**
 * {@link VulkanTextureManager} 的动态纹理判定：换图必须重建，同图同尺寸必须原地重传。
 *
 * <p>纯 CPU 测试，不创建 Vulkan 资源。</p>
 */
class VulkanTextureManagerUpdateTest {

    private static Image rgba8(int width, int height) {
        ByteBuffer data = BufferUtils.createByteBuffer(width * height * 4);
        return new Image(Image.Format.RGBA8, width, height, data);
    }

    private static VkTexture cached(Image image, int viewType) {
        VkTexture cached = new VkTexture();
        cached.sourceImage = image;
        cached.width = image.getWidth();
        cached.height = image.getHeight();
        cached.vkFormat = VkFormats.color(Image.Format.RGBA8, false);
        cached.viewType = viewType;
        cached.mipLevels = 1;
        cached.image = 1L;
        return cached;
    }

    @Test
    void sameImageCanBeReUploaded() {
        Image image = rgba8(8, 8);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_2D);

        assertTrue(VulkanTextureManager.canUploadInPlace(cached, tex, image, false));
    }

    @Test
    void replacedImageMustRecreate() {
        Image oldImage = rgba8(8, 8);
        Texture2D tex = new Texture2D(oldImage);
        VkTexture cached = cached(oldImage, VK_IMAGE_VIEW_TYPE_2D);

        Image newImage = rgba8(8, 8);
        tex.setImage(newImage);

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, newImage, false),
                "Texture.setImage(...) 换了 Image 实例，必须重建 VkTexture");
    }

    @Test
    void sizeChangeMustRecreate() {
        Image image = rgba8(8, 8);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_2D);
        cached.width = 4;

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, image, false));
    }

    @Test
    void formatChangeMustRecreate() {
        Image image = rgba8(8, 8);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_2D);
        cached.vkFormat = VkFormats.color(Image.Format.RGBA8, true);

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, image, false),
                "sRGB 开关变化会改变 VkFormat");
    }

    @Test
    void viewTypeChangeMustRecreate() {
        Image image = rgba8(8, 8);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_CUBE);

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, image, false));
    }

    @Test
    void renderTargetWithoutCpuPixelsIsSkipped() {
        Image image = new Image(Image.Format.RGBA8, 8, 8, 1, new ArrayList<ByteBuffer>(),
                com.jme3.texture.image.ColorSpace.Linear);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_2D);

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, image, false),
                "RTT 图像没有 CPU 像素，重传会把渲染结果覆盖成空");
    }

    @Test
    void destroyedTextureMustRecreate() {
        Image image = rgba8(8, 8);
        Texture2D tex = new Texture2D(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_2D);
        cached.destroyed = true;

        assertFalse(VulkanTextureManager.canUploadInPlace(cached, tex, image, false));
    }

    @Test
    void cubeTextureKeepsItsViewType() {
        Image image = rgba8(8, 8);
        TextureCubeMap tex = new TextureCubeMap(image);
        VkTexture cached = cached(image, VK_IMAGE_VIEW_TYPE_CUBE);

        assertTrue(VulkanTextureManager.canUploadInPlace(cached, tex, image, false));
    }
}
