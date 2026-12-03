package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.cmd.ComputeCmd;
import com.jme3.renderer.vulkan.cmd.CopyCmd;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.render.DrawQueue;
import com.jme3.renderer.vulkan.resource.manager.VulkanDeferredReleaseQueue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C1（phase1 §3.5）：静默失败计数器的 CPU 回归测试。
 *
 * <p>只测计数语义，不触碰任何 Vulkan 句柄。静态计数器是进程累计的，
 * 且 Gradle 可能并行跑测试类，所以全部断言用「前后差值」，禁止断言绝对值。</p>
 */
class DropCountersTest {

    @Test
    void enqueueRejectsAndCountsWhenDrawQueueFull() {
        long before = DrawQueue.drawsDropped();
        DrawQueue queue = new DrawQueue();
        DrawCmd dc = DrawCmd.acquire();

        // 用同一个合法 DrawCmd 灌满队列（enqueue 只写两个 int 字段，不要求内容完整）。
        // 注意：结束时不调 queue.clear()——clear 会把同一实例 recycle 20 万次，
        // 把重复引用灌进 DrawCmd 静态池，污染同 JVM 的其它测试。队列随测试方法一起丢弃。
        int filled = 0;
        while (!queue.isFull()) {
            queue.enqueue(dc);
            filled++;
        }
        assertEquals(200_000, filled, "MAX_QUEUED_DRAWS 若变了，同步更新此测试");
        assertEquals(0, DrawQueue.drawsDropped() - before, "填满的过程不应产生丢弃");

        queue.enqueue(dc);
        assertEquals(1, DrawQueue.drawsDropped() - before);

        // compute 与 draw 共享同一上限，拒绝时同样计数。
        ComputeCmd cc = ComputeCmd.acquire();
        queue.enqueueCompute(cc);
        assertEquals(2, DrawQueue.drawsDropped() - before);

        // null 入队不是「上限拒绝」，不计数。
        queue.enqueue(null);
        queue.enqueueCompute(null);
        assertEquals(2, DrawQueue.drawsDropped() - before);
        assertTrue(queue.isFull());

        dc.recycle();
        cc.recycle();
    }

    @Test
    void enqueueCopyRejectsSixtyFifthAndCounts() {
        long before = DrawQueue.copiesDropped();
        DrawQueue queue = new DrawQueue();
        CopyCmd first = CopyCmd.acquire();

        for (int i = 0; i < 64; i++) {
            queue.enqueueCopy(first);
        }
        assertEquals(64, queue.getCopyCommands().size());
        assertEquals(0, DrawQueue.copiesDropped() - before, "恰好到达上限时不丢弃");

        queue.enqueueCopy(first);
        assertEquals(1, DrawQueue.copiesDropped() - before);
        assertEquals(64, queue.getCopyCommands().size(), "被拒绝的 copy 不得入队");

        queue.enqueueCopy(null);
        assertEquals(1, DrawQueue.copiesDropped() - before, "null 不是上限拒绝");

        // 不调 clear()（同上个测试的理由：避免同一实例被批量 recycle 污染对象池）。
        first.recycle();
    }

    @Test
    void noteDrawDropCountsEarlyReturns() {
        // VKRenderer 的 isFull() 早退走这个入口（phase1 §3.3 的补计点）。
        long before = DrawQueue.drawsDropped();
        DrawQueue.noteDrawDrop();
        DrawQueue.noteDrawDrop();
        assertEquals(2, DrawQueue.drawsDropped() - before);
    }

    @Test
    void deferredReleaseFailuresAreCountedButSuccessesAreNot() {
        long before = VulkanDeferredReleaseQueue.failureCount();
        VulkanDeferredReleaseQueue rq = new VulkanDeferredReleaseQueue();

        rq.enqueue(0, () -> {
            throw new IllegalStateException("boom (intentional, DropCountersTest)");
        });
        rq.enqueue(1, () -> { /* 正常任务，不应计数 */ });
        rq.flushAll();

        assertEquals(before + 1, VulkanDeferredReleaseQueue.failureCount(),
                "抛异常的销毁任务必须计入 failureCount，正常任务不得计入");

        // flushForFrame 路径同样计数（只清对应 slot）。
        rq.enqueue(2, () -> {
            throw new IllegalStateException("boom2 (intentional, DropCountersTest)");
        });
        rq.flushForFrame(2);
        assertEquals(before + 2, VulkanDeferredReleaseQueue.failureCount());
        assertTrue(VulkanDeferredReleaseQueue.failureCount() >= 2);
    }
}
