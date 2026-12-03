package com.jme3.renderer.vulkan.window;

import java.nio.IntBuffer;
import java.util.function.BiConsumer;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.sdl.SDLVideo.*;
import static org.lwjgl.sdl.SDLEvents.*;
import org.lwjgl.sdl.SDL_Event;

/**
 * 此时的 SdlWindow 已不再负责物理窗口的创建与销毁。
 * 它沦为一个傀儡（Wrapper），专门为 Vulkan 渲染管线提供尺寸查询和 Surface 绑定依据。
 */
public class SdlWindow {

    private final long windowHandle;
    private final BiConsumer<Integer, Integer> resizeCallback;

    // 不再保存 width/height 状态，直接向 SDL 实时查，防止状态不同步
    // private int width; 
    // private int height;

    private SdlWindow(long windowHandle, BiConsumer<Integer, Integer> resizeCallback) {
        this.windowHandle = windowHandle;
        this.resizeCallback = resizeCallback;
    }

    public static SdlWindow create(long windowHandle, int width, int height, String title, BiConsumer<Integer, Integer> resizeCallback) {
        if (windowHandle == 0L) {
            throw new IllegalArgumentException("Window handle cannot be NULL");
        }
        
        
        return new SdlWindow(windowHandle, resizeCallback);
    }

    // 给 VkContext 提取句柄用于创建 VkSurfaceKHR
    public long getWindowHandle() {
        return windowHandle;
    }

    // 实时查询 Framebuffer 尺寸 (Vulkan 必须以像素为单位)
    public int fbWidth() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            SDL_GetWindowSizeInPixels(windowHandle, w, h);
            return w.get(0);
        }
    }

    public int fbHeight() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            SDL_GetWindowSizeInPixels(windowHandle, w, h);
            return h.get(0);
        }
    }

}