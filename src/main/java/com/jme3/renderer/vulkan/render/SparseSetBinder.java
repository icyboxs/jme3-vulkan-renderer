package com.jme3.renderer.vulkan.render;

import com.jme3.renderer.vulkan.binding.DescriptorBindResult;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;

/**
 * 稀疏描述符集绑定器
 *
 * <p>从 {@link DrawExecutor} 中抽取，负责把 {@link DescriptorBindResult} 中的描述符集
 * 绑定到 Vulkan 命令缓冲区。
 *
 * <p>当 setIndices 不连续时，需要将绑定拆分为多个连续的窗口（window），
 * 每个窗口内 set 编号连续，可以一次性调用 vkCmdBindDescriptorSets。
 * 动态偏移量需要按窗口正确分配。
 *
 * <p>实例化使用（每个 {@link DrawExecutor} 一个），内部的 {@code dynCountBySet}
 * 暂存数组会被复用，避免每 draw 分配。
 */
final class SparseSetBinder {

    /** 每个 set 的 dynamic 绑定数量（仅与绑定计划相关，逐 draw 复用）。 */
    private int[] dynCountBySet = new int[0];

    void bind(VkCommandBuffer cmd, MemoryStack stack,
            long pipelineLayout, DescriptorBindResult bindRes,
            int pipelineSetCount, int bindPoint) {
        if (bindRes == null || bindRes.sets == null || bindRes.sets.length == 0) {
            return;
        }
        int[] setIndices = bindRes.setIndices;
        long[] sets = bindRes.sets;
        int[] dynOffsets = (bindRes.dynamicOffsets != null) ? bindRes.dynamicOffsets : EMPTY_INTS;

        if (setIndices == null || setIndices.length == 0) {
            LongBuffer pSets = stack.mallocLong(sets.length);
            for (int i = 0; i < sets.length; i++) {
                pSets.put(i, sets[i]);
            }
            pSets.flip();

            IntBuffer pDyn = null;
            if (dynOffsets.length > 0) {
                pDyn = stack.mallocInt(dynOffsets.length);
                for (int v : dynOffsets) {
                    pDyn.put(v);
                }
                pDyn.flip();
            }
            vkCmdBindDescriptorSets(cmd, bindPoint, pipelineLayout, bindRes.firstSet, pSets, pDyn);
            return;
        }

        // 【按连续 set 编号拆分为窗口，逐窗口绑定】
        int[] dynCount = dynCountBySet(bindRes, pipelineSetCount);
        int dynCursor = 0;
        int i = 0;

        while (i < setIndices.length) {
            int winStart = i;
            int firstSet = setIndices[i];
            // 找到当前窗口的结束位置（set 编号不连续时断开）
            int j = i + 1;
            while (j < setIndices.length && setIndices[j] == setIndices[j - 1] + 1) {
                j++;
            }

            int windowCount = j - winStart;
            int dynCountWindow = 0;
            for (int k = winStart; k < j; k++) {
                dynCountWindow += dynCount[setIndices[k]];
            }

            LongBuffer pSets = stack.mallocLong(windowCount);
            for (int k = 0; k < windowCount; k++) {
                pSets.put(sets[winStart + k]);
            }
            pSets.flip();

            IntBuffer pDyn = null;
            if (dynCountWindow > 0) {
                pDyn = stack.mallocInt(dynCountWindow);
                for (int d = 0; d < dynCountWindow; d++) {
                    pDyn.put(dynOffsets[dynCursor + d]);
                }
                pDyn.flip();
            }

            vkCmdBindDescriptorSets(cmd, bindPoint, pipelineLayout, firstSet, pSets, pDyn);
            dynCursor += dynCountWindow;
            i = j;
        }
    }

    private int[] dynCountBySet(DescriptorBindResult bindRes, int pipelineSetCount) {
        int[] counts = dynCountBySet;
        if (counts.length < pipelineSetCount) {
            counts = new int[pipelineSetCount];
            dynCountBySet = counts;
        } else {
            java.util.Arrays.fill(counts, 0, pipelineSetCount, 0);
        }
        int[] dynSets = bindRes.dynamicOffsetSetIndices;
        if (dynSets == null || dynSets.length == 0) {
            return counts;
        }
        for (int s : dynSets) {
            if (s >= 0 && s < pipelineSetCount) {
                counts[s]++;
            }
        }
        return counts;
    }

    private static final int[] EMPTY_INTS = new int[0];
}
