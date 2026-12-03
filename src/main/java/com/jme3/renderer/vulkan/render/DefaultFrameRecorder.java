package com.jme3.renderer.vulkan.render;

import com.jme3.math.ColorRGBA;
import com.jme3.renderer.vulkan.VkCommandRecorder;
import com.jme3.renderer.vulkan.cmd.ComputeCmd;
import com.jme3.renderer.vulkan.cmd.CopyCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.renderer.vulkan.resource.VkFrameBufferGpu;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.runtime.GpuTaskProfiler;
import com.jme3.renderer.vulkan.state.FrontendStateTracker;
import com.jme3.renderer.vulkan.util.VkBarrierUtil;
import com.jme3.texture.FrameBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRDynamicRendering.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK10.*;

/**
 * 默认帧记录器：把 {@link DrawQueue} 中的绘制按<b>渲染目标</b>切分为多个 Pass 录制。
 *
 * <p>每个 Pass 用 {@code vkCmdBeginRenderingKHR} 绑定自己的颜色/深度附件；
 * Pass 结束后把离屏颜色/深度纹理转换回 {@code SHADER_READ_ONLY_OPTIMAL}，
 * 以便被后续 Pass 采样（RTT / 阴影贴图 / 后处理都依赖此行为）。</p>
 */
public final class DefaultFrameRecorder implements VkCommandRecorder {

    private final FrontendStateTracker stateTracker;
    private final DrawQueue drawQueue;
    private final DrawExecutor drawExecutor;

    /** 复用缓冲：每个 profiler task 在录制顺序中的最后一个 draw。 */
    private DrawCmd[] lastDrawOfTask;
    /** 复用缓冲：本帧该 task 是否已经出现过。 */
    private boolean[] taskSeen;

    public DefaultFrameRecorder(FrontendStateTracker stateTracker, DrawQueue drawQueue, DrawExecutor drawExecutor) {
        this.stateTracker = stateTracker;
        this.drawQueue = drawQueue;
        this.drawExecutor = drawExecutor;
    }

    @Override
    public void recordFrame(VkCommandBuffer cmd, int swapchainIndex, int frameIndex, VulkanFrameInfo frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            frame.runtime.getStats().beginFrame();
            frame.descriptors.beginFrame(frameIndex);
            drawExecutor.beginFrame(frameIndex);

            drawQueue.precomputeAndSort(frame);
            frame.runtime.beginGpuTimestamps(cmd, frameIndex);

            GpuTaskProfiler taskProfiler = frame.runtime.getTaskProfiler();
            if (taskProfiler != null) {
                taskProfiler.beginFrame(cmd, frameIndex);
                taskProfiler.declareTasks(frameIndex, drawQueue.getDeclaredProfileTasks());
                markProfileTasks(taskProfiler);
            }

            java.util.List<ComputeCmd> computes = drawQueue.getComputeCommands();
            if (computes != null && !computes.isEmpty()) {
                drawExecutor.executeComputeList(cmd, stack, frameIndex, frame, computes);
            }

            for (DrawQueue.RenderPass pass : drawQueue.getPasses()) {
                if (pass.isEmpty()) {
                    continue;
                }
                PassAttachments attachments = beginPass(cmd, stack, frame, swapchainIndex, frameIndex, pass);
                drawExecutor.executeList(cmd, stack, frameIndex, frame, pass.opaque, pass.width, pass.height);
                drawExecutor.executeList(cmd, stack, frameIndex, frame, pass.transparent, pass.width, pass.height);
                vkCmdEndRenderingKHR(cmd);
                endPass(cmd, stack, frame, swapchainIndex, pass, attachments);
            }

            executeCopies(cmd, stack, frame, swapchainIndex);

            int currentColorLayout = frame.swapchain.getImageLayout(swapchainIndex);
            VkBarrierUtil.transitionSwapchainImage(cmd, frame, swapchainIndex,
                    currentColorLayout, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
            frame.swapchain.setImageLayout(swapchainIndex, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);

            frame.runtime.endGpuTimestamps(cmd, frameIndex);

        } finally {
            drawQueue.clear();
        }
    }

