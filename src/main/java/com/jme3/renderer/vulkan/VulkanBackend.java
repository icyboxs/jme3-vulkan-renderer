package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.binding.DefaultDescriptorSetBinder;
import com.jme3.renderer.vulkan.binding.FrameSetCache;
import com.jme3.renderer.vulkan.binding.ObjectHighBindingProvider;
import com.jme3.renderer.vulkan.cmd.DrawCmdBuilder;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.system.AppSettings;

import java.io.IOException;

/**
 * Programmatic entry point for embedding the Vulkan backend in an existing
 * application or in a window created by the caller.
 */
public final class VulkanBackend {

    private VulkanBackend() {
    }

    /**
     * Creates a standalone Vulkan context. The caller owns its lifecycle.
     *
     * @param settings application settings
     * @return a new Vulkan context
     */
    public static VulkanContext createContext(AppSettings settings) {
        VulkanContext context = new VulkanContext();
        context.setSettings(settings);
        return context;
    }

    /**
     * Creates and initializes a Vulkan runtime for an existing SDL Vulkan window.
     *
     * @param settings     application settings
     * @param windowHandle native SDL window handle created with {@code SDL_WINDOW_VULKAN}
     * @return an initialized runtime
     * @throws IOException if Vulkan initialization fails
     */
    public static VulkanRuntime createRuntime(AppSettings settings, long windowHandle) throws IOException {
        VulkanRuntime runtime = new VulkanRuntime(settings);
        runtime.init(windowHandle);
        return runtime;
    }

    /**
     * Creates a renderer for the supplied runtime.
     *
     * @param runtime an initialized Vulkan runtime
     * @return a new renderer
     */
    public static VKRenderer createRenderer(VulkanRuntime runtime) {
        DrawCmdBuilder drawCmdBuilder = new DrawCmdBuilder(runtime);
        DefaultDescriptorSetBinder binder = new DefaultDescriptorSetBinder(
                runtime,
                new FrameSetCache(),
                new ObjectHighBindingProvider(runtime)
        );
        return new VKRenderer(runtime, drawCmdBuilder, binder);
    }
}
