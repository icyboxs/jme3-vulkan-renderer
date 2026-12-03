package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * 传输命令批处理器
 *
 * <p>从 {@link VkResourceFactory} 中抽取，管理 Vulkan 传输命令的批处理：
 * <ul>
 *   <li>支持显式批处理模式（beginBatch/endBatch），将多个传输操作合并到一次 GPU 提交</li>
 *   <li>支持单次传输模式（getOrCreateCmd/flushOrKeep），每次传输独立提交</li>
 *   <li>管理 staging buffer 的延迟销毁（在批处理结束时统一释放）</li>
 *   <li>使用 Fence 进行 GPU 同步，确保传输完成后才释放资源</li>
 * </ul>
 */
final class VkTransferBatch {

    private final VkContext vk;
    private long transferCommandPool;
    private VkCommandBuffer activeBatchCmd;
    private final List<VkBuffer> pendingStagingBuffers = new ArrayList<>();

    /**
     * 已提交但不等待完成的传输（fence + 命令缓冲 + 待销毁 staging）。
     *
     * <p>动态纹理（字体图集、动画贴图）上传不能阻塞主线程等 fence，否则每次
     * 上传都会吃掉一帧。提交后把资源挂在这里，后续提交或销毁时用
     * {@code vkGetFenceStatus} 回收。</p>
     */
    private final List<PendingTransfer> pendingTransfers = new ArrayList<>();

    private static final class PendingTransfer {
        long fence;
        VkCommandBuffer cmd;
        VkBufferConsumer destroyer;
        final List<VkBuffer> stagingBuffers = new ArrayList<>();

        PendingTransfer(long fence, VkCommandBuffer cmd, VkBufferConsumer destroyer) {
            this.fence = fence;
            this.cmd = cmd;
            this.destroyer = destroyer;
        }
    }

    VkTransferBatch(VkContext vk) {
        this.vk = vk;
    }

    /**
     * 开始显式批处理模式。
     * 后续的传输操作将被记录到同一个命令缓冲区，直到调用 endBatch。
     */
    void beginBatch() {
        if (activeBatchCmd != null) {
            throw new IllegalStateException("A transfer batch is already in progress.");
        }
        activeBatchCmd = beginSingleTimeCommands();
    }

    /**
     * 结束显式批处理模式。
     *
     * <p>提交后不等待 GPU：staging buffer 与命令缓冲会在 fence 信号后由
     * {@link #reap(boolean)} 回收，主线程不再被一次队列排空阻塞。</p>
     */
    void endBatch(VkTransferBatch.VkBufferConsumer destroyer) {
        if (activeBatchCmd == null) {
            throw new IllegalStateException("No transfer batch in progress.");
        }
        submitNoWait(activeBatchCmd, pendingStagingBuffers, destroyer);
        pendingStagingBuffers.clear();
        activeBatchCmd = null;
    }

    /**
     * 获取当前批处理的命令缓冲区，若无活跃批处理则创建新的单次命令缓冲区。
     */
    VkCommandBuffer getOrCreateCmd() {
        return activeBatchCmd != null ? activeBatchCmd : beginSingleTimeCommands();
    }

    /**
     * 若无活跃批处理，则立即提交命令缓冲区；否则保持批处理状态。
     */
    void flushOrKeep(VkCommandBuffer cmd) {
        if (activeBatchCmd == null) {
            endSingleTimeCommands(cmd);
        }
    }

    /**
     * 非阻塞提交：无活跃批处理时立即提交（不等 fence），staging 由 fence 回收。
     *
     * @param cmd      待提交的一次性命令缓冲（批处理模式下必须是批量命令缓冲）
     * @param staging  本次传输使用的 staging buffer（批处理模式下加入待销毁列表）
     * @param destroyer staging buffer 的销毁回调
     */
    void flushOrKeepNoWait(VkCommandBuffer cmd, VkBuffer staging,
            VkTransferBatch.VkBufferConsumer destroyer) {
        if (activeBatchCmd != null) {
            if (staging != null) {
                pendingStagingBuffers.add(staging);
            }
            return;
        }
        List<VkBuffer> stagingList = staging != null
                ? java.util.Collections.singletonList(staging)
                : java.util.Collections.emptyList();
        submitNoWait(cmd, stagingList, destroyer);
    }

    /**
     * 延迟销毁 staging buffer（若有活跃批处理则加入待销毁列表，否则立即销毁）。
     */
    void deferOrDestroyStaging(VkBuffer stagingBuffer, VkTransferBatch.VkBufferConsumer destroyer) {
        if (activeBatchCmd != null) {
            pendingStagingBuffers.add(stagingBuffer);
        } else {
            destroyer.destroy(stagingBuffer);
        }
    }

