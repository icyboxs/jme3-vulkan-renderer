package com.jme3.renderer.vulkan.window;

import com.jme3.input.JoyInput;
import com.jme3.input.KeyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.TouchInput;
import com.jme3.input.lwjgl.SdlEventListener;
import com.jme3.input.lwjgl.SdlJoystickInput;
import com.jme3.input.lwjgl.SdlKeyInput;
import com.jme3.input.lwjgl.SdlMouseInput;
import com.jme3.math.Vector2f;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.vulkan.VKRenderer;
import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.binding.DefaultDescriptorSetBinder;
import com.jme3.renderer.vulkan.binding.FrameSetCache;
import com.jme3.renderer.vulkan.binding.ObjectHighBindingProvider;
import com.jme3.renderer.vulkan.cmd.DrawCmdBuilder;
import com.jme3.renderer.vulkan.util.FrameLimiter;
import com.jme3.system.AppSettings;
import com.jme3.system.DisplayScaleUtils;
import com.jme3.system.Displays;
import com.jme3.system.JmeContext;
import com.jme3.system.lwjgl.LwjglWindow;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.FunctionProvider;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.vulkan.VK;

import java.nio.IntBuffer;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLHints.*;
import static org.lwjgl.sdl.SDLInit.*;
import static org.lwjgl.sdl.SDLVideo.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * SDL3 + Vulkan window context.
 *
 * <p>This context extends jME3's {@link LwjglWindow} only to reuse its thread
 * lifecycle, input plumbing and {@code SystemListener} integration. All window
 * accessors are overridden so that the native window handle is owned by this
 * class instead of the private GL window field of {@link LwjglWindow}.</p>
 */
public class VulkanContext extends LwjglWindow implements WindowHost {

    private static final Logger LOGGER = Logger.getLogger(VulkanContext.class.getName());

    private static final int SDL_WINDOW_SUBSYSTEM_FLAGS = SDL_INIT_VIDEO | SDL_INIT_EVENTS;

    private VulkanRuntime runtime;
    private VKRenderer renderer;

    private long sdlWindow = NULL;
    private long display = 0L;

    private int windowWidth = 1;
    private int windowHeight = 1;
    private int framebufferWidth = 1;
    private int framebufferHeight = 1;
    private int logicalWidth = 1;
    private int logicalHeight = 1;
    private float displayScale = 1f;

    private int oldWindowWidth;
    private int oldWindowHeight;
    private int oldFramebufferWidth;
    private int oldFramebufferHeight;
    private int oldLogicalWidth;
    private int oldLogicalHeight;
    private float oldDisplayScale = 1f;

    public VulkanContext() {
        super(JmeContext.Type.Display);
    }

    @Override
    protected String getCurrentVideoDriver() {
        return "SDL " + SDL_GetCurrentVideoDriver();
    }

    @Override
    public void setTitle(final String title) {
        if (sdlWindow != NULL) {
            SDL_SetWindowTitle(sdlWindow, title);
        }
    }

    @Override
    public long getWindowHandle() {
        return sdlWindow;
    }

    @Override
    public int getWindowId() {
        return sdlWindow == NULL ? 0 : SDL_GetWindowID(sdlWindow);
    }

    @Override
    public int getFramebufferWidth() {
        return framebufferWidth;
    }

    @Override
    public int getFramebufferHeight() {
        return framebufferHeight;
    }

    @Override
    public boolean isRenderable() {
        return sdlWindow != NULL;
    }

    @Override
    public Vector2f getMouseInputScale(Vector2f store) {
        if (store == null) {
            store = new Vector2f();
        }
        float mode = settings.getDisplayScaleMode();
        if (DisplayScaleUtils.isDpiAwareMode(mode)) {
            return store.set((float) logicalWidth / Math.max(windowWidth, 1),
                    (float) logicalHeight / Math.max(windowHeight, 1));
        }
        return store.set((float) framebufferWidth / Math.max(windowWidth, 1),
                (float) framebufferHeight / Math.max(windowHeight, 1));
    }

