package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.*;

/**
 * jME3 {@link Texture} → Vulkan 图像/视图/采样器的缓存与转换。
 *
 * <p>支持 2D、CubeMap、3D、2D Array；上传 mipmap 链；常见 8 位/浮点/BC 压缩格式；
 * 深度格式会创建为深度纹理（供 RTT / 阴影使用）。</p>
 */
public final class VulkanTextureManager implements TextureManager {

    private static final Logger LOGGER = Logger.getLogger(VulkanTextureManager.class.getName());

    /** 诊断开关：打印动态纹理局部/整页更新的路径与字节数。 */
    private static final boolean DEBUG_PARTIAL_UPDATES =
            Boolean.getBoolean("jme3.vulkan.debug.partialUpdates");

    static {
        if (DEBUG_PARTIAL_UPDATES) {
            System.out.println("[VulkanTexture] partial-update diagnostics enabled");
        }
    }

    private final VulkanDeferredReleaseQueue deferredReleaseQueue;
    private final IntSupplier frameIndexSupplier;
    private final BooleanSupplier linearizeSrgbSupplier;
    private final VkResourceFactory rf;
    private final Map<Texture, VkTexture> textureCache = new IdentityHashMap<>();
    private VkTexture whiteTex;

    private ByteBuffer convertBuffer;
    private final Runnable onNewTextureCallback;

    public VulkanTextureManager(VkResourceFactory rf, VkTexture whiteTex,
            VulkanDeferredReleaseQueue deferredReleaseQueue,
            IntSupplier frameIndexSupplier,
            BooleanSupplier linearizeSrgbSupplier,
            Runnable onNewTextureCallback) {
        if (rf == null) {
            throw new IllegalArgumentException("rf is null");
        }
        this.rf = rf;
        this.whiteTex = whiteTex;
        this.deferredReleaseQueue = deferredReleaseQueue;
        this.frameIndexSupplier = frameIndexSupplier;
        this.linearizeSrgbSupplier = linearizeSrgbSupplier;
        this.onNewTextureCallback = onNewTextureCallback;
    }

    public void setWhiteTex(VkTexture whiteTex) {
        this.whiteTex = whiteTex;
    }

    public VkTexture getOrCreate(Texture tex) {
        if (tex == null) {
            return whiteTex;
        }

        VkTexture cached = textureCache.get(tex);
        if (cached != null) {
            return refresh(tex, cached);
        }

        Image img = tex.getImage();
        if (img == null) {
            return whiteTex;
        }
        return create(tex, img);
    }

    /**
     * 首次上传：创建 VkImage / ImageView / Sampler 并写入像素数据。
     */
    private VkTexture create(Texture tex, Image img) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (w <= 0 || h <= 0) {
            return whiteTex;
        }

        boolean isSrgb = isSrgb(img);

