package com.jme3.renderer.vulkan.window;

import com.jme3.renderer.Renderer;
import com.jme3.renderer.vulkan.VulkanRuntime;

/**
 * 后端与"窗口宿主"之间的最小契约。
 *
 * <p>提取这个接口的目的不是增加抽象层，而是把 <b>版本耦合点收口</b>：
 * 目前 {@link VulkanContext} 继承 {@code LwjglWindow} 以复用其线程生命周期与输入管线，
 * 而 {@code LwjglWindow} 的 protected 字段（{@code listener}/{@code timer}/{@code created}/
 * {@code needClose}/{@code settings}）属于 jME 的内部实现，跨版本可能变化。</p>
 *
 * <p>因此后端其余代码（以及外部嵌入方）应只依赖本接口，而不是
 * {@code LwjglWindow} 或它的子类：</p>
 * <ul>
 *   <li>窗口原生句柄 / 像素尺寸 / 可渲染状态；</li>
 *   <li>标题设置（FPS 显示等）；</li>
 *   <li>已创建的 {@link VulkanRuntime} 与 {@link Renderer}。</li>
 * </ul>
 *
 * <p>未来把 {@code VulkanContext} 改为"自实现 {@code JmeContext}"时，只要继续实现本接口，
 * 其余后端代码无需改动。</p>
 */
public interface WindowHost {

    /**
     * @return 原生窗口句柄；SDL 后端返回 {@code SDL_Window*}（不是 HWND）
     */
    long getWindowHandle();

    /**
     * @return SDL 窗口 ID（事件路由用）
     */
    int getWindowId();

    /**
     * @return 实际帧缓冲宽度（HiDPI 下与逻辑宽度不同）
     */
    int getFramebufferWidth();

    /**
     * @return 实际帧缓冲高度
     */
    int getFramebufferHeight();

    /**
     * @return 当前是否可以提交渲染（最小化/未创建时为 {@code false}）
     */
    boolean isRenderable();

    /**
     * 更新窗口标题（各 demo 用它显示 FPS）。
     */
    void setTitle(String title);

    /**
     * @return 与本窗口绑定的 Vulkan 运行时，可能为 {@code null}（尚未初始化）
     */
    VulkanRuntime getRuntime();

    /**
     * @return 当前渲染器，可能为 {@code null}（尚未初始化）
     */
    Renderer getRenderer();
}