    @Override
    public int getWindowXPosition() {
        return getWindowPosition(true);
    }

    @Override
    public int getWindowYPosition() {
        return getWindowPosition(false);
    }

    private int getWindowPosition(boolean xAxis) {
        if (sdlWindow == NULL) {
            return 0;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x = stack.mallocInt(1);
            IntBuffer y = stack.mallocInt(1);
            SDL_GetWindowPosition(sdlWindow, x, y);
            return xAxis ? x.get(0) : y.get(0);
        }
    }

    @Override
    protected void createContext(final AppSettings settings) {
        // Must run before SDL creates (and therefore loads Vulkan for) the window.
        configureSdlVulkanLoader();

        if (!SDL_InitSubSystem(SDL_WINDOW_SUBSYSTEM_FLAGS)) {
            throw new IllegalStateException("Unable to initialize SDL video subsystem: " + SDL_GetError());
        }
        LOGGER.log(Level.FINE, "SDL video driver: {0}", SDL_GetCurrentVideoDriver());

        SDL_SetHint(SDL_HINT_QUIT_ON_LAST_WINDOW_CLOSE, "0");

        display = settings.isFullscreen() ? resolveDisplay(settings.getDisplay()) : SDL_GetPrimaryDisplay();
        SDL_DisplayMode videoMode = SDL_GetCurrentDisplayMode((int) display);

        int requestWidth = settings.getWindowWidth();
        int requestHeight = settings.getWindowHeight();
        if (requestWidth <= 0 || requestHeight <= 0) {
            if (videoMode != null) {
                requestWidth = videoMode.w();
                requestHeight = videoMode.h();
            } else {
                requestWidth = 1280;
                requestHeight = 720;
            }
        }

        int requestX;
        int requestY;
        if (settings.isFullscreen()) {
            int[] displayOrigin = getDisplayOrigin();
            requestX = displayOrigin[0];
            requestY = displayOrigin[1];
        } else if (settings.getCenterWindow()) {
            requestX = SDL_WINDOWPOS_CENTERED_DISPLAY((int) display);
            requestY = SDL_WINDOWPOS_CENTERED_DISPLAY((int) display);
        } else {
            requestX = settings.getWindowXPosition();
            requestY = settings.getWindowYPosition();
        }

        long windowFlags = SDL_WINDOW_VULKAN | SDL_WINDOW_HIDDEN;
        if (settings.isResizable()) {
            windowFlags |= SDL_WINDOW_RESIZABLE;
        }
        if (DisplayScaleUtils.requestsHighDensityFramebuffer(settings.getDisplayScaleMode())) {
            windowFlags |= SDL_WINDOW_HIGH_PIXEL_DENSITY;
        }

        sdlWindow = SDL_CreateWindow(settings.getTitle(), requestWidth, requestHeight, windowFlags);
        if (sdlWindow == NULL) {
            throw new RuntimeException(describeWindowCreationFailure());
        }

        SDL_SetWindowPosition(sdlWindow, requestX, requestY);
        applyFullscreenMode(settings, requestWidth, requestHeight);
        updateSizesInternal(false);

        if (keyInput == null) {
            keyInput = new SdlKeyInput(this);
        }
        if (mouseInput == null) {
            mouseInput = new SdlMouseInput(this);
        }
        if (joyInput == null) {
            joyInput = new SdlJoystickInput(settings);
        }

        runtime = new VulkanRuntime(settings);
        if (renderer == null) {
            DrawCmdBuilder drawCmdBuilder = new DrawCmdBuilder(runtime);
            DefaultDescriptorSetBinder binder = new DefaultDescriptorSetBinder(
                    runtime,
                    new FrameSetCache(),
                    new ObjectHighBindingProvider(runtime)
            );
            renderer = new VKRenderer(runtime, drawCmdBuilder, binder);
        } else {
            // 上下文重启：复用同一个 Renderer 实例，只换绑到新 runtime。
            // jME 的 RenderManager / 字体上传回调长期持有首次抓取的 Renderer，
            // 换成新对象会让它们继续调用已 cleanup 的旧 runtime。
            renderer.rebind(runtime);
        }

        try {
            runtime.init(sdlWindow);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to initialize Vulkan runtime (requested device: "
                    + VulkanRuntimeOptions.requestedDevice() + ")", e);
            throw new RuntimeException("Failed to initialize Vulkan runtime", e);
        }
        renderer.initialize();

        showWindow();
    }

