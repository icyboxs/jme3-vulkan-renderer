package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;

import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Vulkan 缓冲区工厂
 *
 * <p>从 {@link VkResourceFactory} 中抽取，负责：
 * <ul>
 *   <li>通过 VMA 创建和销毁 VkBuffer（支持 host-visible 和 device-local 两种分配策略）</li>
 *   <li>向 VMA 分配的内存写入数据（支持 ByteBuffer/FloatBuffer/IntBuffer/ShortBuffer）</li>
 *   <li>缓冲区之间的 GPU 拷贝（通过 {@link VkTransferBatch}）</li>
 * </ul>
 */
final class VkBufferFactory {

    private static final java.util.logging.Logger LOGGER =
            java.util.logging.Logger.getLogger(VkBufferFactory.class.getName());

    private final VkContext vk;
    private final VkTransferBatch transferBatch;

    VkBufferFactory(VkContext vk, VkTransferBatch transferBatch) {
        this.vk = vk;
        this.transferBatch = transferBatch;
    }

    /**
     * 通过 VMA 创建 VkBuffer。
     * 根据 properties 中的 HOST_VISIBLE 标志选择 host 或 device 内存。
     *
     * @param size 缓冲区大小（字节）
     * @param usage VkBufferUsageFlag 位掩码
     * @param properties VkMemoryPropertyFlag 位掩码
     */
    VkBuffer createBuffer(long size, int usage, int properties) {
        // VkBufferCreateInfo.size 必须 > 0：空的 BitmapText 页、空 Mesh 会算出 0 字节，
        // vkCreateBuffer 会直接失败（VMA 返回 INITIALIZATION_FAILED）。这里兜底成 1 字节。
        if (size <= 0L) {
            if (LOGGER.isLoggable(java.util.logging.Level.FINE)) {
                LOGGER.fine("createBuffer called with size=" + size + "; clamping to 1 byte");
            }
            size = 1L;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo ci = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage);
            VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack);
            boolean isHostVisible = (properties & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0;

            if (isHostVisible) {
                allocInfo.usage(VMA_MEMORY_USAGE_AUTO_PREFER_HOST);
                allocInfo.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT
                        | VMA_ALLOCATION_CREATE_MAPPED_BIT);
            } else {
                allocInfo.usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            }

            allocInfo.requiredFlags(properties);
            LongBuffer pBuffer = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);

            org.lwjgl.util.vma.VmaAllocationInfo allocResult =
                    org.lwjgl.util.vma.VmaAllocationInfo.calloc(stack);

            int err = vmaCreateBuffer(vk.vmaAllocator(), ci, allocInfo, pBuffer, pAllocation, allocResult);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vmaCreateBuffer failed: " + err);
            }

            VkBuffer b = new VkBuffer();
            b.handle = pBuffer.get(0);
            b.memory = pAllocation.get(0);
            b.capacity = size;
            b.isHostVisible = isHostVisible;
            b.mappedPointer = allocResult.pMappedData();
            b.isHostCoherent = isHostVisible && isCoherentMemoryType(allocResult.memoryType());
            return b;
        }
    }

    void destroyBuffer(VkBuffer b) {
        if (b == null) {
            return;
        }
        if (b.handle != 0 && b.memory != 0) {
            vmaDestroyBuffer(vk.vmaAllocator(), b.handle, b.memory);
        }
        b.handle = 0;
        b.memory = 0;
    }

    /** 实际 memoryType 是否 HOST_COHERENT（决定写入后是否需要 flush）。 */
    private boolean isCoherentMemoryType(int memoryType) {
        if (memoryType < 0) {
            return false;
        }
        org.lwjgl.vulkan.VkMemoryType.Buffer types = vk.memProperties().memoryTypes();
        if (types == null || memoryType >= types.capacity()) {
            return false;
        }
        return (types.get(memoryType).propertyFlags()
                & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
    }

    private static long addressOf(Buffer src) {
        // LWJGL 的 memAddress(Buffer) 已经计入 position，不要再手动加一次
        return memAddress(src);
    }

    /**
     * 通过已持久映射的 {@link VkBuffer} 写入数据（推荐路径）。
     *
     * <p>不再逐次 {@code vmaMapMemory}/{@code vmaUnmapMemory}，也不分配临时
     * {@code PointerBuffer}；非 coherent 内存会在拷贝<b>之后</b>按区间 flush。</p>
     */
    void writeToMemory(VkBuffer buffer, Buffer src, int byteSize) {
        writeToMemory(buffer, src, byteSize, 0L);
    }

    /** 带偏移的持久映射写入（用于环形缓冲槽内的局部更新）。 */
    void writeToMemory(VkBuffer buffer, Buffer src, int byteSize, long offset) {
        VkResourceFactory.countUploadWrite();
        if (buffer == null || src == null || byteSize <= 0) {
            return;
        }
        if (buffer.mappedPointer != 0L) {
            memCopy(addressOf(src), buffer.mappedPointer + offset, byteSize);
            if (!buffer.isHostCoherent) {
                vmaFlushAllocation(vk.vmaAllocator(), buffer.memory, offset, byteSize);
            }
            return;
        }
        // 理论上不会走到：host-visible 分配都带 MAPPED_BIT。兜底仍然保证 flush 在拷贝之后。
        PointerBuffer p = memAllocPointer(1);
        vmaMapMemory(vk.vmaAllocator(), buffer.memory, p);
        try {
            memCopy(addressOf(src), p.get(0) + offset, byteSize);
            if (!buffer.isHostCoherent) {
                vmaFlushAllocation(vk.vmaAllocator(), buffer.memory, offset, byteSize);
            }
        } finally {
            vmaUnmapMemory(vk.vmaAllocator(), buffer.memory);
            memFree(p);
        }
    }

    /**
     * 将数据写入 VMA 分配的内存（ByteBuffer 版本，仅有 allocation 句柄时的兜底路径）。
     */
    void writeToMemory(long vmaAllocation, ByteBuffer src) {
        writeToMemory(vmaAllocation, (Buffer) src, src.remaining());
    }

    /**
     * 将数据写入 VMA 分配的内存（通用 Buffer 版本）。
     * 支持 ByteBuffer、FloatBuffer、IntBuffer、ShortBuffer。
     */
    void writeToMemory(long vmaAllocation, Buffer src, int byteSize) {
        VkResourceFactory.countUploadWrite();
        PointerBuffer p = memAllocPointer(1);
        vmaMapMemory(vk.vmaAllocator(), vmaAllocation, p);
        try {
            memCopy(addressOf(src), p.get(0), byteSize);
            // flush 必须在 CPU 写入之后，否则非 coherent 内存上数据可能不完整
            vmaFlushAllocation(vk.vmaAllocator(), vmaAllocation, 0, byteSize);
        } finally {
            vmaUnmapMemory(vk.vmaAllocator(), vmaAllocation);
            memFree(p);
        }
    }

    void flushAllocation(long vmaAllocation, long offset, long size) {
        vmaFlushAllocation(vk.vmaAllocator(), vmaAllocation, offset, size);
    }

    void copyBuffer(VkBuffer srcBuffer, VkBuffer dstBuffer, long size) {
        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer copyRegion = VkBufferCopy.calloc(1, stack);
            copyRegion.srcOffset(0);
            copyRegion.dstOffset(0);
            copyRegion.size(size);

            vkCmdCopyBuffer(cmd, srcBuffer.handle, dstBuffer.handle, copyRegion);
        }
        transferBatch.flushOrKeep(cmd);
    }
}
