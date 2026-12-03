package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.texture.Image;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_A1R5G5B5_UNORM_PACK16;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC1_RGBA_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC1_RGBA_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC2_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC2_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC3_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC3_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC4_SNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC4_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC5_SNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC5_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC6H_SFLOAT_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC6H_UFLOAT_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC7_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_BC7_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;

/**
 * CPU-only 回归测试：{@link VkFormats} 的扩展格式映射（阶段 6）与附件格式判定。
 *
 * <p>设备能力查询（{@code VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT}）需要真实
 * Vulkan 设备，只能由 GPU demo / 应用侧验证；这里守住纯格式层面的规则，
 * 避免 DDS 纹理被当成渲染目标时再次走到 Metal 的
 * {@code MTLPixelFormatBC3_RGBA_sRGB is not color renderable} 断言。</p>
 */
class VkFormatsTest {

    private static final int[] BLOCK_COMPRESSED = {
        VK_FORMAT_BC1_RGBA_UNORM_BLOCK,
        VK_FORMAT_BC1_RGBA_SRGB_BLOCK,
        VK_FORMAT_BC2_UNORM_BLOCK,
        VK_FORMAT_BC2_SRGB_BLOCK,
        VK_FORMAT_BC3_UNORM_BLOCK,
        VK_FORMAT_BC3_SRGB_BLOCK,
        VK_FORMAT_BC4_UNORM_BLOCK,
        VK_FORMAT_BC4_SNORM_BLOCK,
        VK_FORMAT_BC5_UNORM_BLOCK,
        VK_FORMAT_BC5_SNORM_BLOCK,
        VK_FORMAT_BC6H_UFLOAT_BLOCK,
        VK_FORMAT_BC6H_SFLOAT_BLOCK,
        VK_FORMAT_BC7_UNORM_BLOCK,
        VK_FORMAT_BC7_SRGB_BLOCK,
        VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK,
        VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK,
        VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK,
        VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK
    };

    private static final int[] COLOR_TARGETS = {
        VK_FORMAT_R8G8B8A8_UNORM,
        VK_FORMAT_R8G8B8A8_SRGB,
        VK_FORMAT_B8G8R8A8_UNORM,
        VK_FORMAT_B8G8R8A8_SRGB,
        VK_FORMAT_R16G16B16A16_SFLOAT,
        VK_FORMAT_R32G32B32A32_SFLOAT,
        VK_FORMAT_R8_UNORM,
        VK_FORMAT_R8G8_UNORM
    };

    @Test
    void compressedFormatsAreMapped() {
        assertEquals(VK_FORMAT_BC4_UNORM_BLOCK, VkFormats.color(Image.Format.RGTC1, false));
        assertEquals(VK_FORMAT_BC4_SNORM_BLOCK, VkFormats.color(Image.Format.SIGNED_RGTC1, false));
        assertEquals(VK_FORMAT_BC5_UNORM_BLOCK, VkFormats.color(Image.Format.RGTC2, false));
        assertEquals(VK_FORMAT_BC5_SNORM_BLOCK, VkFormats.color(Image.Format.SIGNED_RGTC2, false));
        assertEquals(VK_FORMAT_BC6H_SFLOAT_BLOCK, VkFormats.color(Image.Format.BC6H_SF16, false));
        assertEquals(VK_FORMAT_BC6H_UFLOAT_BLOCK, VkFormats.color(Image.Format.BC6H_UF16, false));
        assertEquals(VK_FORMAT_BC7_UNORM_BLOCK, VkFormats.color(Image.Format.BC7_UNORM, false));
        assertEquals(VK_FORMAT_BC7_SRGB_BLOCK, VkFormats.color(Image.Format.BC7_UNORM_SRGB, false));
    }

    @Test
    void wideFloatAndPackedFormatsAreMapped() {
        assertEquals(VK_FORMAT_R16G16B16_SFLOAT, VkFormats.color(Image.Format.RGB16F, false));
        assertEquals(VK_FORMAT_R32G32B32_SFLOAT, VkFormats.color(Image.Format.RGB32F, false));
        assertEquals(VK_FORMAT_A1R5G5B5_UNORM_PACK16, VkFormats.color(Image.Format.RGB5A1, false));
    }