    /**
     * macOS: SDL searches for MoltenVK on its own dyld-based candidate list
     * ({@code vulkan.framework/vulkan}, {@code libvulkan.1.dylib},
     * {@code MoltenVK.framework/MoltenVK}, {@code libMoltenVK.dylib}), while the
     * {@code lwjgl-vulkan-natives-macos} artifact unpacks {@code libMoltenVK.dylib}
     * into a per-user temp directory. The two never see each other, so
     * {@code SDL_CreateWindow(..., SDL_WINDOW_VULKAN)} fails with the misleading
     * "Failed to load Vulkan Portability library".
     *
     * <p>Handing SDL the exact shared library LWJGL already resolved
     * ({@code SDL_HINT_VULKAN_LIBRARY}) closes that gap. On Windows/Linux the same
     * call only forwards the system loader ({@code vulkan-1.dll} /
     * {@code libvulkan.so.1}), which is what SDL would have opened anyway.</p>
     *
     * <p>An explicit {@code SDL_VULKAN_LIBRARY} environment variable or the
     * {@code -Djme3.vulkan.vulkanLibrary=<path>} property always wins. A failed
     * LWJGL lookup is only logged: SDL's own search may still succeed, and the
     * original SDL error must not be replaced by an {@link UnsatisfiedLinkError}.</p>
     */
    private static void configureSdlVulkanLoader() {
        String override = VulkanRuntimeOptions.vulkanLibraryPath();
        if (override == null) {
            String configured = SDL_GetHint(SDL_HINT_VULKAN_LIBRARY);
            if (configured != null && !configured.isEmpty()) {
                LOGGER.log(Level.FINE, "Keeping SDL_HINT_VULKAN_LIBRARY = {0}", configured);
                return;
            }
        }

        String path = override;
        if (path == null) {
            try {
                FunctionProvider provider = VK.getFunctionProvider();
                if (provider instanceof SharedLibrary) {
                    path = ((SharedLibrary) provider).getPath();
                }
            } catch (LinkageError e) {
                LOGGER.log(Level.WARNING,
                        "Could not resolve the Vulkan loader through LWJGL; SDL will use its own search path", e);
                return;
            }
        }
        if (path == null || path.isEmpty()) {
            return;
        }
        if (SDL_SetHint(SDL_HINT_VULKAN_LIBRARY, path)) {
            LOGGER.log(Level.FINE, "SDL_HINT_VULKAN_LIBRARY = {0}", path);
        } else {
            LOGGER.log(Level.WARNING, "SDL rejected SDL_HINT_VULKAN_LIBRARY = {0}", path);
        }
    }