        int viewType = viewTypeFor(tex.getType());
        int depth = Math.max(1, img.getDepth());

        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureManager] Creating NEW texture for: " + tex.getName()
                    + " type=" + tex.getType() + " format=" + img.getFormat()
                    + " | Thread: " + Thread.currentThread().getName());
        }

        if (onNewTextureCallback != null) {
            onNewTextureCallback.run();
        }

        if (VkFormats.isDepthFormat(img.getFormat())) {
            return register(tex, img, rf.createDepthTexture(w, h, VkFormats.depth(img.getFormat())));
        }

        ByteBuffer firstData = img.getData(0);
        if (firstData == null) {
            // 空纹理（渲染目标）必须按 Image.Format 创建，否则与管线/附件格式不一致。
            int defaultFormat;
            try {
                defaultFormat = VkFormats.color(img.getFormat(), isSrgb);
            } catch (UnsupportedOperationException ex) {
                LOGGER.warning("Unsupported empty texture format " + img.getFormat()
                        + " for " + tex.getName() + ", falling back to RGBA8");
                defaultFormat = isSrgb ? VK_FORMAT_R8G8B8A8_SRGB : VK_FORMAT_R8G8B8A8_UNORM;
            }
            // cube / 2D array / 3D 也要真的创建图像：回退到白纹理会让 FBO
            // 把内容写进全局白纹理，采样时只能得到白色（天空盒烘焙全白的典型原因）。
            int layers = (viewType == VK_IMAGE_VIEW_TYPE_CUBE) ? 6 : depth;
            return register(tex, img, rf.createEmptyTexture(w, h, layers, defaultFormat, viewType));
        }

        int vkFormat = VkFormats.color(img.getFormat(), isSrgb);
        int[] mipSizes = uploadedMipSizes(img);
        boolean needsConversion = needsColorConversion(img.getFormat());
        if (needsConversion && mipSizes != null) {
            // 颜色通道转换只处理第 0 级，丢弃上传的 mipmap
            mipSizes = null;
        }

        List<ByteBuffer> slices = buildSlices(img, viewType, depth);
        if (slices == null) {
            return whiteTex;
        }

        return register(tex, img, rf.createTextureFromSlices(slices, w, h, depth, vkFormat, viewType,
                mipSizes, generateMipLevels(tex, vkFormat, w, h, depth, viewType, mipSizes)));
    }

    /**
     * 缓存命中后的刷新：处理 {@code Texture.setImage(...)} 换图与
     * {@code Image.setUpdateNeeded()} 增量重传。
     */
    private VkTexture refresh(Texture tex, VkTexture cached) {
        Image img = tex.getImage();
        if (img == null) {
            return cached;
        }

        if (cached.sourceImage != img) {
            // 换图：动态字体图集会从 1×1 占位图换成整页图，尺寸/格式都可能变
            return rebuild(tex, cached, img);
        }
        if (img.getData(0) == null) {
            // 渲染目标 / 离屏目标：没有 CPU 像素可传，保持现有 VkImage（否则会清掉渲染结果）
            return cached;
        }
        if (!img.isUpdateNeeded()) {
            return cached;
        }
        if (!canUploadInPlace(cached, tex, img, isSrgb(img))) {
            return rebuild(tex, cached, img);
        }

        int w = img.getWidth();
        int h = img.getHeight();
        int depth = Math.max(1, img.getDepth());
        int[] mipSizes = uploadedMipSizes(img);
        if (needsColorConversion(img.getFormat()) && mipSizes != null) {
            mipSizes = null;
        }
        int uploadedLevels = (mipSizes != null && mipSizes.length > 0) ? mipSizes.length : 1;
        int generateLevels = generateMipLevels(tex, cached.vkFormat, w, h, depth,
                cached.viewType, mipSizes);
        int imageLevels = Math.max(uploadedLevels, Math.max(1, generateLevels));
        if (imageLevels != cached.mipLevels) {
            // mip 链结构变化，原地重传表达不了
            return rebuild(tex, cached, img);
        }

        List<ByteBuffer> slices = buildSlices(img, cached.viewType, depth);
        if (slices == null) {
            return rebuild(tex, cached, img);
        }

        try {
            rf.uploadTextureData(cached, slices, w, h, depth, mipSizes, generateLevels);
            img.clearUpdateNeeded();
            if (DEBUG_PARTIAL_UPDATES) {
                int bytes = 0;
                for (ByteBuffer slice : slices) {
                    bytes += slice.remaining();
                }
                System.out.println("[VulkanTexture] full re-upload name=" + tex.getName()
                        + " " + w + "x" + h + " bytes=" + bytes);
            }
            if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
                LOGGER.info("[VulkanDebug] [TextureManager] Re-uploaded texture: " + tex.getName()
                        + " " + w + "x" + h + " levels=" + imageLevels);
            }
            return cached;
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Dynamic texture update failed for " + tex.getName()
                    + ", recreating the GPU texture", ex);
            return rebuild(tex, cached, img);
        }
    }

    /**
     * 局部更新纹理矩形（jME {@code Renderer.modifyTexture}）。
     *
     * <p>动态字体图集每新增一个字形只需要上传该字形的矩形（几 KB），而不是整页
     * 1024²（4MB）。这里不重建 VkImage，采样器/描述符/材质缓存全部保持有效，
     * 提交也不阻塞主线程。</p>
     *
     * @return false 表示不支持局部更新（无法建出纹理、有 mip、深度/非 2D、格式或区域不符），
     *         调用方应失效该纹理，让下次采样按整页 Image 重建
     */
    @Override
    public boolean modifyTexture(Texture tex, Image pixels, int x, int y) {
        boolean updated = modifyTextureInternal(tex, pixels, x, y);
        if (DEBUG_PARTIAL_UPDATES) {
            int w = pixels != null ? pixels.getWidth() : 0;
            int h = pixels != null ? pixels.getHeight() : 0;
            System.out.println("[VulkanTexture] modifyTexture name="
                    + (tex != null ? tex.getName() : "null")
                    + " ok=" + updated + " region=" + w + "x" + h + " at " + x + "," + y);
        }
        return updated;
    }

    private boolean modifyTextureInternal(Texture tex, Image pixels, int x, int y) {
        if (tex == null || pixels == null) {
            return false;
        }
        VkTexture cached = textureCache.get(tex);
        if (cached == null || cached.destroyed) {
            // 首次布局阶段就可能生成字形，此时贴图还没被渲染过：
            // 先按 tex.getImage()（整页）建出 GPU 纹理，再补丁式写入矩形。
            cached = getOrCreate(tex);
        }
        if (cached == null || cached == whiteTex || cached.destroyed) {
            debugReject(tex, "texture not cached or unusable");
            return false;
        }
        if (cached.sourceImage != tex.getImage()) {
            // 纹理的 Image 已被替换，尺寸/内容都对不上：交给上层失效重建
            debugReject(tex, "cached source image differs from texture image");
            return false;
        }
        if (cached.depth || cached.mipLevels > 1
                || cached.viewType != VK_IMAGE_VIEW_TYPE_2D) {
            debugReject(tex, "not a 2D single-mip color texture");
            return false;
        }
        ByteBuffer src = pixels.getData(0);
        if (src == null) {
            debugReject(tex, "no CPU pixel data");
            return false;
        }
        int w = pixels.getWidth();
        int h = pixels.getHeight();
        if (w <= 0 || h <= 0) {
            debugReject(tex, "empty region");
            return false;
        }
        if (x < 0 || y < 0 || x + w > cached.width || y + h > cached.height) {
            debugReject(tex, "region " + w + "x" + h + " at " + x + "," + y
                    + " outside " + cached.width + "x" + cached.height);
            return false;
        }
        int expectedFormat;
        try {
            expectedFormat = VkFormats.color(pixels.getFormat(), isSrgb(pixels));
        } catch (UnsupportedOperationException ex) {
            debugReject(tex, "unsupported region format " + pixels.getFormat());
            return false;
        }
        if (expectedFormat != cached.vkFormat) {
            debugReject(tex, "format mismatch " + expectedFormat + " != " + cached.vkFormat);
            return false;
        }
        int bytesPerPixel = Math.max(1, pixels.getFormat().getBitsPerPixel() / 8);
        int size = w * h * bytesPerPixel;
        ByteBuffer region = src.duplicate();
        region.clear();
        if (region.capacity() < size) {
            debugReject(tex, "region buffer too small: " + region.capacity() + " < " + size);
            return false;
        }
        region.limit(size);
        try {
            rf.modifyTexture(cached, region, w, h, x, y);
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Partial texture update failed for " + tex.getName(), ex);
            return false;
        }
        return true;
    }

    /** 诊断：打印局部更新被拒绝的原因（`-Djme3.vulkan.debug.partialUpdates=true`）。 */
    private static void debugReject(Texture tex, String reason) {
        if (DEBUG_PARTIAL_UPDATES) {
            System.out.println("[VulkanTexture] modifyTexture rejected name="
                    + (tex != null ? tex.getName() : "null") + " reason=" + reason);
        }
    }

    /** 丢弃旧 GPU 纹理并按当前 Image 重新创建。 */
    private VkTexture rebuild(Texture tex, VkTexture cached, Image img) {
        textureCache.remove(tex);
        deferDestroyTexture(cached);
        if (img == null) {
            return whiteTex;
        }
        return create(tex, img);
    }

    /** 记录缓存并清掉 jME 的“待上传”标记（与 GL 的 updateTexImageData 语义一致）。 */
    private VkTexture register(Texture tex, Image img, VkTexture vkTex) {
        if (vkTex == null) {
            return whiteTex;
        }
        textureCache.put(tex, vkTex);
        vkTex.sourceImage = img;
        img.clearUpdateNeeded();
        return vkTex;
    }

    /**
     * 判断能否原地重传：尺寸 / VkFormat / 视图类型一致，且 CPU 侧确有像素数据。
     *
     * <p>渲染目标（{@code Image.getData(0) == null}）永远不重传，否则会把 GPU 渲染
     * 结果覆盖掉。包私有静态方法便于 CPU 单测覆盖判定逻辑。</p>
     */
    static boolean canUploadInPlace(VkTexture cached, Texture tex, Image img, boolean srgb) {
        if (cached == null || tex == null || img == null) {
            return false;
        }
        if (cached.destroyed || cached.depth) {
            return false;
        }
        if (cached.sourceImage != img) {
            return false;
        }
        if (img.getData(0) == null) {
            return false;
        }
        if (img.getWidth() != cached.width || img.getHeight() != cached.height) {
            return false;
        }
        if (cached.viewType != viewTypeFor(tex.getType())) {
            return false;
        }
        int expectedFormat;
        try {
            expectedFormat = VkFormats.color(img.getFormat(), srgb);
        } catch (UnsupportedOperationException ex) {
            return false;
        }
        return cached.vkFormat == expectedFormat;
    }

    /** 把 Image 的切片预转换成后端可上传的缓冲区；缺少 CPU 像素时返回 null。 */
    private List<ByteBuffer> buildSlices(Image img, int viewType, int depth) {
        List<ByteBuffer> source = img.getData();
        if (source == null) {
            return null;
        }
        int pixelsPerSlice = img.getWidth() * img.getHeight()
                * (viewType == VK_IMAGE_VIEW_TYPE_3D ? depth : 1);
        boolean needsConversion = needsColorConversion(img.getFormat());
        List<ByteBuffer> slices = new ArrayList<>(source.size());
        for (ByteBuffer data : source) {
            if (data == null) {
                return null;
            }
            slices.add(needsConversion ? convertSlice(img.getFormat(), data, pixelsPerSlice) : data);
        }
        return slices;
    }

    private boolean isSrgb(Image img) {
        return linearizeSrgbSupplier.getAsBoolean()
                && img.getColorSpace() == com.jme3.texture.image.ColorSpace.sRGB;
    }

    /**
     * 计算需要 GPU 生成的 mip 层数（1 = 不需要生成）。
     */
    private static int generateMipLevels(Texture tex, int vkFormat,
            int w, int h, int depth, int viewType, int[] mipSizes) {
        if (mipSizes != null) {
            return 1;
        }
        Texture.MinFilter minFilter = tex.getMinFilter();
        if (minFilter == null || !minFilter.usesMipMapLevels()) {
            return 1;
        }
        if (!VkFormats.canGenerateMipmaps(vkFormat)) {
            return 1;
        }
        int levelDepth = (viewType == VK_IMAGE_VIEW_TYPE_3D) ? depth : 1;
        return VkFormats.fullMipLevels(w, h, levelDepth);
    }

    private static int viewTypeFor(Texture.Type type) {
        if (type == null) {
            return VK_IMAGE_VIEW_TYPE_2D;
        }
        switch (type) {
            case CubeMap:
                return VK_IMAGE_VIEW_TYPE_CUBE;
            case ThreeDimensional:
                return VK_IMAGE_VIEW_TYPE_3D;
            case TwoDimensionalArray:
                return VK_IMAGE_VIEW_TYPE_2D_ARRAY;
            case TwoDimensional:
            default:
                return VK_IMAGE_VIEW_TYPE_2D;
        }
    }

    private static int[] uploadedMipSizes(Image img) {
        try {
            int[] sizes = img.getMipMapSizes();
            return (sizes != null && sizes.length > 0) ? sizes : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean needsColorConversion(Image.Format format) {
        return format == Image.Format.RGB8 || format == Image.Format.BGR8
                || format == Image.Format.ABGR8 || format == Image.Format.ARGB8;
    }

    private ByteBuffer convertSlice(Image.Format format, ByteBuffer data, int pixelCount) {
        switch (format) {
            case RGB8:
                return convert24BitToRGBA8(data, pixelCount, false);
            case BGR8:
                return convert24BitToRGBA8(data, pixelCount, true);
            case ABGR8:
                return convertABGR8ToRGBA8(data, pixelCount);
            case ARGB8:
                return convertARGB8ToRGBA8(data, pixelCount);
            default:
                return data;
        }
    }

    private ByteBuffer convertABGR8ToRGBA8(ByteBuffer src, int pixelCount) {
        ByteBuffer dst = getConvertBuffer(pixelCount * 4);
        dst.clear();
        ByteBuffer s = src.duplicate();
        s.position(0);
        for (int i = 0; i < pixelCount; i++) {
            byte a = s.get();
            byte b = s.get();
            byte g = s.get();
            byte r = s.get();
            dst.put(r);
            dst.put(g);
            dst.put(b);
            dst.put(a);
        }
        dst.position(0).limit(pixelCount * 4);
        return dst;
    }

    private ByteBuffer convertARGB8ToRGBA8(ByteBuffer src, int pixelCount) {
        ByteBuffer dst = getConvertBuffer(pixelCount * 4);
        dst.clear();
        ByteBuffer s = src.duplicate();
        s.position(0);
        for (int i = 0; i < pixelCount; i++) {
            byte a = s.get();
            byte r = s.get();
            byte g = s.get();
            byte b = s.get();
            dst.put(r);
            dst.put(g);
            dst.put(b);
            dst.put(a);
        }
        dst.position(0).limit(pixelCount * 4);
        return dst;
    }

    private ByteBuffer convert24BitToRGBA8(ByteBuffer src, int pixelCount, boolean swapRB) {
        ByteBuffer dst = getConvertBuffer(pixelCount * 4);
        dst.clear();
        ByteBuffer s = src.duplicate();
        s.position(0);
        for (int i = 0; i < pixelCount; i++) {
            byte b1 = s.get();
            byte b2 = s.get();
            byte b3 = s.get();
            if (swapRB) {
                dst.put(b3);
                dst.put(b2);
                dst.put(b1);
            } else {
                dst.put(b1);
                dst.put(b2);
                dst.put(b3);
            }
            dst.put((byte) 0xFF);
        }
        dst.flip();
        return dst;
    }

    private ByteBuffer getConvertBuffer(int requiredBytes) {
        if (convertBuffer == null || convertBuffer.capacity() < requiredBytes) {
            convertBuffer = ByteBuffer.allocateDirect(requiredBytes);
        }
        return convertBuffer;
    }

    public void destroyCachedTextures() {
        if (textureCache.isEmpty()) {
            return;
        }
        for (VkTexture t : textureCache.values()) {
            if (t != null && t != whiteTex) {
                rf.destroyTexture(t);
            }
        }
        textureCache.clear();
        convertBuffer = null;
    }

    public void invalidate(Texture tex) {
        if (tex == null) {
            return;
        }
        VkTexture old = textureCache.remove(tex);
        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureManager] Invalidate called for tex: " + tex.getName()
                    + " | Old VkTexture is: " + (old != null ? "Found" : "Null"));
        }
        if (old != null && old != whiteTex) {
            deferDestroyTexture(old);
        }
    }

    public void invalidateByImage(Image image) {
        if (image == null || textureCache.isEmpty()) {
            return;
        }
        java.util.Iterator<Map.Entry<Texture, VkTexture>> it = textureCache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Texture, VkTexture> e = it.next();
            if (e.getKey().getImage() == image) {
                VkTexture vkTex = e.getValue();
                if (vkTex != null && vkTex != whiteTex) {
                    deferDestroyTexture(vkTex);
                }
                it.remove();
            }
        }
    }

    private void deferDestroyTexture(VkTexture t) {
        if (t == null || t == whiteTex) {
            return;
        }
        if (deferredReleaseQueue == null || frameIndexSupplier == null) {
            rf.destroyTexture(t);
            return;
        }
        int currentSlot = frameIndexSupplier.getAsInt();
        if (VkDebugFlags.TRACE_VULKAN_LIFECYCLE && LOGGER.isLoggable(Level.INFO)) {
            LOGGER.info("[VulkanDebug] [TextureManager] Deferring destroy for image handle: "
                    + t.image + " to frameSlot: " + currentSlot);
        }
        deferredReleaseQueue.enqueue(currentSlot, () -> rf.destroyTexture(t));
    }
}
