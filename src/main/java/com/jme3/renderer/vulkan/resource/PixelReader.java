package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.texture.Image;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * 像素回读工具类。
 * 从 Vulkan 图像（VkImage）中回读像素数据到 CPU 缓冲区，支持格式转换与垂直翻转。
 */
final class PixelReader {

    private final VkContext vk;
    private final VkBufferFactory bufferFactory;
    private final VkTransferBatch transferBatch;

    PixelReader(VkContext vk, VkTransferBatch transferBatch, VkBufferFactory bufferFactory) {
        this.vk = vk;
        this.transferBatch = transferBatch;
        this.bufferFactory = bufferFactory;
    }

    void downloadImagePixels(long srcImage, int srcLayout, int width, int height,
            ByteBuffer destBuf, Image.Format destFormat, boolean isVulkanBGRA) {
        downloadImagePixels(srcImage, srcLayout, width, height, destBuf, destFormat,
                isVulkanBGRA, 0, 0);
    }

    /**
     * @param baseArrayLayer 读取的数组层（cube face 也用它；0 表示第 0 层）
     * @param mipLevel       读取的 mip 级别
     */
    void downloadImagePixels(long srcImage, int srcLayout, int width, int height,
            ByteBuffer destBuf, Image.Format destFormat, boolean isVulkanBGRA,
            int baseArrayLayer, int mipLevel) {
        long size = (long) width * height * 4L;

        VkBuffer staging = bufferFactory.createBuffer(
                size,
                VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );

        VkCommandBuffer cmd = transferBatch.beginSingleTimeCommands();
        transitionImageLayoutForRead(cmd, srcImage, srcLayout,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, baseArrayLayer, mipLevel);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(Math.max(0, mipLevel))
                    .baseArrayLayer(Math.max(0, baseArrayLayer))
                    .layerCount(1);
            region.imageOffset().set(0, 0, 0);
            region.imageExtent().set(width, height, 1);

            vkCmdCopyImageToBuffer(cmd, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    staging.handle, region);
        }

        transitionImageLayoutForRead(cmd, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                srcLayout, baseArrayLayer, mipLevel);
        transferBatch.endSingleTimeCommands(cmd);

        PointerBuffer p = memAllocPointer(1);
        vmaMapMemory(vk.vmaAllocator(), staging.memory, p);
        ByteBuffer mapped = memByteBuffer(p.get(0), (int) size);

        int bytesPerPixel = 4;
        int rowBytesVulkan = width * bytesPerPixel;
        int destBytesPerPixel;

        switch (destFormat) {
            case RGB8: destBytesPerPixel = 3; break;
            case RGBA8: destBytesPerPixel = 4; break;
            case BGR8: destBytesPerPixel = 3; break;
            case ABGR8: destBytesPerPixel = 4; break;
            case Luminance8: destBytesPerPixel = 1; break;
            case Luminance8Alpha8: destBytesPerPixel = 2; break;
            default: destBytesPerPixel = 4; break;
        }

        int rowBytesJme = width * destBytesPerPixel;
        int startPos = destBuf.position();

        for (int y = 0; y < height; y++) {
            int srcY = height - 1 - y;
            int srcOffset = srcY * rowBytesVulkan;
            int dstOffset = startPos + y * rowBytesJme;

            for (int x = 0; x < width; x++) {
                int srcPx = srcOffset + x * bytesPerPixel;
                int dstPx = dstOffset + x * destBytesPerPixel;

                if (dstPx + destBytesPerPixel > destBuf.capacity()) {
                    continue;
                }

                byte v0 = mapped.get(srcPx + 0);
                byte v1 = mapped.get(srcPx + 1);
                byte v2 = mapped.get(srcPx + 2);
                byte v3 = mapped.get(srcPx + 3);

                byte r = isVulkanBGRA ? v2 : v0;
                byte g = v1;
                byte b = isVulkanBGRA ? v0 : v2;
                byte a = v3;

                switch (destFormat) {
                    case RGB8:
                        destBuf.put(dstPx + 0, r);
                        destBuf.put(dstPx + 1, g);
                        destBuf.put(dstPx + 2, b);
                        break;
                    case RGBA8:
                        destBuf.put(dstPx + 0, r);
                        destBuf.put(dstPx + 1, g);
                        destBuf.put(dstPx + 2, b);
                        destBuf.put(dstPx + 3, a);
                        break;
                    case BGR8:
                        destBuf.put(dstPx + 0, b);
                        destBuf.put(dstPx + 1, g);
                        destBuf.put(dstPx + 2, r);
                        break;
                    case ABGR8:
                        destBuf.put(dstPx + 0, a);
                        destBuf.put(dstPx + 1, b);
                        destBuf.put(dstPx + 2, g);
                        destBuf.put(dstPx + 3, r);
                        break;
                    case Luminance8:
                        byte lum1 = (byte) (((r & 0xFF) + (g & 0xFF) + (b & 0xFF)) / 3);
                        destBuf.put(dstPx + 0, lum1);
                        break;
                    case Luminance8Alpha8:
                        byte lum2 = (byte) (((r & 0xFF) + (g & 0xFF) + (b & 0xFF)) / 3);
                        destBuf.put(dstPx + 0, lum2);
                        destBuf.put(dstPx + 1, a);
                        break;
                    default:
                        destBuf.put(dstPx + 0, r);
                        destBuf.put(dstPx + 1, g);
                        destBuf.put(dstPx + 2, b);
                        destBuf.put(dstPx + 3, a);
                        break;
                }
            }
        }

        vmaUnmapMemory(vk.vmaAllocator(), staging.memory);
        memFree(p);
        bufferFactory.destroyBuffer(staging);
    }

    private void transitionImageLayoutForRead(VkCommandBuffer cmd, long image,
            int oldLayout, int newLayout, int baseArrayLayer, int mipLevel) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType$Default().oldLayout(oldLayout).newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);

            barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(Math.max(0, mipLevel)).levelCount(1)
                    .baseArrayLayer(Math.max(0, baseArrayLayer)).layerCount(1);

            barrier.srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT);
            barrier.dstAccessMask(VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT);

            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
        }
    }
}
