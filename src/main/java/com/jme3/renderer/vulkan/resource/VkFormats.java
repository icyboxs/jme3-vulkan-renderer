package com.jme3.renderer.vulkan.resource;

import com.jme3.texture.Image;

import static org.lwjgl.vulkan.VK10.*;

/**
 * jME3 {@link Image.Format} ↔ Vulkan {@code VkFormat} 的集中映射。
 *
 * <p>纹理上传、FrameBuffer 附件和 RenderTarget 格式查询共用这一份映射，
 * 避免各处不一致（尤其是 sRGB 与深度格式）。</p>
 */
public final class VkFormats {

    private VkFormats() {
    }

    /**
     * 颜色/数据格式映射。
     *
     * @param srgb 是否使用 sRGB 变体（仅对 8 位颜色格式生效）
     */
    public static int color(Image.Format format, boolean srgb) {
        switch (format) {
            case RGBA8:
                return srgb ? VK_FORMAT_R8G8B8A8_SRGB : VK_FORMAT_R8G8B8A8_UNORM;
            case RGB8:
            case BGR8:
            case ABGR8:
            case ARGB8:
                // 统一转换为 RGBA8 上传
                return srgb ? VK_FORMAT_R8G8B8A8_SRGB : VK_FORMAT_R8G8B8A8_UNORM;
            case BGRA8:
                return srgb ? VK_FORMAT_B8G8R8A8_SRGB : VK_FORMAT_B8G8R8A8_UNORM;
            case Luminance8:
                return srgb ? VK_FORMAT_R8_SRGB : VK_FORMAT_R8_UNORM;
            case Luminance8Alpha8:
                return srgb ? VK_FORMAT_R8G8_SRGB : VK_FORMAT_R8G8_UNORM;
            case Alpha8:
                return VK_FORMAT_R8_UNORM;
            case Luminance16F:
                return VK_FORMAT_R16_SFLOAT;
            case Luminance32F:
                return VK_FORMAT_R32_SFLOAT;
            case R16F:
                return VK_FORMAT_R16_SFLOAT;
            case R32F:
                return VK_FORMAT_R32_SFLOAT;
            case RG16F:
                return VK_FORMAT_R16G16_SFLOAT;
            case RG32F:
                return VK_FORMAT_R32G32_SFLOAT;
            case RGBA16F:
                return VK_FORMAT_R16G16B16A16_SFLOAT;
            case RGBA32F:
                return VK_FORMAT_R32G32B32A32_SFLOAT;
            case RGB10A2:
                // GL 的 RGB10_A2：A 在最高 2 位
                return VK_FORMAT_A2B10G10R10_UNORM_PACK32;
            case DXT1:
            case DXT1A:
                return srgb ? VK_FORMAT_BC1_RGBA_SRGB_BLOCK : VK_FORMAT_BC1_RGBA_UNORM_BLOCK;
            case DXT3:
                return srgb ? VK_FORMAT_BC2_SRGB_BLOCK : VK_FORMAT_BC2_UNORM_BLOCK;
            case DXT5:
                return srgb ? VK_FORMAT_BC3_SRGB_BLOCK : VK_FORMAT_BC3_UNORM_BLOCK;
            case ETC1:
            case ETC2:
                return srgb ? VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK : VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK;
            case ETC2_ALPHA1:
                return srgb ? VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK : VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK;
            case RGB565:
                return VK_FORMAT_R5G6B5_UNORM_PACK16;
            case RGB5A1:
                return VK_FORMAT_A1R5G5B5_UNORM_PACK16;
            case RGTC1:
                return VK_FORMAT_BC4_UNORM_BLOCK;
            case SIGNED_RGTC1:
                return VK_FORMAT_BC4_SNORM_BLOCK;
            case RGTC2:
                return VK_FORMAT_BC5_UNORM_BLOCK;
            case SIGNED_RGTC2:
                return VK_FORMAT_BC5_SNORM_BLOCK;
            case BC6H_SF16:
                return VK_FORMAT_BC6H_SFLOAT_BLOCK;
            case BC6H_UF16:
                return VK_FORMAT_BC6H_UFLOAT_BLOCK;
            case BC7_UNORM:
                return VK_FORMAT_BC7_UNORM_BLOCK;
            case BC7_UNORM_SRGB:
                return VK_FORMAT_BC7_SRGB_BLOCK;
            case RGB16F:
                return VK_FORMAT_R16G16B16_SFLOAT;
            case RGB32F:
                return VK_FORMAT_R32G32B32_SFLOAT;
            case Luminance16FAlpha16F:
                return VK_FORMAT_R16G16_SFLOAT;
            case RGB111110F:
                return VK_FORMAT_B10G11R11_UFLOAT_PACK32;
            case RGB9E5:
                return VK_FORMAT_E5B9G9R9_UFLOAT_PACK32;
            case R8I:
                return VK_FORMAT_R8_SINT;
            case R8UI:
                return VK_FORMAT_R8_UINT;
            case R16I:
                return VK_FORMAT_R16_SINT;
            case R16UI:
                return VK_FORMAT_R16_UINT;
            case R32I:
                return VK_FORMAT_R32_SINT;
            case R32UI:
                return VK_FORMAT_R32_UINT;
            case RG8I:
                return VK_FORMAT_R8G8_SINT;
            case RG8UI:
                return VK_FORMAT_R8G8_UINT;
            case RG16I:
                return VK_FORMAT_R16G16_SINT;
            case RG16UI:
                return VK_FORMAT_R16G16_UINT;
            case RG32I:
                return VK_FORMAT_R32G32_SINT;
            case RG32UI:
                return VK_FORMAT_R32G32_UINT;
            case RGBA8I:
                return VK_FORMAT_R8G8B8A8_SINT;
            case RGBA8UI:
                return VK_FORMAT_R8G8B8A8_UINT;
            case RGBA16I:
                return VK_FORMAT_R16G16B16A16_SINT;
            case RGBA16UI:
                return VK_FORMAT_R16G16B16A16_UINT;
            case RGBA32I:
                return VK_FORMAT_R32G32B32A32_SINT;
            case RGBA32UI:
                return VK_FORMAT_R32G32B32A32_UINT;
            default:
                throw new UnsupportedOperationException(
                        "Vulkan backend does not support format: " + format);
        }
    }

