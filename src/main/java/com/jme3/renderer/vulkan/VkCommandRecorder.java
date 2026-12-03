package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.render.VulkanFrameInfo;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * VkCommandRecorder：命令录制抽象�?
 * 功能：定义命令录制的接口
 * 原理：分离命令录制和提交逻辑
 * 作用�?
 * Renderer(前端)实现它，用于把上层绘图状态翻译为 Vulkan 命令�?
 * FrameDriver(后端)负责 acquire/submit/present，同步与帧循环调度�?
 * @author icyboxs
 */
public interface VkCommandRecorder {

    /**
     * 录制一帧到指定 command buffer。
     * 功能：将渲染状态转换为Vulkan命令
     * 原理：在提供的命令缓冲区中录制完整的渲染命令序列
     *
     * @param cmd            要写入命令的 VkCommandBuffer（已 reset，可 begin 录制）
     * @param swapchainIndex 当前 swapchain image index（对应 framebuffer index）
     * @param frameIndex
     * @param frame          当前帧只读上下文（renderPass/framebuffer/尺寸/clearColor/资源等）
     */
    void recordFrame(VkCommandBuffer cmd, int swapchainIndex, int frameIndex, VulkanFrameInfo frame);

    /**
     * 待录制队列里是否只有离屏目标的工作。
     *
     * <p>只有在这种情况下才能跳过 swapchain acquire，单独录制并提交，供
     * {@code readFrameBuffer()} 在绘制真正提交之前同步读取离屏纹理。</p>
     *
     * @return true 表示可以调用 {@link #recordOffscreenPasses}
     */
    default boolean hasOffscreenOnlyWork() {
        return false;
    }

    /**
     * 只录制“目标不是主帧缓冲”的 pass（以及离屏 copy）。
     *
     * @param cmd        已 begin 的命令缓冲
     * @param frameIndex 帧槽位（描述符/UBO 环使用）
     * @param frame      帧上下文
     * @return 录制的 pass/copy 数量；0 表示没有可提交的离屏工作
     */
    default int recordOffscreenPasses(VkCommandBuffer cmd, int frameIndex, VulkanFrameInfo frame) {
        return 0;
    }

    /**
     * 离屏工作已经单独提交并等待完成，回收队列里的 DrawCmd/CopyCmd。
     */
    default void onOffscreenWorkFlushed() {
    }
}