    // ==================================================================
    // per-task GPU 计数标记
    // ==================================================================

    /**
     * 按<b>实际录制顺序</b>（pass → opaque → transparent）扫描待录制队列，
     * 给每个 profiler task 的第一个/最后一个 draw 打标记。
     *
     * <p>绘制虽然按渲染目标分组、按材质排序，但“某个 task 覆盖了哪些 draw”
     * 不受排序影响，所以时间戳能准确包住该 task 的 GPU 工作。</p>
     */
    private void markProfileTasks(GpuTaskProfiler profiler) {
        int cap = profiler.capacity();
        if (lastDrawOfTask == null || lastDrawOfTask.length < cap) {
            lastDrawOfTask = new DrawCmd[cap];
            taskSeen = new boolean[cap];
        }
        java.util.Arrays.fill(lastDrawOfTask, null);
        java.util.Arrays.fill(taskSeen, false);

        java.util.List<DrawQueue.RenderPass> passes = drawQueue.getPasses();
        if (Boolean.getBoolean("jme3.vulkan.debug.profiling")) {
            StringBuilder sb = new StringBuilder("[profiling] passes=").append(passes.size());
            for (int i = 0; i < passes.size(); i++) {
                DrawQueue.RenderPass p = passes.get(i);
                sb.append(" [").append(i)
                        .append(" target=").append(p.target == null ? "main" : "offscreen")
                        .append(" opaque=").append(p.opaque.size())
                        .append(" transparent=").append(p.transparent.size()).append(']');
            }
            // 诊断：按 mesh 实现类统计 draw 数，用于定位“draw 到底花在什么几何体上”。
            java.util.HashMap<String, Integer> meshClasses = new java.util.HashMap<>();
            for (int i = 0; i < passes.size(); i++) {
                countMeshClasses(passes.get(i).opaque, meshClasses);
                countMeshClasses(passes.get(i).transparent, meshClasses);
            }
            java.util.List<java.util.Map.Entry<String, Integer>> top =
                    new java.util.ArrayList<>(meshClasses.entrySet());
            top.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            sb.append(" meshes=[");
            for (int i = 0; i < top.size() && i < 6; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(top.get(i).getKey()).append('=').append(top.get(i).getValue());
            }
            sb.append(']');
            System.out.println(sb);
        }
        for (int i = 0; i < passes.size(); i++) {
            DrawQueue.RenderPass pass = passes.get(i);
            if (pass.isEmpty()) {
                continue;
            }
            scanProfileList(pass.opaque, cap);
            scanProfileList(pass.transparent, cap);
        }

        for (int taskId = 0; taskId < cap; taskId++) {
            DrawCmd last = lastDrawOfTask[taskId];
            if (last != null) {
                last.profileEnd = true;
            }
        }
    }

    private void scanProfileList(java.util.List<DrawCmd> list, int cap) {
        for (int i = 0; i < list.size(); i++) {
            DrawCmd dc = list.get(i);
            int taskId = dc.profileTaskId;
            if (taskId < 0 || taskId >= cap) {
                continue;
            }
            if (!taskSeen[taskId]) {
                taskSeen[taskId] = true;
                dc.profileBegin = true;
            }
            lastDrawOfTask[taskId] = dc;
        }
    }

    /** 诊断：按 mesh 实现类累加 draw 数（仅在 {@code jme3.vulkan.debug.profiling} 下调用）。 */
    private static void countMeshClasses(java.util.List<DrawCmd> list,
            java.util.HashMap<String, Integer> out) {
        for (int i = 0; i < list.size(); i++) {
            DrawCmd dc = list.get(i);
            String name = (dc.mesh == null) ? "null" : dc.mesh.getClass().getSimpleName();
            out.merge(name, 1, Integer::sum);
        }
    }

    // ==================================================================
    // 离屏同步提交（readFrameBuffer 前）
    // ==================================================================

