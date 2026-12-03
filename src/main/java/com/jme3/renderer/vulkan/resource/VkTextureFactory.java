package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Vulkan 纹理/图像工厂
 *
 * <p>从 {@link VkResourceFactory} 中抽取，负责：
 * <ul>
 *   <li>创建各种类型的纹理（1x1 占位纹理、空纹理、从字节缓冲区创建、颜色附件纹理）</li>
 *   <li>创建和销毁深度缓冲区</li>
 *   <li>图像布局转换（通过 {@link VkTransferBatch}）</li>
 *   <li>从 GPU 回读图像像素数据</li>
 * </ul>
 */
final class VkTextureFactory {

    private static final Logger LOGGER = Logger.getLogger(VkTextureFactory.class.getName());

    private final VkContext vk;
    private final VkTransferBatch transferBatch;
    private final VkBufferFactory bufferFactory;

    VkTextureFactory(VkContext vk, VkTransferBatch transferBatch, VkBufferFactory bufferFactory) {
        this.vk = vk;
        this.transferBatch = transferBatch;
        this.bufferFactory = bufferFactory;
    }

    /**
     * 创建 2D 图像视图。
     */
    long createImageView(long image, int format, int aspect) {
        return createImageView(image, format, aspect, VK_IMAGE_VIEW_TYPE_2D, 1, 1);
    }

    /**
     * 创建任意类型图像视图（2D / CUBE / 2D_ARRAY / 3D）。
     */
    long createImageView(long image, int format, int aspect, int viewType,
            int levelCount, int layerCount) {
        return createImageView(image, format, aspect, viewType, levelCount, layerCount, 0, 0);
    }

