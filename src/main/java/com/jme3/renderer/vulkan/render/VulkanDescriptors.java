package com.jme3.renderer.vulkan.render;

import com.jme3.math.ColorRGBA;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.resource.VkBuffer;
import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.renderer.vulkan.resource.VkUboLayout;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.util.logging.Logger;

import static org.lwjgl.system.MemoryUtil.memAllocPointer;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memPutFloat;
import static org.lwjgl.util.vma.Vma.vmaFlushAllocation;
import static org.lwjgl.util.vma.Vma.vmaMapMemory;
import static org.lwjgl.util.vma.Vma.vmaUnmapMemory;
import static org.lwjgl.vulkan.VK10.*;

public final class VulkanDescriptors {

    private static final Logger LOGGER = Logger.getLogger(VulkanDescriptors.class.getName());

    // 复用临时矩阵数组，避免每 draw 分配
    private final float[] tmpMat16 = new float[16];

    private final VkContext vk;
    private final VkResourceFactory rf;
    private final int framesInFlight;
    private final com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats;

    private VkBuffer ubo;
    private VkTexture whiteTex;

    // 持久化映射指针
    private long uboMappedPointer = 0L;
    /** 映射区的持久 FloatBuffer 视图，避免每 draw 新建包装对象。 */
    private java.nio.FloatBuffer uboFloatView;

    private static final int DEFAULT_PER_DRAW_ALIGNMENT = 256;
    private static final int DEFAULT_PER_DRAW_SLICE_SIZE = 4096;
    /**
     * 每帧 UBO 环形缓冲预留的 draw 槽位数。
     *
     * <p>原本是 65536，即每帧预留 65536 × 4 KiB = 256 MiB、双帧 512 MiB——RTS 实测
     * 每帧只有 65 个 draw（不到 1 MiB），纯属白占显存，低显存设备上还会让 VMA 分配
     * 更大块。8192 个槽位 = 32 MiB/帧，已经能覆盖极端场景（超过时
     * {@link #allocPerDraw} 会抛 {@code UBO overflow}，属于可见的失败而不是静默错误）。</p>
     */
    static final int PER_FRAME_MAX_DRAWS = 8192;

    /**
     * C12（gpuSmoke 验证层修正）：SBD 描述符的<b>具体 range</b>。
     * VU 要求「动态类型描述符若 range=VK_WHOLE_SIZE，则 dynamicOffset 必须为 0」——
     * 本后端的槽位差异全靠 dynamicOffset，故 range 取固定常量 R；环每帧预留 R
     * 头寸（{@link #allocLimitBytes}），保证 {@code dynamicOffset + R ≤ bufferSize}；
     * 合并组实例数按 {@code R/stride} 封顶，保证 {@code [base, base+n×stride) ⊆ view}。
     */
    public static final int INSTANCE_VIEW_BYTES = 1 << 20; // 1 MiB

    /** autoInstance 在场时每帧环头寸上限（预留 SBD 视图余量；关时无变化）。 */
    private int allocLimitBytes() {
        return com.jme3.renderer.vulkan.VulkanRuntimeOptions.isAutoInstanceEnabled()
                ? perFrameBytes - INSTANCE_VIEW_BYTES
                : perFrameBytes;
    }

    /** C12 执行器：给定实例步长，返回 R 允许的最大合并实例数（与 cap 取小）。 */
    public int maxMergeInstances(int stride) {
        if (stride <= 0) {
            return 0;
        }
        return INSTANCE_VIEW_BYTES / stride;
    }

    private int perDrawAlignment = DEFAULT_PER_DRAW_ALIGNMENT;
    private int perDrawSliceSize = DEFAULT_PER_DRAW_SLICE_SIZE;
    private int perFrameBytes = PER_FRAME_MAX_DRAWS * DEFAULT_PER_DRAW_SLICE_SIZE;

    private int[] headBytes;

    public VulkanDescriptors(VkContext vk, VkResourceFactory rf, int framesInFlight) {
        this(vk, rf, framesInFlight, null);
    }

    public VulkanDescriptors(VkContext vk, VkResourceFactory rf, int framesInFlight,
            com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats) {
        this.stats = stats;
        if (vk == null) {
            throw new IllegalArgumentException("vk is null");
        }
        if (rf == null) {
            throw new IllegalArgumentException("rf is null");
        }
        if (framesInFlight <= 0) {
            throw new IllegalArgumentException("framesInFlight must be > 0");
        }
        this.vk = vk;
        this.rf = rf;
        this.framesInFlight = framesInFlight;
    }