    /**
     * 只录制离屏 pass 与离屏 copy，供 {@code Renderer.readFrameBuffer()} 在读取
     * 离屏纹理前强制提交（正常帧由 {@link #recordFrame} 在 swapchain 帧末录制）。
     *
     * <p>调用方必须先保证 {@link DrawQueue#isOffscreenOnly()} 为 true，并且
     * GPU 已空闲；本方法不处理主帧缓冲、swapchain 布局转换与 GPU 时间戳。</p>
     *
     * @return 录制的 pass/copy 数量；0 表示没有离屏工作
     */
    public int recordOffscreenPasses(VkCommandBuffer cmd, int frameIndex, VulkanFrameInfo frame) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            drawExecutor.beginFrame(frameIndex);

            drawQueue.precomputeAndSort(frame);

            int work = 0;
            for (DrawQueue.RenderPass pass : drawQueue.getPasses()) {
                if (pass.isEmpty() || pass.target == null) {
                    continue;
                }
                PassAttachments attachments = beginPass(cmd, stack, frame, -1, frameIndex, pass);
                drawExecutor.executeList(cmd, stack, frameIndex, frame, pass.opaque, pass.width, pass.height);
                drawExecutor.executeList(cmd, stack, frameIndex, frame, pass.transparent, pass.width, pass.height);
                vkCmdEndRenderingKHR(cmd);
                endPass(cmd, stack, frame, -1, pass, attachments);
                work++;
            }

