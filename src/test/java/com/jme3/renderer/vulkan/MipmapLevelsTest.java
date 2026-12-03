package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.texture.Image;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CPU-only 回归测试：mip 层数推导与可生成性判断（阶段 2 / GPU mipmap 生成）。
 */
class MipmapLevelsTest {

    @Test
    void fullChainCoversPowersOfTwo() {
        assertEquals(1, VkFormats.fullMipLevels(1, 1, 1));
        assertEquals(2, VkFormats.fullMipLevels(2, 2, 1));
        assertEquals(9, VkFormats.fullMipLevels(256, 256, 1));
        assertEquals(11, VkFormats.fullMipLevels(1024, 512, 1));
        assertEquals(11, VkFormats.fullMipLevels(1024, 512, 1024));
    }

    @Test
    void fullChainHandlesNonPowerOfTwo() {
        assertEquals(9, VkFormats.fullMipLevels(300, 300, 1));
        assertEquals(8, VkFormats.fullMipLevels(200, 120, 1));
    }

    @Test
    void compressedFormatsCannotGenerateMips() {
        assertFalse(VkFormats.canGenerateMipmaps(
                VkFormats.color(Image.Format.DXT1, false)));
        assertFalse(VkFormats.canGenerateMipmaps(
                VkFormats.color(Image.Format.DXT5, true)));
        assertFalse(VkFormats.canGenerateMipmaps(
                VkFormats.color(Image.Format.ETC2, false)));
    }

    @Test
    void commonColorFormatsCanGenerateMips() {
        assertTrue(VkFormats.canGenerateMipmaps(VkFormats.color(Image.Format.RGBA8, false)));
        assertTrue(VkFormats.canGenerateMipmaps(VkFormats.color(Image.Format.RGBA8, true)));
        assertTrue(VkFormats.canGenerateMipmaps(VkFormats.color(Image.Format.RGBA16F, false)));
        assertTrue(VkFormats.canGenerateMipmaps(VkFormats.color(Image.Format.Luminance8, false)));
    }

    @Test
    void blitFilterIsLinearOnlyForEightBitFormats() {
        assertEquals(org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR,
                VkFormats.mipmapBlitFilter(VkFormats.color(Image.Format.RGBA8, false)));
        assertEquals(org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST,
                VkFormats.mipmapBlitFilter(VkFormats.color(Image.Format.RGBA16F, false)));
    }
}
