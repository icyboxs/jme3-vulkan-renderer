package com.jme3.renderer.vulkan.render;

import com.jme3.renderer.vulkan.VkCommandRecorder;
import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * 帧驱动：acquire → 录制 → submit → present。
 *
 * <p>同步模型（与 Khronos 的 swapchain semaphore 指南一致）：</p>
 * <ul>
 *   <li><b>acquire 使用 fence</b>（每帧一个），在主机侧等待图像可用后直接提交，
 *       不再使用 acquire 信号量——这避免了“同帧信号量重复 signal”导致的校验错误；</li>
 *   <li><b>present 的等待信号量按 swapchain image 分配</b>，因为只有图像被重新 acquire
 *       时才能保证上一次 present 已经消费掉该信号量；</li>
 *   <li>每帧仍有一个 {@code inFlightFence} + {@code imagesInFlight} 保证 GPU 侧的工作完成。</li>
 * </ul>
 */
public final class VulkanFrameDriver {

    private static final Logger LOGGER = Logger.getLogger(VulkanFrameDriver.class.getName());

    public enum FrameResult {
        OK,
        NEEDS_SWAPCHAIN_RECREATE
    }

    public static final int MAX_FRAMES_IN_FLIGHT = 2;

    private final VkContext vk;

    /** 每帧一个 acquire fence（主机等待图像可用）。 */
    private long[] acquireFence;
    /** 每个 swapchain image 一个 present 等待信号量。 */
    private long[] renderFinishedSem;
    /** 每帧一个提交完成 fence。 */
    private long[] inFlightFence;
    /** 每个 swapchain image 最近一次使用它的帧 fence。 */
    private long[] imagesInFlight;

    private int frameIndex = 0;
    private boolean initialized = false;
    private int lastImageIndex = 0;

    public int getLastImageIndex() {
        return lastImageIndex;
    }

    public VulkanFrameDriver(VkContext vk) {
        this.vk = vk;
    }

    public void init() {
        if (initialized) {
            return;
        }

        acquireFence = new long[MAX_FRAMES_IN_FLIGHT];
        inFlightFence = new long[MAX_FRAMES_IN_FLIGHT];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo fenceCI = VkFenceCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_FENCE_CREATE_SIGNALED_BIT);
            VkFenceCreateInfo acquireFenceCI = VkFenceCreateInfo.calloc(stack).sType$Default();

            LongBuffer p = stack.mallocLong(1);
            for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
                vkCreateFence(vk.device(), acquireFenceCI, null, p);
                acquireFence[i] = p.get(0);

