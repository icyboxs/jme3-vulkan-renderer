package com.jme3.renderer.vulkan.runtime;

import com.jme3.renderer.vulkan.VulkanDeviceLimits;
import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_RESULT_64_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_TYPE_TIMESTAMP;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCmdResetQueryPool;
import static org.lwjgl.vulkan.VK10.vkCmdWriteTimestamp;
import static org.lwjgl.vulkan.VK10.vkCreateQueryPool;
import static org.lwjgl.vulkan.VK10.vkDestroyQueryPool;
import static org.lwjgl.vulkan.VK10.vkGetQueryPoolResults;

/**
 * 每个 profiler task 的 GPU 计时（jME {@code Caps.GpuTimerQuery} 的真实实现）。
 *
 * <p>jME 的 {@code Renderer.startProfiling(taskId)} / {@code stopProfiling()} 在
 * CPU 侧夹住一个渲染步骤，但这个后端把绘制<b>延迟录制</b>（{@code DrawQueue} →
 * {@code DefaultFrameRecorder}），并且按渲染目标分组、按材质排序，所以不能像 GL
 * 那样把 start/stop 直接变成前后两个 {@code glBeginQuery/glEndQuery}。</p>
 *
 * <p>替代方案：入队时给 {@code DrawCmd} 打上“当前 taskId”标签，录制时在
 * <b>该 task 的第一个 draw 之前</b>和<b>最后一个 draw 之后</b>各写一个
 * {@code vkCmdWriteTimestamp}。这样：</p>
 * <ul>
 *   <li>兄弟步骤（不同 bucket）各占独立的 query 对，互不影响；</li>
 *   <li>嵌套步骤（帧 &gt; 视口 &gt; bucket）时间天然重叠，正是 GPU 计时的语义；</li>
 *   <li>排序只影响同一 pass 内的 draw 顺序，不改变“这个 task 覆盖哪些 draw ”。</li>
 * </ul>
 *
 * <p>没有 draw 的步骤（例如 {@code ProcessQueues}）不会写 query，读取端返回 0，
 * 不再像旧实现那样把整帧 GPU 时间复制给每一行。</p>
 *
 * <p>每个 frame slot 拥有独立的 query 区间，录制前用
 * {@code vkCmdResetQueryPool} 清空；只有当该 slot 的 fence 已经等待过
 * （{@code VulkanFrameDriver} 保证）时才 reset，因此不会与在飞帧冲突。</p>
 */
public final class GpuTaskProfiler {

    private static final Logger LOGGER = Logger.getLogger(GpuTaskProfiler.class.getName());

    /** 单帧最多跟踪的 task 数；实际容量还会受 {@code maxQueryPoolSize} 限制。 */
    public static final int MAX_TASKS = 128;

    /** 低于这个容量就不值得启用（jME 一帧的正常步骤数远大于它）。 */
    private static final int MIN_TASKS = 8;

    private final VkDevice device;
    private final long queryPool;
    private final int slots;
    private final int capacity;
    private final float timestampPeriod;

    /** {@code slots * capacity} 个标记：本帧该 task 是否写过开始时间戳。 */
    private final boolean[] slotUsed;
    /** 最近一次采集到的 task GPU 纳秒数（所有 slot 共享，只保存最新一帧）。 */
    private final long[] lastNanos;
    private final boolean[] lastValid;

    private GpuTaskProfiler(VkDevice device, long queryPool, int slots, int capacity, float timestampPeriod) {
        this.device = device;
        this.queryPool = queryPool;
        this.slots = slots;
        this.capacity = capacity;
        this.timestampPeriod = timestampPeriod;
        this.slotUsed = new boolean[slots * capacity];
        this.lastNanos = new long[capacity];
        this.lastValid = new boolean[capacity];
    }

    /**
     * 创建设备级计时器。
     *
     * @return 设备不支持时间戳 / query pool 创建失败 / 容量过小时返回 {@code null}
     */
    public static GpuTaskProfiler create(VkContext vk, int slots) {
        if (vk == null || slots <= 0) {
            return null;
        }
        VulkanDeviceLimits limits = vk.deviceLimits();
        if (limits == null || limits.timestampValidBits <= 0 || limits.timestampPeriod <= 0f) {
            LOGGER.info("[Vulkan] Task GPU profiler disabled: device has no timestamp support");
            return null;
        }

        int capacity = MAX_TASKS;
        while (capacity >= MIN_TASKS) {
            long pool = createQueryPool(vk, slots, capacity);
            if (pool != 0L) {
                LOGGER.info("[Vulkan] Task GPU profiler ready (tasks=" + capacity
                        + ", slots=" + slots + ", queries=" + (slots * capacity * 2)
                        + ", period=" + limits.timestampPeriod + " ns)");
                return new GpuTaskProfiler(vk.device(), pool, slots, capacity, limits.timestampPeriod);
            }
            capacity /= 2;
        }
        LOGGER.warning("[Vulkan] Task GPU profiler disabled: vkCreateQueryPool failed for every capacity");
        return null;
    }

