package com.jme3.renderer.vulkan.resource;

import java.util.HashMap;
import java.util.Map;

public final class VkTexture {
    public long image;
    public long memory;
    public long view;
    public long sampler;
    public int width;
    public int height;

    /** 创建时使用的 VkFormat（附件视图复用，避免按 jME Format 重新推断）。 */
    public int vkFormat = org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;

    /** 图像视图类型（{@code VK_IMAGE_VIEW_TYPE_2D/CUBE/2D_ARRAY/3D}）。 */
    public int viewType = org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;

    /** 层数 / cube 面数（二维纹理为 1）。 */
    public int layerCount = 1;

    /** 深度纹理是否带 stencil（影响屏障 aspectMask）。 */
    public boolean hasStencil;

    /** 该纹理是否是深度/模板纹理（决定附件视图的 aspectMask）。 */
    public boolean depth;

    /** mip 层数（1 = 只有第 0 级）。 */
    public int mipLevels = 1;

    /**
     * 子资源附件视图缓存：key = {@code (mipLevel << 32) | arrayLayer}。
     *
     * <p>cube/array 纹理需要按 face/layer 创建 {@code 2D} 视图才能作为渲染附件；
     * 这些视图随 {@link #view} 一起在 {@code destroyTexture} 时销毁。</p>
     */
    public final Map<Long, Long> attachmentViews = new HashMap<>();

    // 初始化时都置为 shader_read_only_optimal
    public int imageLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    public boolean destroyed = false;

    /**
     * 上次上传内容对应的 jME 图像对象。
     *
     * <p>{@code Texture.setImage(...)} 会换掉 Image 实例（例如动态字体图集从
     * 1×1 占位图换成整页 1024×1024），尺寸/格式都可能变化，缓存必须据此重建；
     * 同一个 Image 只是 {@code setUpdateNeeded()} 时则走原地重传。</p>
     */
    public com.jme3.texture.Image sourceImage;
}