    /**
     * Builds the failure text for {@link #createContext(AppSettings)}.
     *
     * <p>The raw SDL error is not actionable on its own: when no desktop session is
     * available SDL silently falls back to its {@code offscreen} driver, whose Vulkan
     * lookup reports "Failed to load Vulkan Portability library" (macOS wording) on
     * every platform. The video driver name makes that fallback obvious.</p>
     */
    private static String describeWindowCreationFailure() {
        String error = SDL_GetError();
        String driver = SDL_GetCurrentVideoDriver();
        String loaderHint = SDL_GetHint(SDL_HINT_VULKAN_LIBRARY);
        StringBuilder message = new StringBuilder("Failed to create SDL Vulkan window: ")
                .append(error)
                .append(" [SDL video driver: ").append(driver)
                .append("; available: ").append(describeVideoDrivers())
                .append("; SDL_HINT_VULKAN_LIBRARY: ").append(loaderHint)
                .append(']');
        if (isHeadlessVideoDriver(driver)) {
            message.append(". SDL fell back to the headless '").append(driver)
                    .append("' driver, so no window or Vulkan surface can be created: run from an")
                    .append(" interactive desktop session (not a service / session 0 / a disconnected")
                    .append(" remote session) and make sure SDL_VIDEO_DRIVER is not set to 'offscreen'")
                    .append(" or 'dummy'.");
        }
        return message.toString();
    }

