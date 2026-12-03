package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.render.VulkanFrameDriver;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 按 frame slot 延迟执行资源销毁任务。
 * 使用 ConcurrentLinkedQueue 保证跨线程投递与消费的安全。
 */
public final class VulkanDeferredReleaseQueue {

    private static final Logger LOGGER = Logger.getLogger(VulkanDeferredReleaseQueue.class.getName());

    /**
     * 延迟销毁任务抛出的异常次数（phase1 §3.4）。
     *
     * <p>每一个失败都意味着对应的 GPU 对象（buffer/image/pipeline…）没有被销毁，
     * 即显存泄漏。以前是 {@code catch (Throwable ignored)}，完全不可见。</p>
     */
    private static final java.util.concurrent.atomic.AtomicLong FAILURE_COUNT =
            new java.util.concurrent.atomic.AtomicLong();

    /** @return 延迟销毁任务的累计失败次数（= 已泄漏的 GPU 对象下界）。 */
    public static long failureCount() {
        return FAILURE_COUNT.get();
    }

    private final ConcurrentLinkedQueue<Runnable>[] buckets;

    @SuppressWarnings("unchecked")
    public VulkanDeferredReleaseQueue() {
        int n = VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT;
        buckets = new ConcurrentLinkedQueue[n];
        for (int i = 0; i < n; i++) {
            buckets[i] = new ConcurrentLinkedQueue<>();
        }
    }

    public void enqueue(int frameIndex, Runnable r) {
        if (r == null) return;
        int idx = normalize(frameIndex);
        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [DeferredQueue] Enqueue task to frameSlot: " + idx + " on Thread: " + Thread.currentThread().getName());
        }
        buckets[idx].offer(r); 
    }

    public void flushForFrame(int frameIndex) {
        int idx = normalize(frameIndex);
        ConcurrentLinkedQueue<Runnable> queue = buckets[idx];
        
        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && !queue.isEmpty() && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [DeferredQueue] Flushing tasks for frameSlot: " + idx + "...");
        }

        Runnable r;
        // 安全出队并执行，不怕边遍历边有新任务进来
        while ((r = queue.poll()) != null) {
            try {
                r.run();
            } catch (Throwable t) {
                noteFailure(t);
            }
        }
    }

    public void flushAll() {
        for (ConcurrentLinkedQueue<Runnable> queue : buckets) {
            Runnable r;
            while ((r = queue.poll()) != null) {
                try {
                    r.run();
                } catch (Throwable t) {
                    noteFailure(t);
                }
            }
        }
    }

    /**
     * 计一次销毁失败。计数逐次累加；日志只打前 10 次的完整堆栈——device-lost 之后
     * 每帧可能有成百上千个销毁任务连环失败，全量堆栈会淹没日志（计数照常可见）。
     */
    private static void noteFailure(Throwable t) {
        long n = FAILURE_COUNT.incrementAndGet();
        if (n <= 10) {
            LOGGER.log(Level.WARNING,
                    "Vulkan deferred release task failed (GPU resource leak, failure #" + n + ")", t);
        } else if (n % 1000 == 0) {
            LOGGER.warning("Vulkan deferred release keeps failing: " + n
                    + " leaked GPU objects so far (last error: " + t + ")");
        }
    }

    private int normalize(int frameIndex) {
        int n = buckets.length;
        int x = frameIndex % n;
        return x < 0 ? x + n : x;
    }
}