    private static long createQueryPool(VkContext vk, int slots, int capacity) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkQueryPoolCreateInfo ci = VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP)
                    .queryCount(slots * capacity * 2);
            LongBuffer pPool = stack.mallocLong(1);
            int err = vkCreateQueryPool(vk.device(), ci, null, pPool);
            if (err != VK_SUCCESS) {
                return 0L;
            }
            return pPool.get(0);
        }
    }

    /** 可同时跟踪的 task 数（id 的有效范围是 {@code [0, capacity)}）。 */
    public int capacity() {
        return capacity;
    }

    /**
     * 帧开始：清空本 slot 的 query 区间与“已使用”标记。
     *
     * <p>必须记录在时间戳写入之前，且该 slot 上一帧的命令缓冲已经执行完毕
     * （{@code vulkan} 的 fence 等待由 {@code VulkanFrameDriver} 保证）。</p>
     */
    public void beginFrame(VkCommandBuffer cmd, int slot) {
        int s = slotIndex(slot);
        vkCmdResetQueryPool(cmd, queryPool, s * capacity * 2, capacity * 2);
        int from = s * capacity;
        for (int i = 0; i < capacity; i++) {
            slotUsed[from + i] = false;
        }
    }

    /**
     * 登记本帧被 profiler 声明过的 task（含没有任何 draw 的步骤）。
     *
     * <p>这些 id 在 {@link #collect(int)} 里会得到一个 0 值结果，jME 的
     * {@code DetailedProfiler} 才会把 id 还回池子；否则 id 池每帧耗尽、
     * 重复分配同一批 id，多个步骤会共享同一对 query。</p>
     */
    public void declareTasks(int slot, java.util.BitSet declared) {
        if (declared == null) {
            return;
        }
        int s = slotIndex(slot);
        int base = s * capacity;
        for (int taskId = declared.nextSetBit(0);
                taskId >= 0 && taskId < capacity;
                taskId = declared.nextSetBit(taskId + 1)) {
            slotUsed[base + taskId] = true;
        }
    }

    /** 在命令缓冲当前位置写入该 task 的开始时间戳。 */
    public void writeBegin(VkCommandBuffer cmd, int slot, int taskId) {
        int s = slotIndex(slot);
        if (taskId < 0 || taskId >= capacity) {
            return;
        }
        slotUsed[s * capacity + taskId] = true;
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queryPool, queryIndex(s, taskId, 0));
    }

    /** 在命令缓冲当前位置写入该 task 的结束时间戳。 */
    public void writeEnd(VkCommandBuffer cmd, int slot, int taskId) {
        int s = slotIndex(slot);
        if (taskId < 0 || taskId >= capacity) {
            return;
        }
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queryPool, queryIndex(s, taskId, 1));
    }

    /**
     * 采集某个 slot 的上一帧结果（调用方已等待该 slot 的 fence）。
     *
     * <p>按 task 成对读取：只要某个 task 的 query 没写全，整段批量读取都会返回
     * {@code VK_NOT_READY}，所以不能一次性读整个区间。</p>
     */
    public void collect(int slot) {
        int s = slotIndex(slot);
        int base = s * capacity;
        for (int taskId = 0; taskId < capacity; taskId++) {
            lastValid[taskId] = false;
            if (!slotUsed[base + taskId]) {
                continue;
            }
            // 声明过但（可能）没有 draw 的 task：默认 0，并标记为“有结果”，
            // 这样 jME 的 id 池才能回收它。
            lastNanos[taskId] = 0L;
            lastValid[taskId] = true;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer data = stack.mallocLong(2);
                int err = vkGetQueryPoolResults(device, queryPool, queryIndex(s, taskId, 0), 2,
                        data, 8L, VK_QUERY_RESULT_64_BIT);
                if (err != VK_SUCCESS) {
                    continue;
                }
                long delta = data.get(1) - data.get(0);
                if (delta <= 0L) {
                    continue;
                }
                lastNanos[taskId] = (long) (delta * timestampPeriod);
            }
        }
    }

    /** 最近一次采集到的该 task GPU 纳秒数；无有效样本时返回 0。 */
    public long lastNanos(int taskId) {
        if (taskId < 0 || taskId >= capacity || !lastValid[taskId]) {
            return 0L;
        }
        return lastNanos[taskId];
    }

    /** 该 task 是否有有效的最近样本。 */
    public boolean hasResult(int taskId) {
        return taskId >= 0 && taskId < capacity && lastValid[taskId];
    }

    public void destroy() {
        if (queryPool != 0L) {
            vkDestroyQueryPool(device, queryPool, null);
        }
    }

    private int slotIndex(int slot) {
        return Math.floorMod(slot, slots);
    }

    private int queryIndex(int slot, int taskId, int half) {
        return (slot * capacity + taskId) * 2 + half;
    }
}
