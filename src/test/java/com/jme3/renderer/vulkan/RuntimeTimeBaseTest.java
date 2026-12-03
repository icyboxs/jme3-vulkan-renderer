package com.jme3.renderer.vulkan;

import com.jme3.system.AppSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code g_Time} 时间基准回归测试。
 *
 * <p>后端提供给材质的兜底时间必须从 0 开始（对齐 jME 的
 * {@code Timer.getTimeInSeconds()}）。旧实现用 {@code System.nanoTime()*1e-9}
 * 作为时间基准，返回的是「开机时长」（实测可达 2.4e5 s），float32 精度只剩
 * 0.015 s 以上；程序化着色器把它当噪声坐标时，{@code n} 与 {@code n+1} 会舍入到
 * 同一个 float，插值细节整体塌掉（画面变淡、星点变钝，且随开机时长漂移）。</p>
 */
class RuntimeTimeBaseTest {

    @Test
    void elapsedSecondsStartsNearZero() {
        VulkanRuntime runtime = new VulkanRuntime(new AppSettings(true));
        float elapsed = runtime.getElapsedSeconds();
        assertTrue(elapsed >= 0f, "elapsed seconds must be non-negative: " + elapsed);
        assertTrue(elapsed < 1f, "elapsed seconds must start near zero, was " + elapsed
                + " (a System.nanoTime()-based time base reports machine uptime)");
    }

    @Test
    void elapsedSecondsAdvancesInRealSeconds() throws InterruptedException {
        VulkanRuntime runtime = new VulkanRuntime(new AppSettings(true));
        float before = runtime.getElapsedSeconds();
        Thread.sleep(120L);
        float delta = runtime.getElapsedSeconds() - before;
        assertTrue(delta >= 0.05f, "elapsed seconds did not advance: delta=" + delta);
        assertTrue(delta < 2f, "elapsed seconds advanced too fast: delta=" + delta);
    }
}