    /**
     * 深度/深度模板格式映射。
     */
    public static int depth(Image.Format format) {
        if (format == null) {
            return VK_FORMAT_D32_SFLOAT;
        }
        switch (format) {
            case Depth:
            case Depth16:
                return VK_FORMAT_D16_UNORM;
            case Depth24:
                return VK_FORMAT_D24_UNORM_S8_UINT;
            case Depth32:
            case Depth32F:
                return VK_FORMAT_D32_SFLOAT;
            case Depth24Stencil8:
                return VK_FORMAT_D24_UNORM_S8_UINT;
            default:
                return VK_FORMAT_D32_SFLOAT;
        }
    }

    /**
     * 完整 mip 链的层数（1 = 只有第 0 级）。
     */
    public static int fullMipLevels(int width, int height, int depth) {
        int maxDim = Math.max(1, Math.max(width, Math.max(height, depth)));
        return 32 - Integer.numberOfLeadingZeros(maxDim);
    }

    /**
     * 该 Vulkan 格式是否可以用 {@code vkCmdBlitImage} 生成 mip。
     *
     * <p>压缩格式（BC/ETC）与打包格式不支持线性 blit，只能使用已上传的 mip 链。</p>
     */
    public static boolean canGenerateMipmaps(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_R8_UNORM:
            case VK_FORMAT_R8_SRGB:
            case VK_FORMAT_R8G8_UNORM:
            case VK_FORMAT_R8G8_SRGB:
            case VK_FORMAT_R8G8B8A8_UNORM:
            case VK_FORMAT_R8G8B8A8_SRGB:
            case VK_FORMAT_B8G8R8A8_UNORM:
            case VK_FORMAT_B8G8R8A8_SRGB:
            case VK_FORMAT_R16_SFLOAT:
            case VK_FORMAT_R16G16_SFLOAT:
            case VK_FORMAT_R16G16B16A16_SFLOAT:
            case VK_FORMAT_R32_SFLOAT:
            case VK_FORMAT_R32G32_SFLOAT:
            case VK_FORMAT_R32G32B32A32_SFLOAT:
                return true;
            default:
                return false;
        }
    }

    /**
     * mip 生成使用的 blit 过滤：8 位格式用线性，其余用最近邻（避免格式不支持线性过滤）。
     */
    public static int mipmapBlitFilter(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_R8G8B8A8_UNORM:
            case VK_FORMAT_R8G8B8A8_SRGB:
            case VK_FORMAT_B8G8R8A8_UNORM:
            case VK_FORMAT_B8G8R8A8_SRGB:
                return VK_FILTER_LINEAR;
            default:
                return VK_FILTER_NEAREST;
        }
    }

    public static boolean isDepthFormat(int vkFormat) {
        return vkFormat == VK_FORMAT_D16_UNORM
                || vkFormat == VK_FORMAT_X8_D24_UNORM_PACK32
                || vkFormat == VK_FORMAT_D32_SFLOAT
                || vkFormat == VK_FORMAT_D24_UNORM_S8_UINT
                || vkFormat == VK_FORMAT_D32_SFLOAT_S8_UINT;
    }

    /**
     * jME3 {@link Image.Format} 是否为深度格式。
     */
    public static boolean isDepthFormat(Image.Format format) {
        return format == Image.Format.Depth
                || format == Image.Format.Depth16
                || format == Image.Format.Depth24
                || format == Image.Format.Depth32
                || format == Image.Format.Depth32F
                || format == Image.Format.Depth24Stencil8;
    }

    public static boolean hasStencil(int vkFormat) {
        return vkFormat == VK_FORMAT_D24_UNORM_S8_UINT
                || vkFormat == VK_FORMAT_D32_SFLOAT_S8_UINT;
    }

    /**
     * 该 Vulkan 格式是否是块压缩格式（BC1-3 / BC4-5 / BC6H / BC7 / ETC2）。
     *
     * <p>Vulkan 核心规范里块压缩格式都没有 {@code COLOR_ATTACHMENT} 能力，只能作为
     * 采样/传输源；Metal 更严格，{@code MTLPixelFormatBC3_RGBA_sRGB} 作为
     * render target 会直接触发 {@code Render Pipeline Descriptor Validation} 断言。</p>
     */
    public static boolean isBlockCompressed(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
            case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
            case VK_FORMAT_BC2_UNORM_BLOCK:
            case VK_FORMAT_BC2_SRGB_BLOCK:
            case VK_FORMAT_BC3_UNORM_BLOCK:
            case VK_FORMAT_BC3_SRGB_BLOCK:
            case VK_FORMAT_BC4_UNORM_BLOCK:
            case VK_FORMAT_BC4_SNORM_BLOCK:
            case VK_FORMAT_BC5_UNORM_BLOCK:
            case VK_FORMAT_BC5_SNORM_BLOCK:
            case VK_FORMAT_BC6H_UFLOAT_BLOCK:
            case VK_FORMAT_BC6H_SFLOAT_BLOCK:
            case VK_FORMAT_BC7_UNORM_BLOCK:
            case VK_FORMAT_BC7_SRGB_BLOCK:
            case VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK:
            case VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK:
            case VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK:
            case VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK:
                return true;
            default:
                return false;
        }
    }

    /**
     * 仅按格式名做的快速预判：明显不能作为颜色附件的格式（块压缩、深度）返回
     * {@code false}。最终是否可渲染仍以
     * {@code VkContext.supportsColorAttachment(long)} 的设备能力查询为准。
     */
    public static boolean isColorAttachmentCandidate(int vkFormat) {
        return !isBlockCompressed(vkFormat) && !isDepthFormat(vkFormat);
    }

    /**
     * 日志用的可读格式名（未知格式回退 {@code vkFormat(0x...)}）。
     */
    public static String vkFormatName(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_UNDEFINED: return "VK_FORMAT_UNDEFINED";
            case VK_FORMAT_R8G8B8A8_UNORM: return "VK_FORMAT_R8G8B8A8_UNORM";
            case VK_FORMAT_R8G8B8A8_SRGB: return "VK_FORMAT_R8G8B8A8_SRGB";
            case VK_FORMAT_B8G8R8A8_UNORM: return "VK_FORMAT_B8G8R8A8_UNORM";
            case VK_FORMAT_B8G8R8A8_SRGB: return "VK_FORMAT_B8G8R8A8_SRGB";
            case VK_FORMAT_R8_UNORM: return "VK_FORMAT_R8_UNORM";
            case VK_FORMAT_R8_SRGB: return "VK_FORMAT_R8_SRGB";
            case VK_FORMAT_R8G8_UNORM: return "VK_FORMAT_R8G8_UNORM";
            case VK_FORMAT_R8G8_SRGB: return "VK_FORMAT_R8G8_SRGB";
            case VK_FORMAT_R16_SFLOAT: return "VK_FORMAT_R16_SFLOAT";
            case VK_FORMAT_R32_SFLOAT: return "VK_FORMAT_R32_SFLOAT";
            case VK_FORMAT_R16G16_SFLOAT: return "VK_FORMAT_R16G16_SFLOAT";
            case VK_FORMAT_R32G32_SFLOAT: return "VK_FORMAT_R32G32_SFLOAT";
            case VK_FORMAT_R16G16B16_SFLOAT: return "VK_FORMAT_R16G16B16_SFLOAT";
            case VK_FORMAT_R32G32B32_SFLOAT: return "VK_FORMAT_R32G32B32_SFLOAT";
            case VK_FORMAT_R16G16B16A16_SFLOAT: return "VK_FORMAT_R16G16B16A16_SFLOAT";
            case VK_FORMAT_R32G32B32A32_SFLOAT: return "VK_FORMAT_R32G32B32A32_SFLOAT";
            case VK_FORMAT_A2B10G10R10_UNORM_PACK32: return "VK_FORMAT_A2B10G10R10_UNORM_PACK32";
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32: return "VK_FORMAT_B10G11R11_UFLOAT_PACK32";
            case VK_FORMAT_E5B9G9R9_UFLOAT_PACK32: return "VK_FORMAT_E5B9G9R9_UFLOAT_PACK32";
            case VK_FORMAT_R5G6B5_UNORM_PACK16: return "VK_FORMAT_R5G6B5_UNORM_PACK16";
            case VK_FORMAT_A1R5G5B5_UNORM_PACK16: return "VK_FORMAT_A1R5G5B5_UNORM_PACK16";
            case VK_FORMAT_BC1_RGBA_UNORM_BLOCK: return "VK_FORMAT_BC1_RGBA_UNORM_BLOCK";
            case VK_FORMAT_BC1_RGBA_SRGB_BLOCK: return "VK_FORMAT_BC1_RGBA_SRGB_BLOCK";
            case VK_FORMAT_BC2_UNORM_BLOCK: return "VK_FORMAT_BC2_UNORM_BLOCK";
            case VK_FORMAT_BC2_SRGB_BLOCK: return "VK_FORMAT_BC2_SRGB_BLOCK";
            case VK_FORMAT_BC3_UNORM_BLOCK: return "VK_FORMAT_BC3_UNORM_BLOCK";
            case VK_FORMAT_BC3_SRGB_BLOCK: return "VK_FORMAT_BC3_SRGB_BLOCK";
            case VK_FORMAT_BC4_UNORM_BLOCK: return "VK_FORMAT_BC4_UNORM_BLOCK";
            case VK_FORMAT_BC4_SNORM_BLOCK: return "VK_FORMAT_BC4_SNORM_BLOCK";
            case VK_FORMAT_BC5_UNORM_BLOCK: return "VK_FORMAT_BC5_UNORM_BLOCK";
            case VK_FORMAT_BC5_SNORM_BLOCK: return "VK_FORMAT_BC5_SNORM_BLOCK";
            case VK_FORMAT_BC6H_UFLOAT_BLOCK: return "VK_FORMAT_BC6H_UFLOAT_BLOCK";
            case VK_FORMAT_BC6H_SFLOAT_BLOCK: return "VK_FORMAT_BC6H_SFLOAT_BLOCK";
            case VK_FORMAT_BC7_UNORM_BLOCK: return "VK_FORMAT_BC7_UNORM_BLOCK";
            case VK_FORMAT_BC7_SRGB_BLOCK: return "VK_FORMAT_BC7_SRGB_BLOCK";
            case VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK: return "VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK";
            case VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK: return "VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK";
            case VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK: return "VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK";
            case VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK: return "VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK";
            case VK_FORMAT_R8_SINT: return "VK_FORMAT_R8_SINT";
            case VK_FORMAT_R8_UINT: return "VK_FORMAT_R8_UINT";
            case VK_FORMAT_R16_SINT: return "VK_FORMAT_R16_SINT";
            case VK_FORMAT_R16_UINT: return "VK_FORMAT_R16_UINT";
            case VK_FORMAT_R32_SINT: return "VK_FORMAT_R32_SINT";
            case VK_FORMAT_R32_UINT: return "VK_FORMAT_R32_UINT";
            case VK_FORMAT_R8G8_SINT: return "VK_FORMAT_R8G8_SINT";
            case VK_FORMAT_R8G8_UINT: return "VK_FORMAT_R8G8_UINT";
            case VK_FORMAT_R16G16_SINT: return "VK_FORMAT_R16G16_SINT";
            case VK_FORMAT_R16G16_UINT: return "VK_FORMAT_R16G16_UINT";
            case VK_FORMAT_R32G32_SINT: return "VK_FORMAT_R32G32_SINT";
            case VK_FORMAT_R32G32_UINT: return "VK_FORMAT_R32G32_UINT";
            case VK_FORMAT_R8G8B8A8_SINT: return "VK_FORMAT_R8G8B8A8_SINT";
            case VK_FORMAT_R8G8B8A8_UINT: return "VK_FORMAT_R8G8B8A8_UINT";
            case VK_FORMAT_R16G16B16A16_SINT: return "VK_FORMAT_R16G16B16A16_SINT";
            case VK_FORMAT_R16G16B16A16_UINT: return "VK_FORMAT_R16G16B16A16_UINT";
            case VK_FORMAT_R32G32B32A32_SINT: return "VK_FORMAT_R32G32B32A32_SINT";
            case VK_FORMAT_R32G32B32A32_UINT: return "VK_FORMAT_R32G32B32A32_UINT";
            case VK_FORMAT_D16_UNORM: return "VK_FORMAT_D16_UNORM";
            case VK_FORMAT_X8_D24_UNORM_PACK32: return "VK_FORMAT_X8_D24_UNORM_PACK32";
            case VK_FORMAT_D32_SFLOAT: return "VK_FORMAT_D32_SFLOAT";
            case VK_FORMAT_D24_UNORM_S8_UINT: return "VK_FORMAT_D24_UNORM_S8_UINT";
            case VK_FORMAT_D32_SFLOAT_S8_UINT: return "VK_FORMAT_D32_SFLOAT_S8_UINT";
            default:
                return "vkFormat(0x" + Integer.toHexString(vkFormat) + ")";
        }
    }

    /**
     * 反向映射：用于 {@code Renderer.getBestDepthTargetFormat()}。
     */
    public static Image.Format jmeDepthFormat(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_D16_UNORM:
                return Image.Format.Depth16;
            case VK_FORMAT_X8_D24_UNORM_PACK32:
            case VK_FORMAT_D24_UNORM_S8_UINT:
                return Image.Format.Depth24;
            default:
                return Image.Format.Depth32F;
        }
    }

    /**
     * 反向映射：用于 {@code Renderer.getBestColorTargetFormat()}。
     */
    public static Image.Format jmeColorFormat(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_R8G8B8A8_SRGB:
            case VK_FORMAT_R8G8B8A8_UNORM:
                return Image.Format.RGBA8;
            case VK_FORMAT_B8G8R8A8_SRGB:
            case VK_FORMAT_B8G8R8A8_UNORM:
                return Image.Format.BGRA8;
            case VK_FORMAT_R16G16B16A16_SFLOAT:
                return Image.Format.RGBA16F;
            case VK_FORMAT_R32G32B32A32_SFLOAT:
                return Image.Format.RGBA32F;
            default:
                return Image.Format.RGBA8;
        }
    }
}