    public void init(VkTexture whiteTex) {
        this.whiteTex = whiteTex;

        int totalSize = framesInFlight * perFrameBytes;
        // C12: 环同时充当实例 SSBO（STORAGE_BUFFER_DYNAMIC 绑定），usage 必须带
        // STORAGE_BUFFER_BIT；仅加位不改任何既有 UBO 行为。
        ubo = rf.createBuffer(
                totalSize,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );
        if (ubo == null || ubo.memory == 0L || ubo.handle == 0L) {
            throw new IllegalStateException("createBuffer failed for UBO");
        }

        headBytes = new int[framesInFlight];

        PointerBuffer p = memAllocPointer(1);
        try {
            // [VMA 修改]: 使用 vmaMapMemory 代替 vkMapMemory
            int err = vmaMapMemory(vk.vmaAllocator(), ubo.memory, p);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vmaMapMemory failed on init, err=" + err);
            }
            uboMappedPointer = p.get(0);
            if (uboMappedPointer == 0L) {
                throw new IllegalStateException("vmaMapMemory returned null pointer");
            }
            // 持久 FloatBuffer 视图：每 draw 只改 position/limit，不再新建包装对象
            uboFloatView = org.lwjgl.system.MemoryUtil.memFloatBuffer(uboMappedPointer, totalSize / 4);
        } finally {
            memFree(p);
        }
    }

    public VkBuffer getUbo() {
        return ubo;
    }

    public void destroy() {
        if (ubo != null) {            if (uboMappedPointer != 0L) {
                // [VMA 修改]: 使用 vmaUnmapMemory 代替 vkUnmapMemory
                vmaUnmapMemory(vk.vmaAllocator(), ubo.memory);
                uboMappedPointer = 0L;
            }
            rf.destroyBuffer(ubo);
            ubo = null;
        }
        uboFloatView = null;
        whiteTex = null;
        headBytes = null;
    }

    public void beginFrame(int frameIndex) {
        checkFrameIndex(frameIndex);
        headBytes[frameIndex] = 0;
    }

    public int allocPerDraw(int frameIndex, int requiredSliceSize) {
        checkFrameIndex(frameIndex);
        int head = headBytes[frameIndex];
        int alignedReq = alignUp(Math.max(16, requiredSliceSize), perDrawAlignment);

        if (head + alignedReq > allocLimitBytes()) {
            throw new IllegalStateException("UBO overflow: frame=" + frameIndex);
        }

        headBytes[frameIndex] = head + alignedReq;
        // 【核心修复 5】：返回带帧偏移的绝对地址
        return (int) (frameBaseBytes(frameIndex) + head);
    }

    /**
     * C12（设计定稿项 2/附录 2-C）：为合并 run <b>一次连续预留</b> N 个实例槽
     * （Godot 式整块，而非逐对象散点分配——同一 run 的 N 段在环上必然相邻，
     * merged draw 的 descriptor 只需 {ring, 0, WHOLE_SIZE} + dynamicOffset=base）。
     *
     * @return 首个实例槽的绝对字节偏移（含帧基址）
     * @throws IllegalStateException 环容量不足（调用方回退逐 draw，不是错误丢弃）
     */
    public int allocPerDrawRange(int frameIndex, int sliceSize, int instances) {
        checkFrameIndex(frameIndex);
        int alignedSlice = alignUp(Math.max(16, sliceSize), perDrawAlignment);
        long total = (long) alignedSlice * Math.max(1, instances);
        int head = headBytes[frameIndex];
        if (total > allocLimitBytes() - head) {
            throw new IllegalStateException("UBO range overflow: frame=" + frameIndex
                    + ", need=" + total + " B (" + instances + "×" + alignedSlice
                    + "), remaining=" + (perFrameBytes - head));
        }
        headBytes[frameIndex] = head + (int) total;
        return (int) (frameBaseBytes(frameIndex) + head);
    }

    /** 合并路径的实例步长（与 {@link #allocPerDrawRange} 的对齐规则一致）。 */
    public int alignedSlice(int sliceSize) {
        return alignUp(Math.max(16, sliceSize), perDrawAlignment);
    }

    public void writePerDraw(int frameIndex, int dynamicOffsetAbsolute, float[] uboData, int fbWidth, int fbHeight, float timeSeconds, VkUboLayout layout, boolean timeFromJme) {
        checkFrameIndex(frameIndex);
        if (layout == null) {
            throw new IllegalArgumentException("layout is null");
        }
        if (ubo == null || uboMappedPointer == 0L) {
            throw new IllegalStateException("UBO not mapped");
        }

        // 【核心修复 6】：直接使用绝对地址映射内存
        long mapped = uboMappedPointer + (long) dynamicOffsetAbsolute;

        if (uboData != null) {
            int floatCount = Math.min(layout.sliceSize / 4, uboData.length);
            java.nio.FloatBuffer dst = uboFloatView;
            if (dst != null && (long) dynamicOffsetAbsolute / 4 + floatCount <= dst.capacity()) {
                dst.position(dynamicOffsetAbsolute / 4);
                dst.put(uboData, 0, floatCount);
            } else {
                java.nio.FloatBuffer fallback = org.lwjgl.system.MemoryUtil.memFloatBuffer(mapped, floatCount);
                fallback.put(uboData, 0, floatCount);
            }
        }

        // 注意：这里只能写各自成员真正占用的字节数。
        // g_Resolution 是 vec2（std140 占 8 字节），g_Time 是 float（占 4 字节）。
        // 早期实现按“一个 vec4 槽位”写 16 字节，会在
        //     vec2 g_Resolution;  // offset 0
        //     float g_Time;       // offset 8
        //     mat4 g_ViewProjection... // offset 16
        // 这种布局下把 g_Time 的写操作覆盖到 offset 16..23，直接清零矩阵的
        // 前两个元素，导致所有使用 Resolution/Time 的着色器（CRT 按钮、
        // StarrySky 等）顶点位置退化而完全不可见。
        if (layout.offResolution >= 0) {
            long dst = mapped + layout.offResolution;
            org.lwjgl.system.MemoryUtil.memPutFloat(dst, (float) fbWidth);
            org.lwjgl.system.MemoryUtil.memPutFloat(dst + 4, (float) fbHeight);
        }

        // g_Time 只在材质没有绑定 Time 世界参数时才用后端经过时间兜底。
        // 绑定了的话 uboData 里已经是 jME 的 Timer.getTimeInSeconds()（与 GL 同源），
        // 覆盖它会让时间基准分叉（旧实现写的是 System.nanoTime()*1e-9 = 开机时长）。
        if (layout.offTime >= 0 && !timeFromJme) {
            org.lwjgl.system.MemoryUtil.memPutFloat(mapped + layout.offTime, timeSeconds);
        }

        if (stats != null) {
            stats.uboBytes += layout.sliceSize;
        }
    }

    private void checkFrameIndex(int frameIndex) {
        if (headBytes == null) {
            throw new IllegalStateException("VulkanDescriptors not initialized");
        }
        if (frameIndex < 0 || frameIndex >= framesInFlight) {
            throw new IllegalArgumentException(
                    "frameIndex out of range: " + frameIndex + ", framesInFlight=" + framesInFlight);
        }
    }

    private long frameBaseBytes(int frameIndex) {
        return (long) frameIndex * perFrameBytes;
    }

    public void setPerDrawAlignment(int alignment) {
        int a = Math.max(16, alignment > 0 ? alignment : DEFAULT_PER_DRAW_ALIGNMENT);
        this.perDrawAlignment = a;
        this.perDrawSliceSize = alignUp(this.perDrawSliceSize, this.perDrawAlignment);
        this.perFrameBytes = PER_FRAME_MAX_DRAWS * this.perDrawSliceSize;
    }

    public void ensurePerDrawSliceSizeAtLeast(int requiredSliceSize) {
        int req = Math.max(16, requiredSliceSize);
        int alignedReq = alignUp(req, perDrawAlignment);
        if (alignedReq > perDrawSliceSize) {
            perDrawSliceSize = alignedReq;
            perFrameBytes = PER_FRAME_MAX_DRAWS * perDrawSliceSize;
        }
    }

    private static int alignUp(int v, int a) {
        return a <= 0 ? v : ((v + a - 1) / a) * a;
    }

    public void writeSingleSampledImage(long dstSet, int dstBinding, VkTexture tex, long sampler) {
        if (dstSet == 0L) {
            throw new IllegalArgumentException("dstSet == 0");
        }
        if (dstBinding < 0) {
            throw new IllegalArgumentException("dstBinding < 0: " + dstBinding);
        }
        if (tex == null) {
            throw new IllegalArgumentException("tex == null");
        }
        if (tex.view == 0L) {
            throw new IllegalArgumentException("tex.view == 0");
        }

        long useSampler = (sampler != 0L) ? sampler : tex.sampler;
        if (useSampler == 0L) {
            throw new IllegalArgumentException("sampler == 0 and tex.sampler == 0");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack)
                    .sampler(useSampler)
                    .imageView(tex.view)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkWriteDescriptorSet.Buffer wr = VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0)
                    .sType$Default()
                    .dstSet(dstSet)
                    .dstBinding(dstBinding)
                    .dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(ii);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }

    /**
     * 写入采样器数组（{@code descriptorCount = textures.length}），
     * 支持 {@code uniform sampler2D m_Tex[4]}。
     *
     * @param dstSet     目标描述符集
     * @param dstBinding binding 编号
     * @param textures   数组元素，长度必须与反射出的 descriptorCount 一致
     */
    public void writeSampledImageArray(long dstSet, int dstBinding, VkTexture[] textures) {
        if (dstSet == 0L) {
            throw new IllegalArgumentException("dstSet == 0");
        }
        if (textures == null || textures.length == 0) {
            throw new IllegalArgumentException("textures is empty");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(textures.length, stack);
            for (int i = 0; i < textures.length; i++) {
                VkTexture tex = textures[i];
                ii.get(i)
                        .sampler(tex.sampler)
                        .imageView(tex.view)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }

            VkWriteDescriptorSet.Buffer wr = VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0)
                    .sType$Default()
                    .dstSet(dstSet)
                    .dstBinding(dstBinding)
                    .dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(textures.length)
                    .pImageInfo(ii);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }

    public void writeSingleBufferToSet(
            long dstSet,
            int dstBinding,
            long buffer,
            long offset,
            long range,
            boolean dynamic
    ) {
        if (dstSet == 0L) {
            throw new IllegalArgumentException("dstSet == 0");
        }
        if (dstBinding < 0) {
            throw new IllegalArgumentException("dstBinding < 0: " + dstBinding);
        }
        if (buffer == 0L) {
            throw new IllegalArgumentException("buffer == 0");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset < 0: " + offset);
        }
        if (range <= 0) {
            throw new IllegalArgumentException("range <= 0: " + range);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer)
                    .offset(offset)
                    .range(range);

            int dtype = dynamic ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC : VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;

            VkWriteDescriptorSet.Buffer wr = VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0)
                    .sType$Default()
                    .dstSet(dstSet)
                    .dstBinding(dstBinding)
                    .dstArrayElement(0)
                    .descriptorType(dtype)
                    .descriptorCount(1)
                    .pBufferInfo(bi);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }

    public void writeSingleStorageBufferToSet(long dstSet, int dstBinding, long buffer, long offset, long range) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkDescriptorBufferInfo.Buffer bi = org.lwjgl.vulkan.VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer).offset(offset).range(range);

            org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer wr = org.lwjgl.vulkan.VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0).sType$Default().dstSet(dstSet).dstBinding(dstBinding).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).pBufferInfo(bi);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }

    /**
     * C12：向描述符集写一个 {@code VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC} 绑定
     * （实例 SSBO 的 union 槽）。动态类型要求 {@code offset == 0}；range 必须传
     * <b>具体值</b>（{@link #INSTANCE_VIEW_BYTES}）——VK_WHOLE_SIZE 会把
     * dynamicOffset 钉死为 0（VUID 由 gpuSmoke 验证层实测抓出）。跨 run 描述符内容恒定
     * {ring, 0, R} ⇒ frame-cache 键无需 buffer/range 维度（C12 设计定稿项 4 的不变式，
     * 由 {@link #allocLimitBytes} 预留 R 头寸 + 执行器按 {@link #maxMergeInstances} 封顶
     * 共同保证 {@code [base, base+n×stride) ⊆ [base, base+R)}）。
     */
    public void writeStorageBufferDynamicToSet(long dstSet, int dstBinding, long buffer, long range) {
        if (dstSet == 0L || dstBinding < 0 || buffer == 0L) {
            throw new IllegalArgumentException("invalid SBD write args");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer)
                    .offset(0L)
                    .range(range);

            VkWriteDescriptorSet.Buffer wr = VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0)
                    .sType$Default()
                    .dstSet(dstSet)
                    .dstBinding(dstBinding)
                    .dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC)
                    .descriptorCount(1)
                    .pBufferInfo(bi);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }

    /**
     * C12 verify：映射区的持久 FloatBuffer（绝对下标读取，position 无关）。
     * 仅供 {@code autoInstanceVerify} 比对实例槽字节，热路径不使用。
     */
    public java.nio.FloatBuffer mappedFloats() {
        return uboFloatView;
    }

    public void writeSingleStorageImageToSet(long dstSet, int dstBinding, VkTexture tex) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkDescriptorImageInfo.Buffer ii = org.lwjgl.vulkan.VkDescriptorImageInfo.calloc(1, stack)
                    .imageView(tex.view).imageLayout(tex.imageLayout); // 使用挂载了正确图像数据的 Layout 枚举进行匹配

            org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer wr = org.lwjgl.vulkan.VkWriteDescriptorSet.calloc(1, stack);
            wr.get(0).sType$Default().dstSet(dstSet).dstBinding(dstBinding).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1).pImageInfo(ii);

            vkUpdateDescriptorSets(vk.device(), wr, null);
        }
    }
}