    private static String describeVideoDrivers() {
        int count = SDL_GetNumVideoDrivers();
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                names.append(", ");
            }
            names.append(SDL_GetVideoDriver(i));
        }
        return names.length() == 0 ? "<none>" : names.toString();
    }

    private static boolean isHeadlessVideoDriver(String driver) {
        if (driver == null) {
            return false;
        }
        String normalized = driver.toLowerCase(Locale.ROOT);
        return normalized.startsWith("offscreen") || normalized.startsWith("dummy");
    }

    @Override
    protected void initContextFirstTime() {
        if (renderer != null) {
            renderer.initialize();
            // jME 的伽马开关（AppSettings.gammaCorrection，默认 true）是唯一真相：
            //   - linearizeSrgbImages=true → 贴图用 _SRGB 格式，采样时解码成线性；
            //   - mainFbSrgb=true          → swapchain / 主 pass 用 _SRGB 格式，写屏时编码。
            // GL 在 LWJGL3 里把主 framebuffer 设成线性（setMainFrameBufferSrgb(false)），
            // 再靠 LwjglWindow 的 Blit.j3md（linearToSrgb）补最后这次编码；本后端没有
            // 那条 blit 路径，所以直接让主 framebuffer 本身是 sRGB，由硬件完成编码。
            // 不做这一步的话，屏幕上显示的是未编码的线性值，画面会明显偏暗。
            boolean gammaCorrection = settings.isGammaCorrection();
            renderer.setLinearizeSrgbImages(gammaCorrection);
            renderer.setMainFrameBufferSrgb(gammaCorrection);
        }

        if (keyInput != null && !keyInput.isInitialized()) {
            keyInput.initialize();
        }
        if (mouseInput != null && !mouseInput.isInitialized()) {
            mouseInput.initialize();
        }
        if (joyInput != null && !joyInput.isInitialized()) {
            joyInput.initialize();
        }

        renderable.set(true);
    }

    @Override
    protected void destroyContext() {
        // 先等 GPU 空闲，再做 renderer/runtime 资源销毁：避免在 GPU 仍在执行上一帧时
        // 释放 descriptor/纹理等对象（部分驱动会因此进入设备重置）。
        try {
            if (runtime != null) {
                runtime.waitIdle();
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "vkDeviceWaitIdle before Vulkan teardown failed", e);
        }

        try {
            if (renderer != null) {
                renderer.cleanup();
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to clean up Vulkan renderer", e);
        } finally {
            renderer = null;
        }

        try {
            if (runtime != null) {
                runtime.cleanup();
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to clean up Vulkan runtime", e);
        } finally {
            runtime = null;
        }

        if (sdlWindow != NULL) {
            SDL_DestroyWindow(sdlWindow);
            sdlWindow = NULL;
        }
        renderable.set(false);
    }

    @Override
    protected void runLoop() {
        if (needRestart.getAndSet(false)) {
            restartContext();
        }

        if (!created.get()) {
            throw new IllegalStateException();
        }

        pollSdlEvents(true);
        if (needClose.get()) {
            return;
        }

        if (listener != null) {
            listener.update();
        }

        if (runtime != null) {
            runtime.renderFrame(timer.getTimePerFrame(), renderer, null);
        }
        if (renderer != null) {
            renderer.postFrame();
        }

        int targetFramerate = settings.getFrameRate();
        if (targetFramerate <= 0 && !autoFlush) {
            targetFramerate = 20;
        }
        if (targetFramerate > 0) {
            FrameLimiter.sync(targetFramerate);
        }

        pollSdlEvents(true);
    }

    @Override
    protected void restartContext() {
        LOGGER.fine("Restarting Vulkan context");

        // jME 只在 Application.initialize() 里抓取一次 context.getRenderer()，
        // RenderManager 与应用的字体上传回调之后一直引用该对象；OpenGL 后端重启
        // 复用同一个 GLRenderer，Vulkan 必须保持同样的 Renderer 身份，否则渲染会
        // 打到已 cleanup 的旧 runtime（meshManager == null）。
        VKRenderer recycled = renderer;
        destroyContext();
        renderer = recycled;

        // 驱动在 TDR/设备重置后需要一点时间恢复；重启失败时退避重试一次，
        // 避免一次驱动抖动就关掉整个应用（设置已经落盘，重试成功即可继续）。
        Exception lastFailure = null;
        final int attempts = 2;
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                createContext(settings);
                initContextFirstTime();
                updateSizes();
                if (keyInput instanceof SdlKeyInput && keyInput.isInitialized()) {
                    ((SdlKeyInput) keyInput).resetContext();
                }
                if (mouseInput instanceof SdlMouseInput && mouseInput.isInitialized()) {
                    ((SdlMouseInput) mouseInput).resetContext();
                }
                if (attempt > 0) {
                    LOGGER.info("Vulkan context restart succeeded on attempt " + (attempt + 1));
                }
                return;
            } catch (Exception e) {
                lastFailure = e;
                LOGGER.log(Level.WARNING, "Vulkan context restart attempt "
                        + (attempt + 1) + "/" + attempts + " failed", e);

                // 清掉半初始化的 window/runtime，给下一次尝试一个干净状态。
                try {
                    destroyContext();
                } catch (Exception cleanupFailure) {
                    LOGGER.log(Level.WARNING, "Failed to clean up partial Vulkan context", cleanupFailure);
                }
                renderer = recycled;

                if (attempt + 1 < attempts) {
                    try {
                        Thread.sleep(300L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        renderable.set(false);
        needClose.set(true);
        if (listener != null) {
            listener.handleError("Failed to restart Vulkan context", lastFailure);
        }
    }

    private void pollSdlEvents(boolean dispatchToInputs) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Event event = SDL_Event.malloc(stack);
            while (SDL_PollEvent(event)) {
                handleWindowEvent(event);
                if (dispatchToInputs) {
                    dispatchSdlEvent(event);
                }
            }
        }
    }

    private void handleWindowEvent(SDL_Event event) {
        int type = event.type();
        if (type == SDL_EVENT_QUIT) {
            listener.requestClose(false);
            return;
        }

        if (type < SDL_EVENT_WINDOW_FIRST || type > SDL_EVENT_WINDOW_LAST) {
            return;
        }
        if (event.window().windowID() != getWindowId()) {
            return;
        }

        switch (type) {
            case SDL_EVENT_WINDOW_FOCUS_GAINED:
                if (created.get() && !wasActive) {
                    listener.gainFocus();
                    if (timer != null) {
                        timer.reset();
                    }
                    wasActive = true;
                }
                break;
            case SDL_EVENT_WINDOW_FOCUS_LOST:
                if (created.get() && wasActive) {
                    listener.loseFocus();
                    wasActive = false;
                }
                break;
            case SDL_EVENT_WINDOW_CLOSE_REQUESTED:
            case SDL_EVENT_WINDOW_DESTROYED:
                listener.requestClose(false);
                break;
            case SDL_EVENT_WINDOW_RESIZED:
            case SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED:
            case SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED:
                updateSizes();
                break;
            default:
                break;
        }
    }

    private void dispatchSdlEvent(SDL_Event event) {
        if (keyInput instanceof SdlEventListener) {
            ((SdlEventListener) keyInput).onSDLEvent(event);
        }
        if (mouseInput instanceof SdlEventListener) {
            ((SdlEventListener) mouseInput).onSDLEvent(event);
        }
        if (joyInput instanceof SdlEventListener) {
            ((SdlEventListener) joyInput).onSDLEvent(event);
        }
    }

    @Override
    protected void updateSizes() {
        updateSizesInternal(true);
    }

    /**
     * 窗口化模式下的软尺寸调整：只改变 SDL 窗口尺寸，由 resize 回调重建 swapchain，
     * <b>不</b>销毁 Vulkan 设备。必须在渲染线程调用。
     *
     * <p>设置页修改分辨率时应优先走这条路径；只有全屏/独占/MSAA/VSync/显卡等真正
     * 需要重建设备的配置才使用 {@link #restartContext()}。</p>
     *
     * @param width  新的窗口宽度（逻辑像素）
     * @param height 新的窗口高度（逻辑像素）
     */
    public void resizeWindow(int width, int height) {
        if (sdlWindow == NULL || width <= 0 || height <= 0) {
            return;
        }
        if (!SDL_SetWindowSize(sdlWindow, width, height)) {
            LOGGER.warning("SDL_SetWindowSize(" + width + "x" + height + ") failed: " + SDL_GetError());
            return;
        }
        settings.setWindowSize(width, height);
        updateSizes();
    }

    private void updateSizesInternal(boolean notifyListener) {
        if (sdlWindow == NULL) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer winW = stack.mallocInt(1);
            IntBuffer winH = stack.mallocInt(1);
            if (!SDL_GetWindowSize(sdlWindow, winW, winH)) {
                return;
            }

            windowWidth = Math.max(winW.get(0), 16);
            windowHeight = Math.max(winH.get(0), 16);
            if (settings.getWindowWidth() != windowWidth || settings.getWindowHeight() != windowHeight) {
                settings.setWindowSize(windowWidth, windowHeight);
            }

            IntBuffer fbW = stack.mallocInt(1);
            IntBuffer fbH = stack.mallocInt(1);
            if (!SDL_GetWindowSizeInPixels(sdlWindow, fbW, fbH)) {
                return;
            }

            framebufferWidth = Math.max(fbW.get(0), 16);
            framebufferHeight = Math.max(fbH.get(0), 16);
            updateScaleState();

            float mode = settings.getDisplayScaleMode();
            int[] logicalSize = DisplayScaleUtils.resolveLogicalSize(mode, windowWidth, windowHeight,
                    framebufferWidth, framebufferHeight, displayScale, displayScale);
            logicalWidth = logicalSize[0];
            logicalHeight = logicalSize[1];
        }

        settings.setResolution(logicalWidth, logicalHeight);

        if (!notifyListener || listener == null) {
            return;
        }

        boolean sizeChanged = windowWidth != oldWindowWidth || windowHeight != oldWindowHeight
                || framebufferWidth != oldFramebufferWidth || framebufferHeight != oldFramebufferHeight
                || logicalWidth != oldLogicalWidth || logicalHeight != oldLogicalHeight;
        boolean scaleChanged = Float.compare(displayScale, oldDisplayScale) != 0;

        if (sizeChanged || scaleChanged) {
            if (runtime != null && created.get()) {
                runtime.requestResize(framebufferWidth, framebufferHeight);
            }
            listener.reshape(logicalWidth, logicalHeight, framebufferWidth, framebufferHeight);
            if (scaleChanged) {
                listener.rescale(displayScale, displayScale);
            }
            oldWindowWidth = windowWidth;
            oldWindowHeight = windowHeight;
            oldFramebufferWidth = framebufferWidth;
            oldFramebufferHeight = framebufferHeight;
            oldLogicalWidth = logicalWidth;
            oldLogicalHeight = logicalHeight;
            oldDisplayScale = displayScale;
        }
    }

    private void updateScaleState() {
        float density = DisplayScaleUtils.sanitizeScale(SDL_GetWindowPixelDensity(sdlWindow));
        float scale = SDL_GetWindowDisplayScale(sdlWindow);
        if (!Float.isFinite(scale) || scale <= 0f) {
            scale = density;
        }
        displayScale = DisplayScaleUtils.sanitizeScale(scale);
    }

    @Override
    protected void showWindow() {
        if (sdlWindow != NULL) {
            SDL_ShowWindow(sdlWindow);
        }
    }

    @Override
    protected void setWindowIcon(final AppSettings settings) {
        // Optional; icons are not required for the Vulkan backend.
    }

    private void applyFullscreenMode(AppSettings settings, int width, int height) {
        if (!settings.isFullscreen()) {
            return;
        }

        if (AppSettings.FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(settings.getFullscreenMode())) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_DisplayMode fullscreenMode = SDL_DisplayMode.malloc(stack);
                float refreshRate = settings.getFrequency() > 0 ? settings.getFrequency() : 0f;
                boolean includeHighDensityModes = DisplayScaleUtils.requestsHighDensityFramebuffer(
                        settings.getDisplayScaleMode());
                if (!SDL_GetClosestFullscreenDisplayMode((int) display, width, height, refreshRate,
                        includeHighDensityModes, fullscreenMode)) {
                    throw new RuntimeException("Unable to find an SDL exclusive fullscreen mode for "
                            + width + "x" + height + "@" + refreshRate + "Hz: " + SDL_GetError());
                }
                if (!SDL_SetWindowFullscreenMode(sdlWindow, fullscreenMode)) {
                    throw new RuntimeException("Unable to set SDL exclusive fullscreen mode "
                            + fullscreenMode.w() + "x" + fullscreenMode.h() + "@"
                            + fullscreenMode.refresh_rate() + "Hz: " + SDL_GetError());
                }
            }
        } else if (!SDL_SetWindowFullscreenMode(sdlWindow, null)) {
            throw new RuntimeException("Unable to set SDL borderless fullscreen mode: " + SDL_GetError());
        }

        if (!SDL_SetWindowFullscreen(sdlWindow, true)) {
            throw new RuntimeException("Unable to enter SDL fullscreen mode: " + SDL_GetError());
        }
    }

    private int[] getDisplayOrigin() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Rect bounds = SDL_Rect.malloc(stack);
            if (SDL_GetDisplayBounds((int) display, bounds)) {
                return new int[] { bounds.x(), bounds.y() };
            }
        }
        return new int[] {
                SDL_WINDOWPOS_UNDEFINED_DISPLAY((int) display),
                SDL_WINDOWPOS_UNDEFINED_DISPLAY((int) display)
        };
    }

    private long resolveDisplay(int pos) {
        Displays displays = getDisplays();
        if (pos >= 0 && pos < displays.size()) {
            return displays.get(pos).getDisplay();
        }
        return SDL_GetPrimaryDisplay();
    }

    /**
     * @return the Vulkan runtime driving this context, or {@code null} before creation
     */
    public VulkanRuntime getRuntime() {
        return runtime;
    }

    @Override
    public Renderer getRenderer() {
        return renderer;
    }

    @Override
    public MouseInput getMouseInput() {
        return mouseInput;
    }

    @Override
    public KeyInput getKeyInput() {
        return keyInput;
    }

    @Override
    public JoyInput getJoyInput() {
        return joyInput;
    }

    @Override
    public TouchInput getTouchInput() {
        return null;
    }
}
