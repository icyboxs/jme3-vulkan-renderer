package com.jme3.renderer.vulkan.render;

import com.jme3.renderer.vulkan.cmd.DrawCmd;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;

/**
 * 视口与裁剪矩形状态管理器
 *
 * <p>从 {@link DrawExecutor} 中抽取，维护上一帧的视口/裁剪矩形状态，
 * 仅在状态发生变化时才向 Vulkan 命令缓冲区发出 vkCmdSetViewport / vkCmdSetScissor，
 * 避免冗余的 Vulkan API 调用。
 *
 * <p>内部负责 jME3 坐标系（左上角原点）到 Vulkan 坐标系（左下角原点、Y 轴翻转）的转换。
 */
final class ViewportScissorState {

    private int lastVpX = Integer.MIN_VALUE;
    private int lastVpY = Integer.MIN_VALUE;
    private int lastVpW = Integer.MIN_VALUE;
    private int lastVpH = Integer.MIN_VALUE;
    private float lastDepthStart = Float.NaN;
    private float lastDepthEnd = Float.NaN;
    private int lastScX = Integer.MIN_VALUE;
    private int lastScY = Integer.MIN_VALUE;
    private int lastScW = Integer.MIN_VALUE;
    private int lastScH = Integer.MIN_VALUE;

    ViewportScissorState() {
    }

    /**
     * 若视口状态发生变化，则向命令缓冲区发出 vkCmdSetViewport。
     * 内部执行 Y 轴翻转（Vulkan 视口高度为负值）和边界裁剪。
     */
    void applyViewport(VkCommandBuffer cmd, MemoryStack frameStack, DrawCmd dc, int fbW, int fbH) {
        if (dc.vpX == lastVpX && dc.vpY == lastVpY && dc.vpW == lastVpW && dc.vpH == lastVpH
                && dc.depthRangeStart == lastDepthStart && dc.depthRangeEnd == lastDepthEnd) {
            return;
        }

        int vx = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpX : 0;
        int vy = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpY : 0;
        int vw = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpW : fbW;
        int vh = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpH : fbH;

        if (vx < 0) { vw += vx; vx = 0; }
        if (vy < 0) { vh += vy; vy = 0; }
        if (vx > fbW) { vx = fbW; }
        if (vy > fbH) { vy = fbH; }
        if (vx + vw > fbW) { vw = fbW - vx; }
        if (vy + vh > fbH) { vh = fbH - vy; }
        if (vw < 1) { vw = 1; }
        if (vh < 1) { vh = 1; }

        // 【Y 轴翻转：Vulkan 视口原点在左下角】
        float vkVpX = (float) vx;
        float vkVpY = (float) (fbH - vy);
        float vkVpW = (float) vw;
        float vkVpH = (float) (-vh);

        VkViewport.Buffer vp = VkViewport.calloc(1, frameStack)
                .x(vkVpX).y(vkVpY).width(vkVpW).height(vkVpH)
                .minDepth(dc.depthRangeStart).maxDepth(dc.depthRangeEnd);

        vkCmdSetViewport(cmd, 0, vp);

        lastVpX = dc.vpX;
        lastVpY = dc.vpY;
        lastVpW = dc.vpW;
        lastVpH = dc.vpH;
        lastDepthStart = dc.depthRangeStart;
        lastDepthEnd = dc.depthRangeEnd;
    }

    /**
     * 若裁剪矩形状态发生变化，则向命令缓冲区发出 vkCmdSetScissor。
     * 当 clipEnabled 为 false 时，裁剪矩形跟随视口。
     */
    void applyScissor(VkCommandBuffer cmd, MemoryStack frameStack, DrawCmd dc, int fbW, int fbH) {
        int sx;
        int sy;
        int sw;
        int sh;

        if (dc.clipEnabled) {
            sx = dc.clipX;
            sw = dc.clipW;
            sh = dc.clipH;
            sy = fbH - dc.clipY - sh;
        } else {
            int vx = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpX : 0;
            int vy = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpY : 0;
            int vw = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpW : fbW;
            int vh = (dc.vpW > 0 && dc.vpH > 0) ? dc.vpH : fbH;
            sx = vx;
            sy = vy;
            sw = vw;
            sh = vh;
        }

        if (sx < 0) { sw += sx; sx = 0; }
        if (sy < 0) { sh += sy; sy = 0; }
        if (sx > fbW) { sx = fbW; }
        if (sy > fbH) { sy = fbH; }
        if (sx + sw > fbW) { sw = fbW - sx; }
        if (sy + sh > fbH) { sh = fbH - sy; }
        if (sw < 0) { sw = 0; }
        if (sh < 0) { sh = 0; }

        if (sx == lastScX && sy == lastScY && sw == lastScW && sh == lastScH) {
            return;
        }

        VkRect2D.Buffer sc = VkRect2D.calloc(1, frameStack);
        sc.offset().set(sx, sy);
        sc.extent().set(sw, sh);

        vkCmdSetScissor(cmd, 0, sc);

        lastScX = sx;
        lastScY = sy;
        lastScW = sw;
        lastScH = sh;
    }

    /**
     * 重置所有缓存状态，强制下一帧重新设置视口和裁剪矩形。
     */
    void reset() {
        lastVpX = Integer.MIN_VALUE;
        lastVpY = Integer.MIN_VALUE;
        lastVpW = Integer.MIN_VALUE;
        lastVpH = Integer.MIN_VALUE;
        lastDepthStart = Float.NaN;
        lastDepthEnd = Float.NaN;
        lastScX = Integer.MIN_VALUE;
        lastScY = Integer.MIN_VALUE;
        lastScW = Integer.MIN_VALUE;
        lastScH = Integer.MIN_VALUE;
    }
}