    @Test
    void integerFormatsAreMapped() {
        assertEquals(VK_FORMAT_R8G8B8A8_SINT, VkFormats.color(Image.Format.RGBA8I, false));
        assertEquals(VK_FORMAT_R8G8B8A8_UINT, VkFormats.color(Image.Format.RGBA8UI, false));
        assertEquals(VK_FORMAT_R16G16_SINT, VkFormats.color(Image.Format.RG16I, false));
        assertEquals(VK_FORMAT_R16G16_UINT, VkFormats.color(Image.Format.RG16UI, false));
    }

    @Test
    void unsupportedFormatsStillThrow() {
        assertThrows(UnsupportedOperationException.class,
                () -> VkFormats.color(Image.Format.RGB16F_to_RGB9E5, false));
    }

    @Test
    void blockCompressedFormatsAreSampledOnly() {
        for (int vkFormat : BLOCK_COMPRESSED) {
            assertTrue(VkFormats.isBlockCompressed(vkFormat), VkFormats.vkFormatName(vkFormat));
            assertFalse(VkFormats.isColorAttachmentCandidate(vkFormat),
                    VkFormats.vkFormatName(vkFormat));
        }
    }

    @Test
    void uncompressedColorFormatsAreAttachmentCandidates() {
        for (int vkFormat : COLOR_TARGETS) {
            assertFalse(VkFormats.isBlockCompressed(vkFormat), VkFormats.vkFormatName(vkFormat));
            assertTrue(VkFormats.isColorAttachmentCandidate(vkFormat),
                    VkFormats.vkFormatName(vkFormat));
        }
    }

    @Test
    void depthFormatsAreNotColorAttachmentCandidates() {
        int[] depths = {
            VK_FORMAT_D16_UNORM,
            VK_FORMAT_D24_UNORM_S8_UINT,
            VK_FORMAT_D32_SFLOAT,
            VK_FORMAT_D32_SFLOAT_S8_UINT
        };
        for (int vkFormat : depths) {
            assertFalse(VkFormats.isColorAttachmentCandidate(vkFormat),
                    VkFormats.vkFormatName(vkFormat));
        }
    }

    @Test
    void jmeCompressedFormatsMapToBlockCompressedVkFormats() {
        assertEquals(VK_FORMAT_BC3_SRGB_BLOCK, VkFormats.color(Image.Format.DXT5, true));
        assertEquals(VK_FORMAT_BC3_UNORM_BLOCK, VkFormats.color(Image.Format.DXT5, false));
        assertEquals(VK_FORMAT_BC1_RGBA_SRGB_BLOCK, VkFormats.color(Image.Format.DXT1, true));
        assertEquals(VK_FORMAT_BC1_RGBA_UNORM_BLOCK, VkFormats.color(Image.Format.DXT1, false));

        assertFalse(VkFormats.isColorAttachmentCandidate(VkFormats.color(Image.Format.DXT1, true)));
        assertFalse(VkFormats.isColorAttachmentCandidate(VkFormats.color(Image.Format.DXT3, true)));
        assertFalse(VkFormats.isColorAttachmentCandidate(VkFormats.color(Image.Format.DXT5, true)));
        assertFalse(VkFormats.isColorAttachmentCandidate(
                VkFormats.color(Image.Format.BC7_UNORM_SRGB, true)));
    }

    @Test
    void vkFormatNameIsReadable() {
        assertEquals("VK_FORMAT_BC3_SRGB_BLOCK", VkFormats.vkFormatName(VK_FORMAT_BC3_SRGB_BLOCK));
        assertEquals("VK_FORMAT_R8G8B8A8_SRGB", VkFormats.vkFormatName(VK_FORMAT_R8G8B8A8_SRGB));
        assertEquals("VK_FORMAT_UNDEFINED", VkFormats.vkFormatName(VK_FORMAT_UNDEFINED));
    }

    @Test
    void unknownFormatsFallBackToHex() {
        // 0x7FFF 不是任何已映射的格式
        assertTrue(VkFormats.vkFormatName(0x7FFF).startsWith("vkFormat(0x"));
    }
}
