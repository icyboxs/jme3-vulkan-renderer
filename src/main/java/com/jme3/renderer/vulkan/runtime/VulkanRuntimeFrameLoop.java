package com.jme3.renderer.vulkan.runtime;

import com.jme3.math.ColorRGBA;
import com.jme3.renderer.vulkan.VKRenderer;
import com.jme3.renderer.vulkan.VkCommandRecorder;
import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.render.VulkanFrameDriver;
import com.jme3.renderer.vulkan.render.VulkanFrameInfo;
import com.jme3.renderer.vulkan.swapchain.VulkanSwapchain;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class VulkanRuntimeFrameLoop {

    private final VulkanRuntime owner;
    private final VulkanRuntimeState s;
    private final VulkanRuntimeLifecycle lifecycle;
    private final AtomicBoolean cleaningUp;
    private final Logger log;

    public VulkanRuntimeFrameLoop(VulkanRuntime owner,
            VulkanRuntimeState s,
            VulkanRuntimeLifecycle lifecycle,
            AtomicBoolean cleaningUp,
            Logger log) {
        this.owner = owner;
        this.s = s;
        this.lifecycle = lifecycle;
        this.cleaningUp = cleaningUp;
        this.log = log;
    }

    public void renderFrame(float tpf, VkCommandRecorder recorder, ColorRGBA clearColor) {
        if (s.vk == null) {
            return;
        }

        if (cleaningUp.get()) {
            log.fine("[VulkanRuntime] renderFrame skipped: cleaning up");
            return;
        }

        if (recorder == null) {
            throw new IllegalArgumentException("recorder must not be null");
        }
        if (s.getPipelineManager() == null || s.getRenderTargetManager() == null || s.frameDriver == null || s.commands == null || s.descriptors == null) {
            throw new IllegalStateException("Subsystems not initialized");
        }

        if (s.reshapeRequested.getAndSet(false)) {
            lifecycle.recreateSwapchain();
        }

        long now = System.nanoTime();
        if (s.lastTimeNs != 0L) {
            s.angle += (now - s.lastTimeNs) / 1E9f;
        }
        s.lastTimeNs = now;

        // 以真实窗口帧缓冲为准：交换链 resize 由窗口尺寸驱动，settings 可能滞后一帧。
        // 若这里用 settings，会出现 renderArea 大于 swapchain image 的非法渲染
        // （VUID-VkRenderingInfo-pNext-06079/06080），并可能触发驱动重置。
        int[] framebuffer = framebufferSize();
        int fbW = framebuffer[0];
        int fbH = framebuffer[1];

        if (fbW <= 0 || fbH <= 0) {
            if (recorder instanceof com.jme3.renderer.vulkan.VKRenderer) {
                ((VKRenderer) recorder).discardPendingDraws();
            }
            return;
        }

        VulkanSwapchain swapchain = s.getRenderTargetManager().getSwapchain();
        if (swapchain == null) {
            throw new IllegalStateException("swapchain not initialized");
        }

        VulkanFrameInfo frameInfo = new VulkanFrameInfo(
                s.vk,
                owner,
                swapchain,
                s.getPipelineManager().getBasePipeline(),
                s.descriptors,
                fbW,
                fbH,
                clearColor
        );

        VulkanFrameDriver.FrameResult r = s.frameDriver.renderOneFrame(s.commands, recorder, frameInfo);

        if (r == VulkanFrameDriver.FrameResult.NEEDS_SWAPCHAIN_RECREATE) {
            if (log.isLoggable(Level.FINE)) {
                log.fine("[VulkanRuntime] frame result: NEEDS_SWAPCHAIN_RECREATE");
            }
            s.reshapeRequested.set(true);
        }
    }

    /**
     * 强制录制并提交“只有离屏目标”的待处理绘制。
     *
     * <p>jME 的 {@code Renderer.readFrameBuffer()} 是同步语义，但本后端把绘制推迟到
     * 每一次 swapchain 帧末。AppState 里的离屏渲染（例如 {@code EnvironmentCamera}）
     * 会在同一次 update 内先渲染 6 个 viewport、随后立刻回读，此时命令还没提交。
     * 这里用一个独立的提交把离屏 pass 先执行完，再让上层回读。</p>
     *
     * @param recorder 前端录制器（提供离屏 pass 录制与队列清理）
     * @return true 表示确实提交了离屏工作
     */
    public boolean flushOffscreenDraws(VkCommandRecorder recorder) {
        if (s.vk == null || s.commands == null || s.frameDriver == null
                || s.descriptors == null || s.getRenderTargetManager() == null
                || s.getPipelineManager() == null || recorder == null) {
            return false;
        }
        if (!recorder.hasOffscreenOnlyWork()) {
            return false;
        }
        VulkanSwapchain swapchain = s.getRenderTargetManager().getSwapchain();
        if (swapchain == null || swapchain.getImageCount() <= 0) {
            return false;
        }
        int commandBufferCount = s.commands.commandBufferCount();
        if (commandBufferCount <= 0) {
            return false;
        }

        // 使用 swapchain 命令缓冲前必须保证所有在飞帧已经结束；这里是一次读回，
        // 阻塞等待是可接受的（与 readFrameBuffer 的 vkDeviceWaitIdle 同量级）。
        org.lwjgl.vulkan.VK10.vkDeviceWaitIdle(s.vk.device());

        int imageIndex = Math.min(Math.max(0, s.frameDriver.getLastImageIndex()),
                Math.min(swapchain.getImageCount(), commandBufferCount) - 1);
        int frameIndex = Math.max(0, s.currentFrameSlot);

        int[] framebuffer = framebufferSize();
        VulkanFrameInfo frameInfo = new VulkanFrameInfo(
                s.vk,
                owner,
                swapchain,
                s.getPipelineManager().getBasePipeline(),
                s.descriptors,
                framebuffer[0],
                framebuffer[1],
                null
        );

        org.lwjgl.vulkan.VkCommandBuffer cmd = s.commands.beginRecording(imageIndex);
        int work;
        try {
            work = recorder.recordOffscreenPasses(cmd, frameIndex, frameInfo);
        } finally {
            s.commands.endRecording(imageIndex);
        }
        if (work <= 0) {
            return false;
        }

        submitAndWait(cmd);
        recorder.onOffscreenWorkFlushed();
        if (log.isLoggable(Level.FINE)) {
            log.fine("[VulkanRuntime] flushed " + work + " offscreen pass(es) before readFrameBuffer");
        }
        return true;
    }

    /** 提交单个命令缓冲并等待执行完成（读回前的同步点）。 */
    private void submitAndWait(org.lwjgl.vulkan.VkCommandBuffer cmd) {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkFenceCreateInfo fenceCI = org.lwjgl.vulkan.VkFenceCreateInfo.calloc(stack)
                    .sType$Default();
            java.nio.LongBuffer pFence = stack.mallocLong(1);
            int err = org.lwjgl.vulkan.VK10.vkCreateFence(s.vk.device(), fenceCI, null, pFence);
            if (err != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                throw new IllegalStateException("vkCreateFence (offscreen flush) failed: " + err);
            }
            long fence = pFence.get(0);
            try {
                org.lwjgl.PointerBuffer pCmd = stack.mallocPointer(1);
                pCmd.put(0, cmd);
                org.lwjgl.vulkan.VkSubmitInfo submit = org.lwjgl.vulkan.VkSubmitInfo.calloc(stack)
                        .sType$Default()
                        .pCommandBuffers(pCmd);
                err = org.lwjgl.vulkan.VK10.vkQueueSubmit(s.vk.queue(), submit, fence);
                if (err != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                    throw new IllegalStateException("vkQueueSubmit (offscreen flush) failed: " + err);
                }
                err = org.lwjgl.vulkan.VK10.vkWaitForFences(s.vk.device(), fence, true, Long.MAX_VALUE);
                if (err != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                    throw new IllegalStateException("vkWaitForFences (offscreen flush) failed: " + err);
                }
            } finally {
                org.lwjgl.vulkan.VK10.vkDestroyFence(s.vk.device(), fence, null);
            }
        }
    }

    /**
     * 当前帧应使用的帧缓冲尺寸。
     *
     * <p>交换链重建（{@link VulkanRuntimeLifecycle#recreateSwapchain()}）用的是 SDL
     * 窗口的真实像素尺寸，而 {@code AppSettings} 只在 resize 事件处理后才更新，
     * 两者在同一帧内可能不一致。渲染区域必须以真实窗口为准，否则会录出超出
     * attachment 尺寸的 renderArea（VUID-VkRenderingInfo-pNext-06079/06080），
     * 在部分驱动上会直接触发设备重置。</p>
     */
    private int[] framebufferSize() {
        if (s.window != null) {
            int w = s.window.fbWidth();
            int h = s.window.fbHeight();
            if (w > 0 && h > 0) {
                return new int[] { w, h };
            }
        }
        return new int[] { s.settings.getWidth(), s.settings.getHeight() };
    }
}
