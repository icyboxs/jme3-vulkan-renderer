package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.binding.DefaultDescriptorSetBinder;
import com.jme3.renderer.vulkan.cmd.DrawCmdBuilder;
import com.jme3.system.AppSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link VKRenderer#rebind(VulkanRuntime)} 回归测试（无需 GPU）。
 *
 * <p>上下文重启时后端必须复用同一个 {@code VKRenderer} 对象、只换绑 runtime：
 * jME 的 {@code RenderManager} 长期持有首次抓取的 Renderer，换实例会让渲染打到
 * 已 cleanup 的旧 runtime（{@code meshManager == null}）。这里验证换绑本身不依赖
 * runtime 已初始化，且拒绝 null。</p>
 */
class VKRendererRebindTest {

    @Test
    void rebindSwapsRuntimeWithoutInitializingIt() {
        VulkanRuntime first = new VulkanRuntime(new AppSettings(true));
        VulkanRuntime second = new VulkanRuntime(new AppSettings(true));
        VKRenderer renderer = new VKRenderer(first, new DrawCmdBuilder(first),
                new DefaultDescriptorSetBinder(first));

        assertSame(first, renderer.getRuntime());
        renderer.rebind(second);
        assertSame(second, renderer.getRuntime());
    }

    @Test
    void rebindRejectsNullRuntime() {
        VulkanRuntime runtime = new VulkanRuntime(new AppSettings(true));
        VKRenderer renderer = new VKRenderer(runtime, new DrawCmdBuilder(runtime),
                new DefaultDescriptorSetBinder(runtime));

        assertThrows(IllegalArgumentException.class, () -> renderer.rebind(null));
        assertSame(runtime, renderer.getRuntime());
    }
}
