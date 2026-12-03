package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.renderer.vulkan.window.WindowHost;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WindowHost} 是后端与 jME 窗口宿主的解耦点：
 * 它不能引用 {@code LwjglWindow}（或任何 jME 内部窗口类），
 * 否则"收口版本耦合"的目的就失效了。
 */
class WindowHostContractTest {

    @Test
    void vulkanContextImplementsWindowHost() {
        assertTrue(WindowHost.class.isAssignableFrom(VulkanContext.class),
                "VulkanContext must implement WindowHost");
        WindowHost host = new VulkanContext();
        assertFalse(host.isRenderable(), "a fresh context is not renderable yet");
        assertEquals(0L, host.getWindowHandle(), "no SDL window before start()");
    }

    @Test
    void windowHostDoesNotLeakJmeWindowTypes() throws Exception {
        for (Method m : WindowHost.class.getMethods()) {
            String returnType = m.getReturnType().getName();
            assertFalse(returnType.contains("LwjglWindow"),
                    "WindowHost." + m.getName() + " returns " + returnType);
            for (Class<?> p : m.getParameterTypes()) {
                assertFalse(p.getName().contains("LwjglWindow"),
                        "WindowHost." + m.getName() + " takes " + p.getName());
            }
        }
    }

    @Test
    void windowHostIsAnInterface() {
        assertTrue(WindowHost.class.isInterface());
        assertTrue(Modifier.isPublic(WindowHost.class.getModifiers()));
    }
}