    /**
     * 创建任意类型、任意 mip/layer 起点的图像视图。
     *
     * <p>cube/array 渲染目标必须为每个 face/layer 创建单层 {@code 2D} 视图，
     * 整张 {@code CUBE} 视图不能作为颜色附件。</p>
     */
    long createImageView(long image, int format, int aspect, int viewType,
            int levelCount, int layerCount, int baseMipLevel, int baseArrayLayer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo ci = VkImageViewCreateInfo.calloc(stack)
                    .sType$Default().image(image).viewType(viewType).format(format);

            ci.components(c -> c
                    .r(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .g(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .b(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .a(VK_COMPONENT_SWIZZLE_IDENTITY)
            );

            ci.subresourceRange().aspectMask(aspect)
                    .baseMipLevel(Math.max(0, baseMipLevel))
                    .levelCount(Math.max(1, levelCount))
                    .baseArrayLayer(Math.max(0, baseArrayLayer))
                    .layerCount(Math.max(1, layerCount));

            LongBuffer pV = stack.mallocLong(1);
            int err = vkCreateImageView(vk.device(), ci, null, pV);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateImageView failed: " + err);
            }
            return pV.get(0);
        }
    }

    /**
     * 取（或创建）某个 mip/array-layer 的附件视图。
     *
     * <p>{@code 2D} 纹理 + mip 0 + layer 0 直接复用 {@link VkTexture#view}；
     * cube / 2D array 的其它 face/layer 会创建一个单层 {@code 2D} 视图并缓存，
     * 由 {@link #destroyTexture(VkTexture)} 统一释放。</p>
     */
    long getAttachmentView(VkTexture tex, int mipLevel, int arrayLayer) {
        if (tex == null || tex.image == 0) {
            return 0L;
        }
        int mip = Math.max(0, Math.min(mipLevel, Math.max(0, tex.mipLevels - 1)));
        if (tex.viewType == VK_IMAGE_VIEW_TYPE_3D) {
            // 3D 附件无法按 slice 选择，只能整张视图（mip 级别由视图决定）。
            return tex.view;
        }
        int layer = Math.max(0, Math.min(arrayLayer, Math.max(0, tex.layerCount - 1)));
        if (tex.viewType == VK_IMAGE_VIEW_TYPE_2D && mip == 0 && layer == 0) {
            return tex.view;
        }
        long key = ((long) mip << 32) | (layer & 0xFFFFFFFFL);
        Long cached = tex.attachmentViews.get(key);
        if (cached != null) {
            return cached;
        }
        int aspect = tex.depth
                ? (tex.hasStencil
                        ? (VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)
                        : VK_IMAGE_ASPECT_DEPTH_BIT)
                : VK_IMAGE_ASPECT_COLOR_BIT;
        long view = createImageView(tex.image, tex.vkFormat, aspect,
                VK_IMAGE_VIEW_TYPE_2D, 1, 1, mip, layer);
        tex.attachmentViews.put(key, view);
        return view;
    }

    VkDepthResources createDepth(int w, int h, int depthFormat) {
        int usage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                | VK_IMAGE_USAGE_SAMPLED_BIT
                | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        VkImageAlloc img = createImage2D(w, h, depthFormat, VK_IMAGE_TILING_OPTIMAL,
                usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        // 带 stencil 的格式必须让视图同时包含 DEPTH|STENCIL（模板测试需要）。
        int aspect = VkFormats.hasStencil(depthFormat)
                ? (VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)
                : VK_IMAGE_ASPECT_DEPTH_BIT;
        long view = createImageView(img.image, depthFormat, aspect);

        VkDepthResources d = new VkDepthResources();
        d.image = img.image;
        d.memory = img.memory;
        d.view = view;
        return d;
    }

    void destroyDepth(VkDepthResources d) {
        if (d == null) {
            return;
        }
        if (d.view != 0) {
            vkDestroyImageView(vk.device(), d.view, null);
        }
        if (d.image != 0 && d.memory != 0) {
            vmaDestroyImage(vk.vmaAllocator(), d.image, d.memory);
        }
        d.view = d.image = d.memory = 0;
    }

    VkTexture create1x1Rgba8Texture(int r, int g, int b, int a) {
        VkImageAlloc img = createImage2D(1, 1, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_TILING_LINEAR,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        PointerBuffer pp = memAllocPointer(1);
        vmaMapMemory(vk.vmaAllocator(), img.memory, pp);
        long ptr = pp.get(0);
        memPutByte(ptr + 0, (byte) r);
        memPutByte(ptr + 1, (byte) g);
        memPutByte(ptr + 2, (byte) b);
        memPutByte(ptr + 3, (byte) a);
        vmaUnmapMemory(vk.vmaAllocator(), img.memory);
        memFree(pp);

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        transferBatch.flushOrKeepNoWait(cmd, null, null);

        long view = createImageView(img.image, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT);
        long sampler = createSamplerDefault();

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = sampler;
        tex.width = 1;
        tex.height = 1;
        tex.vkFormat = VK_FORMAT_R8G8B8A8_UNORM;
        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        return tex;
    }

    /**
     * 创建可作为深度附件的深度纹理（无采样器，布局初始为 UNDEFINED）。
     */
    VkTexture createDepthTexture(int w, int h, int vkFormat) {
        VkDepthResources depth = createDepth(w, h, vkFormat);
        VkTexture tex = new VkTexture();
        tex.image = depth.image;
        tex.memory = depth.memory;
        tex.view = depth.view;
        tex.sampler = 0L;
        tex.width = w;
        tex.height = h;
        tex.vkFormat = vkFormat;
        tex.viewType = VK_IMAGE_VIEW_TYPE_2D;
        tex.layerCount = 1;
        tex.depth = true;
        tex.hasStencil = VkFormats.hasStencil(vkFormat);
        tex.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        return tex;
    }

    VkTexture createEmptyTexture2D(int w, int h, int vkFormat) {
        return createEmptyTexture(w, h, 1, vkFormat, VK_IMAGE_VIEW_TYPE_2D);
    }

    /**
     * 创建一个“空”的渲染目标纹理（2D / cube / 2D array / 3D）。
     *
     * <p>jME 的空纹理（{@code Image.getData(0) == null}）常用于 FBO 附件。
     * 之前只支持 2D，其它类型会回退到全局白纹理 —— 于是 cube map 天空盒的
     * 离屏渲染实际写进了白纹理，采样时也只能得到白色。</p>
     *
     * @param depth    array 层数 / 3D 深度（cube 会强制为 6）
     * @param viewType {@code VK_IMAGE_VIEW_TYPE_*}
     */
    VkTexture createEmptyTexture(int w, int h, int depth, int vkFormat, int viewType) {
        int width = Math.max(1, w);
        int height = Math.max(1, h);
        boolean is3D = viewType == VK_IMAGE_VIEW_TYPE_3D;
        int layers = is3D ? 1 : Math.max(1, depth);
        if (viewType == VK_IMAGE_VIEW_TYPE_CUBE
                || viewType == VK_IMAGE_VIEW_TYPE_CUBE_ARRAY) {
            layers = 6;
        }

        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                | VK_IMAGE_USAGE_SAMPLED_BIT
                | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        if (formatSupportsStorage(vkFormat)) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
        VkImageAlloc img = createImage(
                is3D ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D,
                width, height, is3D ? Math.max(1, depth) : 1,
                vkFormat, 1, layers,
                (viewType == VK_IMAGE_VIEW_TYPE_CUBE
                        || viewType == VK_IMAGE_VIEW_TYPE_CUBE_ARRAY)
                        ? VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT : 0,
                VK_IMAGE_TILING_OPTIMAL,
                usage,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1, layers);
        transferBatch.flushOrKeepNoWait(cmd, null, null);

        long view = createImageView(img.image, vkFormat, VK_IMAGE_ASPECT_COLOR_BIT,
                viewType, 1, layers);
        long sampler = createSamplerDefault();

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = sampler;
        tex.width = width;
        tex.height = height;
        tex.vkFormat = vkFormat;
        tex.viewType = viewType;
        tex.layerCount = layers;
        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        return tex;
    }

    /**
     * 从字节缓冲区创建 2D 纹理。
     * 流程：创建 staging buffer → 写入像素数据 → 创建 GPU 图像 → 布局转换 → 拷贝 → 创建视图和采样器。
     */
    VkTexture createTexture2DFromBuffer(ByteBuffer pixels, int w, int h, int vkFormat) {
        if (pixels == null) {
            throw new IllegalArgumentException("pixels is null");
        }

        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureFactory] createTexture2DFromBuffer: creating texture...");
        }

        int expected = pixels.remaining();

        VkBuffer staging = bufferFactory.createBuffer(
                expected,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );
        bufferFactory.writeToMemory(staging.memory, pixels, expected);

        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (formatSupportsStorage(vkFormat)) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
        VkImageAlloc img = createImage2D(
                w, h, vkFormat, VK_IMAGE_TILING_OPTIMAL,
                usage,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
        );

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        copyBufferToImage(cmd, staging.handle, img.image, w, h);
        transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        transferBatch.flushOrKeepNoWait(cmd, staging, bufferFactory::destroyBuffer);

        long view = createImageView(img.image, vkFormat, VK_IMAGE_ASPECT_COLOR_BIT);
        long sampler = createSamplerDefault();

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = sampler;
        tex.width = w;
        tex.height = h;
        tex.vkFormat = vkFormat;
        tex.viewType = VK_IMAGE_VIEW_TYPE_2D;
        tex.layerCount = 1;
        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        return tex;
    }

    /**
     * 通用多切片纹理上传（2D / Cube / 2D Array / 3D）。
     *
     * @param slices           切片/面的像素数据；2D=1，cube=6，2D array=N，3D=1（buffer 内包含 depth 层）
     * @param mipSizes         每级 mip 的字节数；null 表示只上传第 0 级
     * @param generateMipLevels 需要生成到的 mip 层数（<= 1 表示不生成）
     */
    VkTexture createTextureFromSlices(java.util.List<ByteBuffer> slices, int w, int h, int depth,
            int vkFormat, int viewType, int[] mipSizes, int generateMipLevels) {
        if (slices == null || slices.isEmpty()) {
            throw new IllegalArgumentException("slices is empty");
        }
        boolean is3D = viewType == VK_IMAGE_VIEW_TYPE_3D;
        int layers = is3D ? 1 : slices.size();
        int uploadedLevels = (mipSizes != null && mipSizes.length > 0) ? mipSizes.length : 1;
        int imageLevels = Math.max(uploadedLevels, Math.max(1, generateMipLevels));

        VkBuffer staging = stageSlices(slices);

        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (formatSupportsStorage(vkFormat)) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
        VkImageAlloc img = createImage(is3D ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D,
                w, h, depth, vkFormat, imageLevels, layers,
                (viewType == VK_IMAGE_VIEW_TYPE_CUBE || viewType == VK_IMAGE_VIEW_TYPE_CUBE_ARRAY)
                        ? VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT : 0,
                VK_IMAGE_TILING_OPTIMAL,
                usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, imageLevels, layers);

        copySlicesToImage(cmd, staging.handle, img.image, slices, w, h, depth,
                mipSizes, uploadedLevels, is3D);
        // 只有确实需要 GPU 生成 mip 时才 blit：DDS 之类自带 mip 链的图像必须保留
        // 文件里的原始 mip（而且块压缩格式没有 BLIT_DST，blit 会直接触发校验错误 /
        // Metal 的 "not color renderable" 断言）。
        if (generateMipLevels > 1) {
            generateMipmaps(cmd, img.image, w, h, depth, imageLevels, layers, is3D, vkFormat);
        } else {
            transitionImageLayout(cmd, img.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, imageLevels, layers);
        }
        transferBatch.flushOrKeepNoWait(cmd, staging, bufferFactory::destroyBuffer);

        long view = createImageView(img.image, vkFormat, VK_IMAGE_ASPECT_COLOR_BIT,
                viewType, imageLevels, layers);
        long sampler = createSamplerDefault();

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = sampler;
        tex.width = w;
        tex.height = h;
        tex.mipLevels = imageLevels;
        tex.vkFormat = vkFormat;
        tex.viewType = viewType;
        tex.layerCount = layers;
        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        return tex;
    }

    /**
     * 原地重传纹理内容（对应 jME 的 {@code Image.setUpdateNeeded()}）。
     *
     * <p>与 {@link #createTextureFromSlices} 的区别：不重新创建 VkImage/ImageView，
     * 只把 CPU 侧的新像素拷进已有图像，因此采样器、描述符集、材质缓存全部继续有效。
     * 尺寸/格式/视图类型变化必须先重建（由 {@code VulkanTextureManager} 判断）。</p>
     *
     * @param tex              目标纹理（来自 {@code textureCache}，布局必须可信）
     * @param slices           切片/面的像素数据；2D=1，cube=6，2D array=N，3D=1
     * @param mipSizes         每级 mip 的字节数；null 表示只重传第 0 级
     * @param generateMipLevels 需要生成到的 mip 层数（<= 1 表示不生成）
     */
    void uploadTextureData(VkTexture tex, java.util.List<ByteBuffer> slices, int w, int h, int depth,
            int[] mipSizes, int generateMipLevels) {
        if (tex == null || tex.image == 0) {
            throw new IllegalArgumentException("tex is null or destroyed");
        }
        if (slices == null || slices.isEmpty()) {
            throw new IllegalArgumentException("slices is empty");
        }
        boolean is3D = tex.viewType == VK_IMAGE_VIEW_TYPE_3D;
        int layers = is3D ? 1 : Math.max(1, Math.min(slices.size(), Math.max(1, tex.layerCount)));
        int uploadedLevels = (mipSizes != null && mipSizes.length > 0) ? mipSizes.length : 1;
        int imageLevels = Math.max(1, tex.mipLevels);

        VkBuffer staging = stageSlices(slices);

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, tex.image, tex.imageLayout,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, imageLevels, layers);

        copySlicesToImage(cmd, staging.handle, tex.image, slices, w, h, depth,
                mipSizes, uploadedLevels, is3D);

        if (generateMipLevels > 1) {
            generateMipmaps(cmd, tex.image, w, h, depth, imageLevels, layers, is3D, tex.vkFormat);
        } else {
            transitionImageLayout(cmd, tex.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, imageLevels, layers);
        }
        transferBatch.flushOrKeepNoWait(cmd, staging, bufferFactory::destroyBuffer);

        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureFactory] re-uploaded image handle: " + tex.image
                    + " " + w + "x" + h + "x" + depth + " levels=" + imageLevels
                    + " layers=" + layers);
        }
    }

    /**
     * 局部更新纹理（jME {@code Renderer.modifyTexture}）：只拷贝指定矩形。
     *
     * <p>动态字体图集每次只新增一个字形，整页 1024² 重传要 4MB，而单个字形通常
     * 只有几 KB。这里直接 {@code vkCmdCopyBufferToImage} 到子区域，不重建
     * VkImage/描述符，也不等待 GPU（staging 由 fence 回收）。</p>
     *
     * <p>布局记账基于一条前提：传输与绘制提交到同一个队列，Vulkan 保证同一队列
     * 内的提交按顺序执行，因此上一批传输结束时的 {@code SHADER_READ_ONLY} 就是
     * 下一批传输开始时的实际布局。</p>
     *
     * @param tex    目标纹理（2D、单 mip、非深度）
     * @param data   矩形像素，紧密排布（行宽 = width × 每像素字节数）
     */
    void modifyTexture(VkTexture tex, ByteBuffer data, int width, int height, int x, int y) {
        if (tex == null || tex.image == 0) {
            throw new IllegalArgumentException("tex is null or destroyed");
        }
        if (data == null || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("empty region");
        }
        if (tex.viewType != VK_IMAGE_VIEW_TYPE_2D || tex.mipLevels > 1 || tex.depth) {
            throw new IllegalArgumentException(
                    "partial update requires a 2D single-mip color texture");
        }
        int pixels = width * height;
        int bytesPerPixel = Math.max(1, data.remaining() / pixels);
        int size = pixels * bytesPerPixel;
        if (data.remaining() < size) {
            throw new IllegalArgumentException("region buffer too small");
        }

        VkBuffer staging = bufferFactory.createBuffer(
                size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        bufferFactory.writeToMemory(staging.memory, data, size);

        VkCommandBuffer cmd = transferBatch.getOrCreateCmd();
        transitionImageLayout(cmd, tex.image, tex.imageLayout,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, 1);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.imageOffset().set(x, y, 0);
            region.imageExtent().set(width, height, 1);
            vkCmdCopyBufferToImage(cmd, staging.handle, tex.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
        }

        transitionImageLayout(cmd, tex.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1, 1);
        transferBatch.flushOrKeepNoWait(cmd, staging, bufferFactory::destroyBuffer);
        tex.imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureFactory] modified region "
                    + x + "," + y + " " + width + "x" + height
                    + " (" + size + " bytes) image=" + tex.image);
        }
    }

    /**
     * 把多切片像素数据合并进一个 host-visible staging buffer。
     */
    private VkBuffer stageSlices(java.util.List<ByteBuffer> slices) {
        int totalBytes = 0;
        for (ByteBuffer slice : slices) {
            totalBytes += slice.remaining();
        }
        if (totalBytes <= 0) {
            throw new IllegalArgumentException("slices contain no pixel data");
        }

        ByteBuffer combined = ByteBuffer.allocateDirect(totalBytes);
        for (ByteBuffer slice : slices) {
            ByteBuffer src = slice.duplicate();
            src.position(0);
            combined.put(src);
        }
        combined.flip();

        VkBuffer staging = bufferFactory.createBuffer(
                totalBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        bufferFactory.writeToMemory(staging.memory, combined, totalBytes);
        return staging;
    }

    /**
     * 把 staging buffer 中的数据逐 slice / 逐 mip 拷进目标图像。
     *
     * <p>调用前图像必须已转为 {@code TRANSFER_DST_OPTIMAL}。</p>
     */
    private void copySlicesToImage(VkCommandBuffer cmd, long stagingHandle, long image,
            java.util.List<ByteBuffer> slices, int w, int h, int depth, int[] mipSizes,
            int uploadedLevels, boolean is3D) {
        int sliceOffset = 0;
        for (int sliceIndex = 0; sliceIndex < slices.size(); sliceIndex++) {
            int levelOffset = 0;
            for (int level = 0; level < uploadedLevels; level++) {
                int levelW = Math.max(1, w >> level);
                int levelH = Math.max(1, h >> level);
                int levelD = Math.max(1, depth >> level);
                int byteSize = (mipSizes != null) ? mipSizes[level] : slices.get(sliceIndex).remaining();
                copyBufferToImageSlice(cmd, stagingHandle, image, sliceOffset + levelOffset,
                        byteSize, sliceIndex, level, levelW, levelH, levelD, is3D);
                levelOffset += byteSize;
            }
            sliceOffset += slices.get(sliceIndex).remaining();
        }
    }

    /**
     * 用 {@code vkCmdBlitImage} 逐级生成 mip 链。
     *
     * <p>进入时第 0 级位于 {@code TRANSFER_DST_OPTIMAL}；返回时所有级别都位于
     * {@code SHADER_READ_ONLY_OPTIMAL}。</p>
     *
     * <p>只允许用于支持 {@code BLIT_DST} 的未压缩格式；块压缩格式（BC/ETC）必须使用
     * 上传的 mip 链，调用方由 {@link VkFormats#canGenerateMipmaps(int)} 把关，
     * 这里再兜底一次。</p>
     */
    private void generateMipmaps(VkCommandBuffer cmd, long image, int w, int h, int depth,
            int levels, int layers, boolean is3D, int vkFormat) {
        if (!VkFormats.canGenerateMipmaps(vkFormat)) {
            transitionImageLayout(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, levels, layers);
            return;
        }
        int blitLayers = is3D ? 1 : layers;
        int filter = VkFormats.mipmapBlitFilter(vkFormat);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);

            // 第 0 级转为可读（blit 源）
            transitionImageLayoutRange(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 0, 1, layers);

            for (int level = 1; level < levels; level++) {
                int srcW = Math.max(1, w >> (level - 1));
                int srcH = Math.max(1, h >> (level - 1));
                int srcD = Math.max(1, depth >> (level - 1));
                int dstW = Math.max(1, w >> level);
                int dstH = Math.max(1, h >> level);
                int dstD = Math.max(1, depth >> level);

                transitionImageLayoutRange(cmd, image, VK_IMAGE_LAYOUT_UNDEFINED,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, level, 1, layers);

                blit.srcSubresource()
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(level - 1)
                        .baseArrayLayer(0)
                        .layerCount(blitLayers);
                blit.srcOffsets(0).set(0, 0, 0);
                blit.srcOffsets(1).set(srcW, srcH, srcD);

                blit.dstSubresource()
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(level)
                        .baseArrayLayer(0)
                        .layerCount(blitLayers);
                blit.dstOffsets(0).set(0, 0, 0);
                blit.dstOffsets(1).set(dstW, dstH, dstD);

                vkCmdBlitImage(cmd,
                        image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        blit, filter);

                transitionImageLayoutRange(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, level, 1, layers);
            }

            transitionImageLayoutRange(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, levels, layers);
        }
    }

    /**
     * 创建多重采样的颜色附件纹理（仅用于渲染，不直接采样）。
     */
    VkTexture createMultisampleColor(int w, int h, int vkFormat, int samples) {
        int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        VkImageAlloc img = createImage(VK_IMAGE_TYPE_2D, w, h, 1, vkFormat, 1, 1, 0,
                VK_IMAGE_TILING_OPTIMAL, usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                sampleCount(samples));
        long view = createImageView(img.image, vkFormat, VK_IMAGE_ASPECT_COLOR_BIT);

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = 0L;
        tex.width = w;
        tex.height = h;
        tex.vkFormat = vkFormat;
        tex.viewType = VK_IMAGE_VIEW_TYPE_2D;
        tex.layerCount = 1;
        tex.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        return tex;
    }

    /**
     * 创建多重采样的深度附件纹理（仅用于渲染）。
     */
    VkTexture createMultisampleDepth(int w, int h, int depthFormat, int samples) {
        int usage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
        VkImageAlloc img = createImage(VK_IMAGE_TYPE_2D, w, h, 1, depthFormat, 1, 1, 0,
                VK_IMAGE_TILING_OPTIMAL, usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                sampleCount(samples));
        long view = createImageView(img.image, depthFormat,
                VkFormats.hasStencil(depthFormat)
                        ? (VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)
                        : VK_IMAGE_ASPECT_DEPTH_BIT);

        VkTexture tex = new VkTexture();
        tex.image = img.image;
        tex.memory = img.memory;
        tex.view = view;
        tex.sampler = 0L;
        tex.width = w;
        tex.height = h;
        tex.vkFormat = depthFormat;
        tex.viewType = VK_IMAGE_VIEW_TYPE_2D;
        tex.layerCount = 1;
        tex.depth = true;
        tex.hasStencil = VkFormats.hasStencil(depthFormat);
        tex.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        return tex;
    }

    private static int sampleCount(int samples) {
        switch (samples) {
            case 2:
                return VK_SAMPLE_COUNT_2_BIT;
            case 4:
                return VK_SAMPLE_COUNT_4_BIT;
            case 8:
                return VK_SAMPLE_COUNT_8_BIT;
            case 16:
                return VK_SAMPLE_COUNT_16_BIT;
            default:
                return VK_SAMPLE_COUNT_1_BIT;
        }
    }

    VkTexture createColorAttachmentTexture(int w, int h, int format) {
        int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        if (formatSupportsStorage(format)) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }

        VkImageAlloc img = createImage2D(w, h, format, VK_IMAGE_TILING_OPTIMAL,
                usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);

        long view = createImageView(img.image, format, VK_IMAGE_ASPECT_COLOR_BIT);

        VkTexture t = new VkTexture();
        t.image = img.image;
        t.memory = img.memory;
        t.view = view;
        t.sampler = 0L;
        t.width = w;
        t.height = h;
        t.vkFormat = format;
        t.viewType = VK_IMAGE_VIEW_TYPE_2D;
        t.layerCount = 1;
        t.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        return t;
    }

    /*
     * SRGB 格式在绝大多数硬件上不支持 STORAGE_IMAGE_BIT，
     * 创建纹理时需跳过此 usage 位，否则 vkCreateImage 直接返回
     * VK_ERROR_FORMAT_NOT_SUPPORTED。
     */
    private static boolean formatSupportsStorage(int vkFormat) {
        switch (vkFormat) {
            case VK_FORMAT_R8_UNORM:
            case VK_FORMAT_R8G8_UNORM:
            case VK_FORMAT_R8G8B8A8_UNORM:
            case VK_FORMAT_B8G8R8A8_UNORM:
            case VK_FORMAT_R16_SFLOAT:
            case VK_FORMAT_R16G16_SFLOAT:
            case VK_FORMAT_R16G16B16A16_SFLOAT:
            case VK_FORMAT_R32_SFLOAT:
            case VK_FORMAT_R32G32_SFLOAT:
            case VK_FORMAT_R32G32B32A32_SFLOAT:
                return true;
            default:
                // SRGB / 压缩 / 打包 / 整数格式不支持 STORAGE_IMAGE usage。
                return false;
        }
    }

    void destroyTexture(VkTexture t) {
        if (t == null || t.destroyed) {
            return;
        }
        t.destroyed = true;
        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureFactory] destroyImage handle: " + t.image);
        }
        if (t.sampler != 0) {
            vkDestroySampler(vk.device(), t.sampler, null);
        }
        if (t.view != 0) {
            vkDestroyImageView(vk.device(), t.view, null);
        }
        for (long attachmentView : t.attachmentViews.values()) {
            if (attachmentView != 0) {
                vkDestroyImageView(vk.device(), attachmentView, null);
            }
        }
        t.attachmentViews.clear();
        if (t.image != 0 && t.memory != 0) {
            vmaDestroyImage(vk.vmaAllocator(), t.image, t.memory);
        }
        t.sampler = t.view = t.image = t.memory = 0;
        t.attachmentViews.clear();
        t.layerCount = 1;
    }

    /**
     * 创建默认采样器（线性过滤、重复寻址模式）。
     */
    private long createSamplerDefault() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo sci = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .magFilter(VK_FILTER_LINEAR)
                    .minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .maxAnisotropy(1.0f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);

            LongBuffer pSampler = stack.mallocLong(1);
            int err = vkCreateSampler(vk.device(), sci, null, pSampler);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateSampler failed: " + err);
            }
            return pSampler.get(0);
        }
    }

    /**
     * 通过 VMA 创建 2D 图像。
     */
    private VkImageAlloc createImage2D(int w, int h, int format, int tiling,
            int usage, int properties) {
        return createImage(VK_IMAGE_TYPE_2D, w, h, 1, format, 1, 1, 0, tiling, usage, properties);
    }

    /**
     * 通过 VMA 创建任意类型（2D/3D）图像，支持 mipmap 与数组层。
     */
    private VkImageAlloc createImage(int imageType, int w, int h, int depth, int format,
            int mipLevels, int arrayLayers, int flags, int tiling, int usage, int properties) {
        return createImage(imageType, w, h, depth, format, mipLevels, arrayLayers, flags,
                tiling, usage, properties, VK_SAMPLE_COUNT_1_BIT);
    }

    /**
     * 通过 VMA 创建任意类型（2D/3D）图像，支持 mipmap、数组层与多重采样。
     */
    private VkImageAlloc createImage(int imageType, int w, int h, int depth, int format,
            int mipLevels, int arrayLayers, int flags, int tiling, int usage, int properties,
            int sampleFlags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo ici = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(flags)
                    .imageType(imageType)
                    .format(format)
                    .extent(e -> e.set(
                            Math.max(1, w),
                            Math.max(1, imageType == VK_IMAGE_TYPE_1D ? 1 : h),
                            Math.max(1, imageType == VK_IMAGE_TYPE_3D ? depth : 1)))
                    .mipLevels(Math.max(1, mipLevels))
                    .arrayLayers(imageType == VK_IMAGE_TYPE_3D ? 1 : Math.max(1, arrayLayers))
                    .samples(sampleFlags)
                    .tiling(tiling)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

            VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack);

            if ((properties & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0) {
                allocInfo.usage(VMA_MEMORY_USAGE_AUTO_PREFER_HOST);
                allocInfo.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT);
            } else {
                allocInfo.usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            }

            LongBuffer pImg = stack.mallocLong(1);
            PointerBuffer pAlloc = stack.mallocPointer(1);

            int err = vmaCreateImage(vk.vmaAllocator(), ici, allocInfo, pImg, pAlloc, null);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vmaCreateImage failed: " + err);
            }

            VkImageAlloc out = new VkImageAlloc();
            out.image = pImg.get(0);
            out.memory = pAlloc.get(0);
            return out;
        }
    }

    /**
     * 执行图像布局转换（通用版本，支持常用的布局转换组合）。
     */
    private void transitionImageLayout(VkCommandBuffer cmd, long image,
            int oldLayout, int newLayout) {
        transitionImageLayout(cmd, image, oldLayout, newLayout, 1, 1);
    }

    /**
     * 执行图像布局转换，可指定 mip 级别与数组层范围。
     */
    private void transitionImageLayout(VkCommandBuffer cmd, long image,
            int oldLayout, int newLayout, int levelCount, int layerCount) {
        transitionImageLayoutRange(cmd, image, oldLayout, newLayout, 0, levelCount, layerCount);
    }

    /**
     * 执行图像布局转换，可指定起始 mip、mip 数量与数组层范围。
     */
    private void transitionImageLayoutRange(VkCommandBuffer cmd, long image,
            int oldLayout, int newLayout, int baseLevel, int levelCount, int layerCount) {
        if (oldLayout == newLayout) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType$Default()
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);

            barrier.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(Math.max(0, baseLevel))
                    .levelCount(Math.max(1, levelCount))
                    .baseArrayLayer(0)
                    .layerCount(Math.max(1, layerCount));

            int srcStage;
            int dstStage;

            if (oldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    && newLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                barrier.srcAccessMask(0);
                barrier.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                srcStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                dstStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            } else if (oldLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL
                    && newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                srcStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
                dstStage = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            } else if (oldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    && newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                barrier.srcAccessMask(0);
                barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                srcStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                dstStage = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            } else if (oldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    && newLayout == VK_IMAGE_LAYOUT_GENERAL) {
                barrier.srcAccessMask(0);
                barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
                srcStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                dstStage = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            } else if (oldLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL
                    && newLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                barrier.dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                srcStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
                dstStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            } else if (oldLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                    && newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                barrier.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                srcStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
                dstStage = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            } else if (newLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL
                    && (oldLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                            || oldLayout == VK_IMAGE_LAYOUT_GENERAL
                            || oldLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                            || oldLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                            || oldLayout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)) {
                // 动态纹理重传（jME 的 Image.setUpdateNeeded）：先让先前读到它的阶段结束，
                // 再把整张图交回传输阶段覆写。
                barrier.srcAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
                barrier.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                srcStage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
                dstStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            } else {
                throw new UnsupportedOperationException(
                        "Unsupported layout transition: " + oldLayout + " -> " + newLayout);
            }

            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    private void copyBufferToImage(VkCommandBuffer cmd, long buffer, long image, int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.bufferOffset(0);
            region.bufferRowLength(0);
            region.bufferImageHeight(0);

            region.imageSubresource()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);

            region.imageOffset().set(0, 0, 0);
            region.imageExtent().set(w, h, 1);

            vkCmdCopyBufferToImage(cmd, buffer, image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
        }
    }

    /**
     * 拷贝一个切片/一层面到一个 mip 级别；3D 图像使用 extent.z 表示深度。
     */
    private void copyBufferToImageSlice(VkCommandBuffer cmd, long buffer, long image,
            int bufferOffset, int byteSize, int arrayLayer, int mipLevel,
            int width, int height, int depth, boolean is3D) {
        if (byteSize <= 0) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.bufferOffset(bufferOffset);
            region.bufferRowLength(0);
            region.bufferImageHeight(0);

            region.imageSubresource()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(mipLevel)
                    .baseArrayLayer(is3D ? 0 : arrayLayer)
                    .layerCount(1);

            region.imageOffset().set(0, 0, 0);
            region.imageExtent().set(width, height, is3D ? Math.max(1, depth) : 1);

            vkCmdCopyBufferToImage(cmd, buffer, image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
        }
    }

    /**
     * 2D 图像创建的中间结果，持有 image 和 memory 句柄。
     */
    private static final class VkImageAlloc {
        long image;
        long memory;
    }
}

