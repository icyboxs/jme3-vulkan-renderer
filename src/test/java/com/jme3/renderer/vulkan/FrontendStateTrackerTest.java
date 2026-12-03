package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.state.FrontendStateTracker;
import com.jme3.texture.FrameBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * CPU-only 回归测试：{@code setMainFrameBufferOverride} 的主帧缓冲重定向语义。
 */
class FrontendStateTrackerTest {

    @Test
    void mainFrameBufferOverrideRedirectsNullTarget() {
        FrontendStateTracker tracker = new FrontendStateTracker();

        tracker.setFrameBuffer(null);
        assertNull(tracker.getCurrentFb(), "no override: null means swapchain");

        FrameBuffer override = new FrameBuffer(64, 64, 1);
        tracker.setMainFrameBufferOverride(override);
        tracker.setFrameBuffer(null);
        assertSame(override, tracker.getCurrentFb(), "null must resolve to the override");

        FrameBuffer explicit = new FrameBuffer(32, 32, 1);
        tracker.setFrameBuffer(explicit);
        assertSame(explicit, tracker.getCurrentFb(), "explicit targets win over the override");

        tracker.setMainFrameBufferOverride(null);
        tracker.setFrameBuffer(null);
        assertNull(tracker.getCurrentFb(), "clearing the override restores the swapchain");
    }

    @Test
    void uniformBufferObjectIsCapturedInSnapshot() {
        FrontendStateTracker tracker = new FrontendStateTracker();
        com.jme3.shader.bufferobject.BufferObject bo =
                new com.jme3.shader.bufferobject.BufferObject();
        bo.initializeEmpty(64);
        bo.setBinding(3);

        tracker.setUniformBufferObject(3, bo);

        com.jme3.renderer.vulkan.cmd.RendererStateSnapshot snapshot = tracker.createSnapshot();
        assertSame(bo, snapshot.ubos[3]);
        assertNull(snapshot.ubos[2]);
    }
}