            if (!drawQueue.getCopyCommands().isEmpty()) {
                // isOffscreenOnly() 保证所有 copy 的 src/dst 都不是主帧缓冲
                executeCopies(cmd, stack, frame, -1);
                work++;
            }
            return work;
        }
    }

    // ==================================================================
    // Pass 附件
    // ==================================================================

    private static final class PassAttachments {
        final VkTexture[] colors;
        VkTexture depth;
        /** MSAA 源附件（null 表示非 MSAA）。 */
        final VkTexture[] multisampleColors;
        VkTexture multisampleDepth;

        PassAttachments(int colorCount, boolean multisampled) {
            this.colors = new VkTexture[Math.max(0, colorCount)];
            this.multisampleColors = multisampled
                    ? new VkTexture[Math.max(0, colorCount)]
                    : null;
        }

        boolean isMultisampled() {
            return multisampleColors != null;
        }
    }

    private PassAttachments beginPass(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame,
            int swapchainIndex, int frameIndex, DrawQueue.RenderPass pass) {
        ColorRGBA background = pass.backgroundColor != null
                ? pass.backgroundColor
                : stateTracker.getBackground();

        int colorCount = (pass.target != null) ? Math.max(0, pass.target.getNumColorBuffers()) : 1;
        int samples = (pass.target != null)
                ? Math.max(1, pass.target.getSamples())
                : Math.max(1, frame.runtime.mainSampleCount());
        boolean multisampled = samples > 1 && colorCount > 0;
        PassAttachments attachments = new PassAttachments(colorCount, multisampled);

        VkClearValue.Buffer clearValues = VkClearValue.calloc(colorCount + 1, stack);
        for (int i = 0; i < colorCount; i++) {
            clearValues.get(i).color()
                    .float32(0, background.r)
                    .float32(1, background.g)
                    .float32(2, background.b)
                    .float32(3, background.a);
        }
        clearValues.get(colorCount).depthStencil().depth(1f).stencil(0);

        int loadColor = pass.clearColor ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD;
        // 深度/模板共用一个 loadOp：任一被请求清除就清空。
        int loadDepth = (pass.clearDepth || pass.clearStencil)
                ? VK_ATTACHMENT_LOAD_OP_CLEAR
                : VK_ATTACHMENT_LOAD_OP_LOAD;

        VkRenderingAttachmentInfoKHR.Buffer colorAttachments =
                (colorCount > 0) ? VkRenderingAttachmentInfoKHR.calloc(colorCount, stack) : null;
        VkRenderingAttachmentInfoKHR depthAttachment = null;

        if (pass.target == null) {
            int oldColor = frame.swapchain.getImageLayout(swapchainIndex);
            VkBarrierUtil.transitionSwapchainImage(cmd, frame, swapchainIndex,
                    oldColor, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            frame.swapchain.setImageLayout(swapchainIndex, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            int oldDepth = frame.swapchain.getDepthLayout();
            VkBarrierUtil.transitionDepthImage(cmd, frame, oldDepth,
                    VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            frame.swapchain.setDepthLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            if (multisampled) {
                // 主窗口 MSAA：渲染到多重采样附件，endPass 时 resolve 回交换链图像
                VkTexture msaaColor = frame.runtime.getOrCreateMainMsaaColor(
                        frameIndex, frame.width, frame.height, samples);
                attachments.multisampleColors[0] = msaaColor;
                if (msaaColor.imageLayout != VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
                    VkBarrierUtil.transitionColorImage(cmd, msaaColor.image,
                            msaaColor.imageLayout, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                    msaaColor.imageLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
                }
                colorAttachments.get(0)
                        .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                        .imageView(msaaColor.view)
                        .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                        .loadOp(loadColor)
                        .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .clearValue(clearValues.get(0));

                VkTexture msaaDepth = frame.runtime.getOrCreateMainMsaaDepth(
                        frameIndex, frame.width, frame.height, samples);
                if (msaaDepth != null) {
                    attachments.multisampleDepth = msaaDepth;
                    if (msaaDepth.imageLayout != VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
                        VkBarrierUtil.transitionDepthImageToAttachment(cmd, msaaDepth.image,
                                msaaDepth.imageLayout, VkBarrierUtil.depthAspect(msaaDepth.hasStencil));
                        msaaDepth.imageLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
                    }
                    depthAttachment = VkRenderingAttachmentInfoKHR.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                            .imageView(msaaDepth.view)
                            .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                            .loadOp(loadDepth)
                            .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                            .clearValue(clearValues.get(colorCount));
                }
            } else {
                colorAttachments.get(0)
                        .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                        .imageView(frame.swapchain.getImageView(swapchainIndex))
                        .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                        .loadOp(loadColor)
                        .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .clearValue(clearValues.get(0));

                depthAttachment = VkRenderingAttachmentInfoKHR.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                        .imageView(frame.swapchain.getDepthView())
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                        .loadOp(loadDepth)
                        .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .clearValue(clearValues.get(colorCount));
            }
        } else {
            VkFrameBufferGpu gpu = frame.runtime.getOrCreateFrameBufferGpu(pass.target);
            if (multisampled) {
                ensureMultisampleResources(frame, gpu, pass, samples, colorCount);
            }
            for (int i = 0; i < colorCount; i++) {
                FrameBuffer.RenderBuffer rb = pass.target.getColorBuffer(i);
                VkTexture resolveTarget = resolveColorAttachment(frame, gpu, i, rb);
                VkTexture renderTarget = resolveTarget;
                if (multisampled && i < gpu.multisampleColors.size()) {
                    renderTarget = gpu.multisampleColors.get(i);
                    attachments.multisampleColors[i] = renderTarget;
                }
                attachments.colors[i] = resolveTarget != null ? resolveTarget : renderTarget;

                if (renderTarget != null) {
                    if (renderTarget.imageLayout != VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
                        VkBarrierUtil.transitionColorImage(cmd, renderTarget.image,
                                renderTarget.imageLayout, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                                renderTarget.mipLevels, renderTarget.layerCount);
                        renderTarget.imageLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
                    }
                    colorAttachments.get(i)
                            .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                            .imageView(renderTarget == resolveTarget
                                    ? attachmentView(frame, renderTarget, i, rb, pass)
                                    : renderTarget.view)
                            .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                            .loadOp(loadColor)
                            .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                            .clearValue(clearValues.get(i));
                }
            }

            FrameBuffer.RenderBuffer depthBuffer = pass.target.getDepthBuffer();
            if (depthBuffer != null) {
                VkTexture depthTex = multisampled && gpu.multisampleDepth != null
                        ? gpu.multisampleDepth
                        : resolveDepthAttachment(frame, gpu, depthBuffer);
                if (!multisampled) {
                    attachments.depth = depthTex;
                } else {
                    attachments.multisampleDepth = depthTex;
                }
                if (depthTex != null) {
                    if (depthTex.imageLayout != VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
                        VkBarrierUtil.transitionDepthImageToAttachment(cmd, depthTex.image,
                                depthTex.imageLayout, VkBarrierUtil.depthAspect(depthTex.hasStencil),
                                depthTex.layerCount);
                        depthTex.imageLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
                    }
                    depthAttachment = VkRenderingAttachmentInfoKHR.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                            .imageView(multisampled && gpu.multisampleDepth != null
                                    ? depthTex.view
                                    : frame.runtime.getAttachmentView(depthTex,
                                            pass.depthLevel, pass.depthLayer))
                            .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                            .loadOp(loadDepth)
                            .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                            .clearValue(clearValues.get(colorCount));
                }
            }
        }

        VkRenderingInfoKHR ri = VkRenderingInfoKHR.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_RENDERING_INFO_KHR)
                .layerCount(1)
                .pColorAttachments(colorAttachments)
                .pDepthAttachment(depthAttachment);
        ri.renderArea().offset().set(0, 0);
        // 兜底：renderArea 不得超过 attachment 尺寸（默认帧缓冲即交换链尺寸）。
        // 正常路径下 pass.width/height 已与 frame.width/height 一致，这里防止后续
        // 任何 resize/重建时序问题再次产生越界渲染。
        int renderWidth = pass.width;
        int renderHeight = pass.height;
        if (pass.target == null) {
            renderWidth = Math.min(renderWidth, frame.width);
            renderHeight = Math.min(renderHeight, frame.height);
        }
        ri.renderArea().extent().set(Math.max(1, renderWidth), Math.max(1, renderHeight));

        vkCmdBeginRenderingKHR(cmd, ri);
        return attachments;
    }

    private void endPass(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame,
            int swapchainIndex, DrawQueue.RenderPass pass, PassAttachments attachments) {
        if (attachments == null) {
            return;
        }

        if (pass.target == null) {
            if (attachments.isMultisampled() && attachments.multisampleColors[0] != null) {
                resolveToSwapchain(cmd, stack, frame, swapchainIndex, attachments.multisampleColors[0]);
            }
            return;
        }

        if (attachments.isMultisampled()) {
            for (int i = 0; i < attachments.multisampleColors.length; i++) {
                resolveColor(cmd, stack, attachments.multisampleColors[i], attachments.colors[i]);
            }
            // 深度附件暂不做 MSAA resolve（阴影贴图等非 MSAA 路径不受影响）。
            return;
        }

        for (VkTexture tex : attachments.colors) {
            if (tex != null && tex.imageLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
                VkBarrierUtil.transitionColorImage(cmd, tex.image, tex.imageLayout,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        tex.mipLevels, tex.layerCount);
                tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            }
        }
        VkTexture depth = attachments.depth;
        if (depth != null && depth.imageLayout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            VkBarrierUtil.transitionDepthImageFromAttachment(cmd, depth.image,
                    VkBarrierUtil.depthAspect(depth.hasStencil), depth.layerCount);
            depth.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }
    }

    /**
     * 把 MSAA 颜色附件 resolve 到单采样目标，并恢复两者的布局。
     */
    private void resolveColor(VkCommandBuffer cmd, MemoryStack stack, VkTexture src, VkTexture dst) {
        if (src == null || dst == null || src.image == dst.image || src.image == 0L || dst.image == 0L) {
            return;
        }
        if (src.imageLayout != VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            VkBarrierUtil.transitionColorImage(cmd, src.image, src.imageLayout,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            src.imageLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        }
        if (dst.imageLayout != VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            VkBarrierUtil.transitionColorImage(cmd, dst.image, dst.imageLayout,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            dst.imageLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        }

        VkImageResolve.Buffer region = VkImageResolve.calloc(1, stack);
        region.srcSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.dstSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.extent().set(Math.min(src.width, dst.width), Math.min(src.height, dst.height), 1);

        vkCmdResolveImage(cmd,
                src.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                dst.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region);

        VkBarrierUtil.transitionColorImage(cmd, dst.image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        dst.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

        VkBarrierUtil.transitionColorImage(cmd, src.image,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        src.imageLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    }

    /**
     * 把主窗口 MSAA 颜色附件 resolve 到交换链图像。
     * 结束时两者都回到 {@code COLOR_ATTACHMENT_OPTIMAL}，随后 {@code recordFrame} 再转到 PRESENT。
     */
    private void resolveToSwapchain(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame,
            int swapchainIndex, VkTexture src) {
        long dstImage = frame.swapchain.getImage(swapchainIndex);

        VkBarrierUtil.transitionColorImage(cmd, src.image,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        src.imageLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;

        VkBarrierUtil.transitionSwapchainImage(cmd, frame, swapchainIndex,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        frame.swapchain.setImageLayout(swapchainIndex, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);

        VkImageResolve.Buffer region = VkImageResolve.calloc(1, stack);
        region.srcSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.dstSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.extent().set(frame.width, frame.height, 1);

        vkCmdResolveImage(cmd,
                src.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region);

        VkBarrierUtil.transitionSwapchainImage(cmd, frame, swapchainIndex,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        frame.swapchain.setImageLayout(swapchainIndex, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

        VkBarrierUtil.transitionColorImage(cmd, src.image,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        src.imageLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    }

    /**
     * 创建/复用一个 FrameBuffer 的 MSAA 附件（颜色 + 深度）。
     */
    private void ensureMultisampleResources(VulkanFrameInfo frame, VkFrameBufferGpu gpu,
            DrawQueue.RenderPass pass, int samples, int colorCount) {
        boolean recreate = gpu.multisampleCount != samples
                || gpu.multisampleColors.size() != colorCount
                || gpu.width != pass.width
                || gpu.height != pass.height
                || (pass.target.getDepthBuffer() != null && gpu.multisampleDepth == null)
                || (pass.target.getDepthBuffer() == null && gpu.multisampleDepth != null);
        if (!recreate) {
            return;
        }

        for (VkTexture tex : gpu.multisampleColors) {
            if (tex != null) {
                frame.runtime.destroyInternalTexture(tex);
            }
        }
        gpu.multisampleColors.clear();
        if (gpu.multisampleDepth != null) {
            frame.runtime.destroyInternalTexture(gpu.multisampleDepth);
            gpu.multisampleDepth = null;
        }

        for (int i = 0; i < colorCount; i++) {
            FrameBuffer.RenderBuffer rb = pass.target.getColorBuffer(i);
            int format = (rb != null && rb.getFormat() != null)
                    ? VkFormats.color(rb.getFormat(), pass.target.isSrgb())
                    : VK_FORMAT_R8G8B8A8_UNORM;
            requireColorAttachmentFormat(frame, format);
            gpu.multisampleColors.add(frame.runtime.createInternalMultisampleColor(
                    pass.width, pass.height, format, samples));
        }

        FrameBuffer.RenderBuffer depthBuffer = pass.target.getDepthBuffer();
        if (depthBuffer != null) {
            int depthFormat = (depthBuffer.getFormat() != null)
                    ? VkFormats.depth(depthBuffer.getFormat())
                    : VK_FORMAT_D32_SFLOAT;
            gpu.multisampleDepth = frame.runtime.createInternalMultisampleDepth(
                    pass.width, pass.height, depthFormat, samples);
        }

        gpu.width = pass.width;
        gpu.height = pass.height;
        gpu.multisampleCount = samples;
    }

    /**
     * 颜色附件视图：附件 0 使用 pass 里快照的 layer/mip（应用可能在两次
     * {@code setFrameBuffer()} 之间切换 cube face），其它附件直接读 RenderBuffer。
     */
    private long attachmentView(VulkanFrameInfo frame, VkTexture tex, int index,
            FrameBuffer.RenderBuffer rb, DrawQueue.RenderPass pass) {
        int level;
        int layer;
        if (index == 0) {
            level = pass.colorLevel;
            layer = pass.colorLayer;
        } else {
            level = rb != null ? Math.max(0, rb.getLevel()) : 0;
            layer = subresourceLayer(rb);
        }
        return frame.runtime.getAttachmentView(tex, level, layer);
    }

    /**
     * cube face 与 2D array slice 在 Vulkan 里都对应 image 的 array layer。
     */
    private static int subresourceLayer(FrameBuffer.RenderBuffer rb) {
        if (rb == null) {
            return 0;
        }
        com.jme3.texture.Texture tex = rb.getTexture();
        if (tex != null && tex.getType() == com.jme3.texture.Texture.Type.CubeMap) {
            return Math.max(0, rb.getFace());
        }
        return Math.max(0, rb.getLayer());
    }

    private VkTexture resolveColorAttachment(VulkanFrameInfo frame, VkFrameBufferGpu gpu,
            int index, FrameBuffer.RenderBuffer rb) {
        if (rb == null) {
            return null;
        }
        if (rb.getTexture() != null) {
            return frame.runtime.getOrCreateVkTexture(rb.getTexture());
        }
        while (gpu.internalColorBuffers.size() <= index) {
            gpu.internalColorBuffers.add(null);
        }
        VkTexture internal = gpu.internalColorBuffers.get(index);
        if (internal == null) {
            int format = (rb.getFormat() != null)
                    ? VkFormats.color(rb.getFormat(), false)
                    : VK_FORMAT_R8G8B8A8_UNORM;
            requireColorAttachmentFormat(frame, format);
            internal = frame.runtime.createInternalTexture(gpu.width, gpu.height, format);
            gpu.internalColorBuffers.set(index, internal);
        }
        return internal;
    }

    /**
     * 兜底：内部颜色附件（MSAA / 无 Texture 的 RenderBuffer）只允许创建成
     * 设备真正支持的颜色附件格式。正常情况下 {@code getPassKey} 已经拦下非法格式，
     * 这里防止 {@code -Djme3.vulkan.passFormatCheck=off} 时生成非法 {@code VkImage} usage。
     */
    private static void requireColorAttachmentFormat(VulkanFrameInfo frame, int vkFormat) {
        if (!frame.runtime.supportsColorAttachment(vkFormat)) {
            throw new IllegalStateException("Internal color attachment format "
                    + VkFormats.vkFormatName(vkFormat) + " is not renderable on this device");
        }
    }

    private VkTexture resolveDepthAttachment(VulkanFrameInfo frame, VkFrameBufferGpu gpu,
            FrameBuffer.RenderBuffer depthBuffer) {
        if (depthBuffer.getTexture() != null) {
            return frame.runtime.getOrCreateVkTexture(depthBuffer.getTexture());
        }
        if (gpu.internalDepthTexture == null) {
            int format = (depthBuffer.getFormat() != null)
                    ? VkFormats.depth(depthBuffer.getFormat())
                    : VK_FORMAT_D32_SFLOAT;
            gpu.internalDepthTexture = frame.runtime.createInternalDepthTexture(gpu.width, gpu.height, format);
        }
        return gpu.internalDepthTexture;
    }

    // ==================================================================
    // 拷贝命令
    // ==================================================================

    private void executeCopies(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame, int swapchainIndex) {
        java.util.List<CopyCmd> copies = drawQueue.getCopyCommands();
        if (copies == null || copies.isEmpty()) return;

        for (CopyCmd copy : copies) {
            if (copy.copyColor) executeSingleCopy(cmd, stack, frame, swapchainIndex, copy.src, copy.dst, true);
            if (copy.copyDepth) executeSingleCopy(cmd, stack, frame, swapchainIndex, copy.src, copy.dst, false);
        }
    }

    private void executeSingleCopy(VkCommandBuffer cmd, MemoryStack stack, VulkanFrameInfo frame,
            int swapchainIndex, FrameBuffer srcFb, FrameBuffer dstFb, boolean isColor) {
        long srcImage = 0;
        int srcW = 0, srcH = 0;
        int srcSamples = 1;
        long dstImage = 0;
        int dstW = 0, dstH = 0;
        int dstSamples = 1;

        int aspectMask = isColor ? VK_IMAGE_ASPECT_COLOR_BIT : VK_IMAGE_ASPECT_DEPTH_BIT;

        if (srcFb == null) {
            srcImage = isColor ? frame.swapchain.getImage(swapchainIndex) : frame.swapchain.getDepthImage();
            srcW = frame.width;
            srcH = frame.height;
        } else {
            FrameBuffer.RenderBuffer rb = isColor ? srcFb.getColorBuffer() : srcFb.getDepthBuffer();
            if (rb != null && rb.getTexture() != null) {
                VkTexture vkTex = frame.runtime.getOrCreateVkTexture(rb.getTexture());
                if (vkTex != null && vkTex.image != 0) {
                    srcImage = vkTex.image;
                    srcW = vkTex.width;
                    srcH = vkTex.height;
                }
            }
            srcSamples = srcFb.getSamples() > 1 ? srcFb.getSamples() : 1;
        }

        if (dstFb == null) {
            dstImage = isColor ? frame.swapchain.getImage(swapchainIndex) : frame.swapchain.getDepthImage();
            dstW = frame.width;
            dstH = frame.height;
        } else {
            FrameBuffer.RenderBuffer rb = isColor ? dstFb.getColorBuffer() : dstFb.getDepthBuffer();
            if (rb != null && rb.getTexture() != null) {
                VkTexture vkTex = frame.runtime.getOrCreateVkTexture(rb.getTexture());
                if (vkTex != null && vkTex.image != 0) {
                    dstImage = vkTex.image;
                    dstW = vkTex.width;
                    dstH = vkTex.height;
                }
            }
            dstSamples = dstFb.getSamples() > 1 ? dstFb.getSamples() : 1;
        }

        if (srcImage == 0 || dstImage == 0 || srcImage == dstImage) return;

        transitionImageForCopy(cmd, stack, srcImage, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, aspectMask);
        transitionImageForCopy(cmd, stack, dstImage, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, aspectMask);

        if (srcSamples > 1 && dstSamples == 1) {
            VkImageResolve.Buffer resolve = VkImageResolve.calloc(1, stack);
            resolve.srcSubresource().aspectMask(aspectMask).layerCount(1);
            resolve.dstSubresource().aspectMask(aspectMask).layerCount(1);
            resolve.extent().set(Math.min(srcW, dstW), Math.min(srcH, dstH), 1);
            vkCmdResolveImage(cmd, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, resolve);
        } else {
            VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
            blit.srcSubresource().aspectMask(aspectMask).layerCount(1);
            blit.srcOffsets(1).set(srcW, srcH, 1);
            blit.dstSubresource().aspectMask(aspectMask).layerCount(1);
            blit.dstOffsets(1).set(dstW, dstH, 1);
            int filter = isColor ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
            vkCmdBlitImage(cmd, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, filter);
        }

        int finalSrcLayout = isColor
                ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        int finalDstLayout = (dstFb == null) ? finalSrcLayout : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

        transitionImageForCopy(cmd, stack, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                finalSrcLayout, aspectMask);
        transitionImageForCopy(cmd, stack, dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                finalDstLayout, aspectMask);
    }

    private void transitionImageForCopy(VkCommandBuffer cmd, MemoryStack stack, long image,
            int oldLayout, int newLayout, int aspectMask) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                .sType$Default().oldLayout(oldLayout).newLayout(newLayout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.subresourceRange().aspectMask(aspectMask).levelCount(1).layerCount(1);
        barrier.srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT);
        barrier.dstAccessMask(VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
    }
}
