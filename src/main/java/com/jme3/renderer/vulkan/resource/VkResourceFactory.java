package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.context.VkContext;

import java.nio.Buffer;
import java.nio.ByteBuffer;

public final class VkResourceFactory {

    private final VkContext vk;
    private final VkTransferBatch transferBatch;
    private final VkBufferFactory bufferFactory;
    private final VkTextureFactory textureFactory;
    private final PixelReader pixelReader;

    public VkResourceFactory(VkContext vk) {
        this.vk = vk;
        this.transferBatch = new VkTransferBatch(vk);
        this.bufferFactory = new VkBufferFactory(vk, transferBatch);
        this.textureFactory = new VkTextureFactory(vk, transferBatch, bufferFactory);
        this.pixelReader = new PixelReader(vk, transferBatch, bufferFactory);
    }

    public void beginTransferBatch() {
        transferBatch.beginBatch();
    }

    public void endTransferBatch() {
        transferBatch.endBatch(bufferFactory::destroyBuffer);
    }

    public void destroyStagingBuffer(VkBuffer stagingBuffer) {
        transferBatch.deferOrDestroyStaging(stagingBuffer, bufferFactory::destroyBuffer);
    }

    public VkBuffer createBuffer(long size, int usage, int properties) {
        return bufferFactory.createBuffer(size, usage, properties);
    }

    public void destroyBuffer(VkBuffer b) {
        bufferFactory.destroyBuffer(b);
    }

    public long createImageView(long image, int format, int aspect) {
        return textureFactory.createImageView(image, format, aspect);
    }

    public VkDepthResources createDepth(int w, int h, int depthFormat) {
        return textureFactory.createDepth(w, h, depthFormat);
    }

    public void destroyDepth(VkDepthResources d) {
        textureFactory.destroyDepth(d);
    }

    public void writeToMemory(long vmaAllocation, ByteBuffer src) {
        bufferFactory.writeToMemory(vmaAllocation, src);
    }

    public void writeToMemory(long vmaAllocation, Buffer src, int byteSize) {
        bufferFactory.writeToMemory(vmaAllocation, src, byteSize);
    }

    /**
     * 通过已持久映射的缓冲写入（推荐路径，免 map/unmap）。
     */
    public void writeToMemory(VkBuffer buffer, Buffer src, int byteSize) {
        bufferFactory.writeToMemory(buffer, src, byteSize);
    }

    /** 带偏移的持久映射写入（环形槽局部更新）。 */
    public void writeToMemory(VkBuffer buffer, Buffer src, int byteSize, long offset) {
        bufferFactory.writeToMemory(buffer, src, byteSize, offset);
    }

    // ===== 诊断计数（[stats] 用）：经此工厂的缓冲上传写入次数 =====
    private static final java.util.concurrent.atomic.AtomicLong UPLOAD_WRITES =
            new java.util.concurrent.atomic.AtomicLong();

    static void countUploadWrite() {
        UPLOAD_WRITES.incrementAndGet();
    }

    /** @return 自进程启动以来的缓冲写入次数（含 mesh / texture / ubo） */
    public static long uploadWriteCount() {
        return UPLOAD_WRITES.get();
    }

    public VkTexture create1x1Rgba8Texture(int r, int g, int b, int a) {
        return textureFactory.create1x1Rgba8Texture(r, g, b, a);
    }

    public VkTexture createEmptyTexture2D(int w, int h, int vkFormat) {
        return textureFactory.createEmptyTexture2D(w, h, vkFormat);
    }

    /**
     * 创建空的渲染目标纹理（2D / Cube / 2D Array / 3D）。
     */
    public VkTexture createEmptyTexture(int w, int h, int depth, int vkFormat, int viewType) {
        return textureFactory.createEmptyTexture(w, h, depth, vkFormat, viewType);
    }

    /**
     * 取（或创建）某个 mip/array-layer 的附件视图（cube face / 2D array slice）。
     */
    public long getAttachmentView(VkTexture tex, int mipLevel, int arrayLayer) {
        return textureFactory.getAttachmentView(tex, mipLevel, arrayLayer);
    }

    public void destroyTexture(VkTexture t) {
        textureFactory.destroyTexture(t);
    }

    public VkTexture createTexture2DFromBuffer(ByteBuffer pixels, int w, int h, int vkFormat) {
        return textureFactory.createTexture2DFromBuffer(pixels, w, h, vkFormat);
    }

    /**
     * 通用多切片纹理创建（2D / Cube / 2D Array / 3D）。
     */
    public VkTexture createTextureFromSlices(java.util.List<ByteBuffer> slices, int w, int h, int depth,
            int vkFormat, int viewType, int[] mipSizes, int generateMipLevels) {
        return textureFactory.createTextureFromSlices(slices, w, h, depth, vkFormat, viewType,
                mipSizes, generateMipLevels);
    }

    /**
     * 原地重传纹理内容（jME {@code Image.setUpdateNeeded()}）。
     *
     * <p>复用已有的 VkImage/ImageView/采样器，不重建资源，因此描述符集与材质缓存
     * 无需失效；调用方负责保证尺寸/格式/视图类型没有变化。</p>
     */
    public void uploadTextureData(VkTexture tex, java.util.List<ByteBuffer> slices, int w, int h,
            int depth, int[] mipSizes, int generateMipLevels) {
        textureFactory.uploadTextureData(tex, slices, w, h, depth, mipSizes, generateMipLevels);
    }

    /**
     * 局部更新纹理内容（对应 jME {@code Renderer.modifyTexture}）。
     */
    public void modifyTexture(VkTexture tex, ByteBuffer data, int width, int height, int x, int y) {
        textureFactory.modifyTexture(tex, data, width, height, x, y);
    }

    public VkTexture createDepthTexture(int w, int h, int vkFormat) {
        return textureFactory.createDepthTexture(w, h, vkFormat);
    }

    public VkTexture createMultisampleColor(int w, int h, int vkFormat, int samples) {
        return textureFactory.createMultisampleColor(w, h, vkFormat, samples);
    }

    public VkTexture createMultisampleDepth(int w, int h, int vkFormat, int samples) {
        return textureFactory.createMultisampleDepth(w, h, vkFormat, samples);
    }

    public void destroy() {
        transferBatch.destroy();
    }

    public VkTexture createColorAttachmentTexture(int w, int h, int format) {
        return textureFactory.createColorAttachmentTexture(w, h, format);
    }

    public void copyBuffer(VkBuffer srcBuffer, VkBuffer dstBuffer, long size) {
        bufferFactory.copyBuffer(srcBuffer, dstBuffer, size);
    }

    public void downloadImagePixels(long srcImage, int srcLayout, int width, int height,
            ByteBuffer destBuf, com.jme3.texture.Image.Format destFormat, boolean isVulkanBGRA) {
        pixelReader.downloadImagePixels(srcImage, srcLayout, width, height,
                destBuf, destFormat, isVulkanBGRA);
    }

    /**
     * 回读指定 mip / array-layer（cube face 也编码在 layer 里）。
     */
    public void downloadImagePixels(long srcImage, int srcLayout, int width, int height,
            ByteBuffer destBuf, com.jme3.texture.Image.Format destFormat, boolean isVulkanBGRA,
            int baseArrayLayer, int mipLevel) {
        pixelReader.downloadImagePixels(srcImage, srcLayout, width, height,
                destBuf, destFormat, isVulkanBGRA, baseArrayLayer, mipLevel);
    }

    public void flushAllocation(long vmaAllocation, long offset, long size) {
        bufferFactory.flushAllocation(vmaAllocation, offset, size);
    }

    public VkContext getVk() {
        return vk;
    }
}