    /**
     * 分配并开始一次性命令缓冲区（ONE_TIME_SUBMIT）。
     */
    VkCommandBuffer beginSingleTimeCommands() {
        ensureTransferCommandPool();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo ai = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default()
                    .commandPool(transferCommandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);

            org.lwjgl.PointerBuffer pCmd = stack.mallocPointer(1);
            int err = vkAllocateCommandBuffers(vk.device(), ai, pCmd);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkAllocateCommandBuffers(transfer) failed: " + err);
            }

            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), vk.device());

            VkCommandBufferBeginInfo bi = VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            err = vkBeginCommandBuffer(cmd, bi);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkBeginCommandBuffer(transfer) failed: " + err);
            }
            return cmd;
        }
    }

    /**
     * 非阻塞提交：`vkQueueSubmit` 带 fence 但**不等待**，资源由 {@link #reap(boolean)} 回收。
     */
    private void submitNoWait(VkCommandBuffer cmd, List<VkBuffer> staging,
            VkTransferBatch.VkBufferConsumer destroyer) {
        vkEndCommandBuffer(cmd);
        long fence;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(0);

            LongBuffer pFence = stack.mallocLong(1);
            int err = vkCreateFence(vk.device(), fenceInfo, null, pFence);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateFence failed: " + err);
            }
            fence = pFence.get(0);

            VkSubmitInfo si = VkSubmitInfo.calloc(stack)
                    .sType$Default()
                    .pCommandBuffers(stack.pointers(cmd));

            err = vkQueueSubmit(vk.queue(), si, fence);
            if (err != VK_SUCCESS) {
                vkDestroyFence(vk.device(), fence, null);
                throw new RuntimeException("vkQueueSubmit(transfer) failed: " + err);
            }
        }

        PendingTransfer pending = new PendingTransfer(fence, cmd, destroyer);
        if (staging != null && !staging.isEmpty()) {
            pending.stagingBuffers.addAll(staging);
        }
        pendingTransfers.add(pending);
        reap(false);
    }

    /**
     * 回收已经完成的非阻塞传输（staging buffer + 命令缓冲 + fence）。
     *
     * @param waitAll true 表示调用方已保证 GPU 空闲（销毁路径），全部回收
     */
    private void reap(boolean waitAll) {
        if (pendingTransfers.isEmpty()) {
            return;
        }
        java.util.Iterator<PendingTransfer> it = pendingTransfers.iterator();
        while (it.hasNext()) {
            PendingTransfer pending = it.next();
            if (!waitAll) {
                int status = vkGetFenceStatus(vk.device(), pending.fence);
                if (status != VK_SUCCESS) {
                    continue;
                }
            }
            if (pending.destroyer != null) {
                for (VkBuffer staging : pending.stagingBuffers) {
                    pending.destroyer.destroy(staging);
                }
            }
            pending.stagingBuffers.clear();
            vkDestroyFence(vk.device(), pending.fence, null);
            if (transferCommandPool != 0) {
                vkFreeCommandBuffers(vk.device(), transferCommandPool, pending.cmd);
            }
            it.remove();
        }
    }

    /**
     * 结束一次性命令缓冲区：提交到队列并等待 Fence 信号，然后释放命令缓冲区。
     *
     * <p>回读（{@code readFrameBuffer}）之类需要立即拿到结果的路径仍走这里。</p>
     */
    void endSingleTimeCommands(VkCommandBuffer cmd) {
        vkEndCommandBuffer(cmd);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(0);

            LongBuffer pFence = stack.mallocLong(1);
            int err = vkCreateFence(vk.device(), fenceInfo, null, pFence);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateFence failed: " + err);
            }
            long fence = pFence.get(0);

            VkSubmitInfo si = VkSubmitInfo.calloc(stack)
                    .sType$Default()
                    .pCommandBuffers(stack.pointers(cmd));

            err = vkQueueSubmit(vk.queue(), si, fence);
            if (err != VK_SUCCESS) {
                vkDestroyFence(vk.device(), fence, null);
                throw new RuntimeException("vkQueueSubmit(transfer) failed: " + err);
            }

            err = vkWaitForFences(vk.device(), fence, true, Long.MAX_VALUE);
            if (err != VK_SUCCESS) {
                vkDestroyFence(vk.device(), fence, null);
                throw new RuntimeException("vkWaitForFences failed: " + err);
            }

            vkDestroyFence(vk.device(), fence, null);
            vkFreeCommandBuffers(vk.device(), transferCommandPool, cmd);
        }
    }

    /**
     * 销毁传输命令池。
     */
    void destroy() {
        if (!pendingTransfers.isEmpty()) {
            // 非阻塞传输可能还在执行：先等设备空闲，再回收 staging/命令缓冲
            vkDeviceWaitIdle(vk.device());
            reap(true);
        }
        if (transferCommandPool != 0) {
            vkDestroyCommandPool(vk.device(), transferCommandPool, null);
            transferCommandPool = 0;
        }
    }

    /**
     * 确保传输命令池已创建（懒初始化）。
     */
    private void ensureTransferCommandPool() {
        if (transferCommandPool != 0) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo ci = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .queueFamilyIndex(vk.queueFamilyIndex())
                    .flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT);

            LongBuffer p = stack.mallocLong(1);
            int err = vkCreateCommandPool(vk.device(), ci, null, p);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateCommandPool(transfer) failed: " + err);
            }
            transferCommandPool = p.get(0);
        }
    }

    /**
     * 缓冲区销毁回调接口，用于延迟销毁 staging buffer。
     */
    interface VkBufferConsumer {
        void destroy(VkBuffer b);
    }
}