                vkCreateFence(vk.device(), fenceCI, null, p);
                inFlightFence[i] = p.get(0);
            }
        }
        initialized = true;
    }

    public FrameResult renderOneFrame(VulkanCommands commands, VkCommandRecorder recorder, VulkanFrameInfo frameInfo) {
        if (!initialized) {
            init();
        }

        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [FrameDriver] === BEGIN renderOneFrame | CPU FrameSlot: " + frameIndex + " ===");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            long tStart = System.nanoTime();
            long currentFence = inFlightFence[frameIndex];

            _check(vkWaitForFences(vk.device(), currentFence, true, Long.MAX_VALUE), "Wait Frame Fence");
            long tAfterWait = System.nanoTime();

            // 该 slot 上一帧的 GPU 工作已完成，可以安全读取它的时间戳
            frameInfo.runtime.collectGpuTimestamps(frameIndex);

            frameInfo.runtime.setCurrentFrameSlot(frameIndex);
            frameInfo.runtime.onFrameSlotBegin(frameIndex);

            ensureSwapchainResources(frameInfo.swapchain.getImageCount());

            IntBuffer pImageIndex = stack.mallocInt(1);
            int acquire = vkAcquireNextImageKHR(
                    vk.device(),
                    frameInfo.swapchain.getSwapchain(),
                    Long.MAX_VALUE,
                    VK_NULL_HANDLE,
                    acquireFence[frameIndex],
                    pImageIndex
            );

            if (acquire == VK_ERROR_OUT_OF_DATE_KHR) {
                return FrameResult.NEEDS_SWAPCHAIN_RECREATE;
            }
            if (acquire != VK_SUCCESS && acquire != VK_SUBOPTIMAL_KHR) {
                throw new RuntimeException("Acquire failed: " + acquire);
            }

            // 主机会等到图像真正可用；之后的提交无需再等待 acquire 信号量。
            _check(vkWaitForFences(vk.device(), acquireFence[frameIndex], true, Long.MAX_VALUE), "Wait Acquire Fence");
            _check(vkResetFences(vk.device(), acquireFence[frameIndex]), "Reset Acquire Fence");

            int imageIndex = pImageIndex.get(0);
            this.lastImageIndex = imageIndex;

            if (imagesInFlight[imageIndex] != VK_NULL_HANDLE) {
                _check(vkWaitForFences(vk.device(), imagesInFlight[imageIndex], true, Long.MAX_VALUE),
                        "Wait Image Fence");
            }
            imagesInFlight[imageIndex] = currentFence;
            long tAfterAcquire = System.nanoTime();

            _check(vkResetFences(vk.device(), currentFence), "Reset Fence");

            if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
                LOGGER.info("[VulkanDebug] [FrameDriver] Recording Commands for FrameSlot: " + frameIndex);
            }
            VkCommandBuffer cmd = commands.beginRecording(imageIndex);
            recorder.recordFrame(cmd, imageIndex, frameIndex, frameInfo);
            commands.endRecording(imageIndex);
            long tAfterRecord = System.nanoTime();

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType$Default()
                    .waitSemaphoreCount(0)
                    .pCommandBuffers(stack.pointers(cmd))
                    .pSignalSemaphores(stack.longs(renderFinishedSem[imageIndex]));

            _check(vkQueueSubmit(vk.queue(), submitInfo, currentFence), "Queue Submit");
            long tAfterSubmit = System.nanoTime();
            // 时间戳查询已随该 slot 的命令缓冲入队；下一次读取前会等待同一个 fence。
            frameInfo.runtime.markGpuTimestampsSubmitted(frameIndex);

            VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                    .sType$Default()
                    .pWaitSemaphores(stack.longs(renderFinishedSem[imageIndex]))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(frameInfo.swapchain.getSwapchain()))
                    .pImageIndices(stack.ints(imageIndex));

            int present = vkQueuePresentKHR(vk.queue(), presentInfo);
            long tAfterPresent = System.nanoTime();

            com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats frameStats =
                    frameInfo.runtime.getStats();
            if (frameStats != null) {
                frameStats.swapchainImageCount = frameInfo.swapchain.getImageCount();
                frameStats.onFrameStages(
                        tAfterWait - tStart,
                        tAfterAcquire - tAfterWait,
                        tAfterRecord - tAfterAcquire,
                        tAfterSubmit - tAfterRecord,
                        tAfterPresent - tAfterSubmit,
                        tAfterPresent - tStart);
            }

            frameIndex = (frameIndex + 1) % MAX_FRAMES_IN_FLIGHT;

            if (present == VK_ERROR_OUT_OF_DATE_KHR || present == VK_SUBOPTIMAL_KHR || acquire == VK_SUBOPTIMAL_KHR) {
                return FrameResult.NEEDS_SWAPCHAIN_RECREATE;
            }
            if (present != VK_SUCCESS) {
                throw new RuntimeException("Present failed: " + present);
            }

            return FrameResult.OK;
        }
    }

    public void destroy() {
        if (!initialized) {
            return;
        }
        vkDeviceWaitIdle(vk.device());
        for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
            vkDestroyFence(vk.device(), acquireFence[i], null);
            vkDestroyFence(vk.device(), inFlightFence[i], null);
        }
        destroySwapchainResources();
        initialized = false;
    }

    /**
     * 确保 per-swapchain-image 的 present 信号量与 fence 数组与当前 imageCount 匹配。
     * swapchain 重建（imageCount 改变）时会重建这些资源。
     */
    private void ensureSwapchainResources(int imageCount) {
        if (imagesInFlight != null && imagesInFlight.length == imageCount
                && renderFinishedSem != null && renderFinishedSem.length == imageCount) {
            return;
        }

        destroySwapchainResources();

        imagesInFlight = new long[imageCount];
        renderFinishedSem = new long[imageCount];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo semCI = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
            LongBuffer p = stack.mallocLong(1);
            for (int i = 0; i < imageCount; i++) {
                imagesInFlight[i] = VK_NULL_HANDLE;
                vkCreateSemaphore(vk.device(), semCI, null, p);
                renderFinishedSem[i] = p.get(0);
            }
        }
    }

    private void destroySwapchainResources() {
        if (renderFinishedSem != null) {
            for (long sem : renderFinishedSem) {
                if (sem != 0L) {
                    vkDestroySemaphore(vk.device(), sem, null);
                }
            }
            renderFinishedSem = null;
        }
        imagesInFlight = null;
    }

    private static void _check(int err, String msg) {
        if (err != VK_SUCCESS) {
            if (LOGGER.isLoggable(Level.SEVERE)) {
                LOGGER.severe("[VulkanDebug] [CRITICAL] " + msg + " failed with Vulkan Code: " + err);
            }
            throw new RuntimeException(msg + " failed: " + err);
        }
    }
}
