package com.jme3.renderer.vulkan.swapchain;

import com.jme3.renderer.vulkan.resource.VkDepthResources;
import com.jme3.renderer.vulkan.resource.VkResourceFactory;
import com.jme3.renderer.vulkan.context.VkContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

public final class VulkanSwapchain {

    private static final Logger LOGGER = Logger.getLogger(VulkanSwapchain.class.getName());

    private final VkContext vk;
    private final VkResourceFactory rf;
    private final boolean vsync; // 新增 vsync 状态
    private int colorFormat; // [新增记录格式]
    
    private long swapchain;
    private long[] images;
    private long[] imageViews;
    /** recreate 时实际选定的 present mode（bench env-anchor / 诊断用）。 */
    private int presentMode = VK_PRESENT_MODE_FIFO_KHR;

    private VkDepthResources depth;

    private int width;
    private int height;
    private int[] imageLayouts; 

    private int depthLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    public int getDepthLayout() {
        return depthLayout;
    }

    public void setDepthLayout(int layout) {
        this.depthLayout = layout;
    }

    public int getImageLayout(int i) {
        return imageLayouts != null ? imageLayouts[i] : VK_IMAGE_LAYOUT_UNDEFINED;
    }

    public void setImageLayout(int i, int layout) {
        if (imageLayouts != null) {
            imageLayouts[i] = layout;
        }
    }
    
    public int getColorFormat() {
        return colorFormat;
    }
    
    // 修改构造函数，增加 vsync
    public VulkanSwapchain(VkContext vk, VkResourceFactory rf, boolean vsync) {
        this.vk = vk;
        this.rf = rf;
        this.vsync = vsync;
    }

    public long getSwapchain() {
        return swapchain;
    }

    public int getImageCount() {
        return images != null ? images.length : 0;
    }

    /** recreate 时实际选定的 present mode（VK_PRESENT_MODE_*_KHR）。 */
    public int getPresentMode() {
        return presentMode;
    }

    public long getImage(int i) {
        return images[i];
    }

    public long getImageView(int i) {
        return imageViews[i];
    }

    public long getDepthView() {
        return depth != null ? depth.view : 0L;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void recreate(int w, int h, boolean srgb) {
        this.width = w;
        this.height = h;

        // [新增] 动态决定交换链格式
        this.colorFormat = vk.getColorFormat(srgb);

        // C5：swapchain 参数全部对照 VkSurfaceCapabilitiesKHR（init() 查询一次），
        // 不再硬编码 minImageCount=2 / preTransform=IDENTITY / clipped=false。
        VkSurfaceCapabilitiesKHR caps = vk.surfaceCaps();
        if (caps == null) {
            throw new IllegalStateException("surface capabilities not queried yet");
        }
        int minImages = Math.max(1, caps.minImageCount());
        // A/B 开关：-Djme3.vulkan.swapchainImages=N。默认 = min（C5 §4.3 实测：min→min+1
        // present 2.811→2.767 ms，仅 -1.6% < 20% 阈值 ⇒ 加图不保留；present 成本是窗口化
        // 呈现路径本身的开销，不是图像饥饿——与 0.0.4 版本的 RTS 实测结论一致）。
        int want = Integer.getInteger("jme3.vulkan.swapchainImages", minImages);
        int maxImages = caps.maxImageCount();
        int use = (maxImages == 0) ? want : Math.min(want, Math.max(minImages, maxImages));

        // present mode：显式 -Djme3.vulkan.present 覆盖 > vsync→FIFO > IMMEDIATE→MAILBOX→FIFO。
        // 先于图像数钳制选择（下面的防御性钳制依赖它）。
        int presentMode = vk.choosePresentMode(vsync);

        // 下界钳制：属性给 1/0/负数时不得低于驱动 minImageCount，否则违反
        // VUID-VkSwapchainCreateInfoKHR-presentMode-02839（非 shared 模式）。
        use = Math.max(use, minImages);
        if ((presentMode == VK_PRESENT_MODE_IMMEDIATE_KHR || presentMode == VK_PRESENT_MODE_MAILBOX_KHR)
                && use < 2) {
            // 个别驱动 caps 报 minImageCount=1，但非 FIFO 模式 1 张图没有语义——防御性钳 ≥2。
            use = 2;
        }

        // usage 求交：驱动不授予 TRANSFER_SRC/DST 时，copyFrameBuffer 到主缓冲会失效 ⇒ 显式告警。
        int requestedUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        long grantedUsage = caps.supportedUsageFlags() & (requestedUsage & 0xFFFFFFFFL);
        if ((grantedUsage & (VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT))
                != (VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)) {
            LOGGER.warning("[Vulkan] swapchain imageUsage degraded: requested=0x"
                    + Integer.toHexString(requestedUsage) + " granted=0x"
                    + Long.toHexString(grantedUsage)
                    + " —— copyFrameBuffer/readback 到主目标可能失败");
        }

        // compositeAlpha 必须 ∈ supportedCompositeAlpha（VUID-compositeAlpha-01280）。
        // 桌面/MoltenVK 恒含 OPAQUE；Android surface 可能仅 INHERIT ⇒ 回退最低可用位。
        int compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
        if ((caps.supportedCompositeAlpha() & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) == 0) {
            long supported = caps.supportedCompositeAlpha();
            compositeAlpha = (supported != 0) ? (1 << Integer.numberOfTrailingZeros((int) supported))
                    : VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
            LOGGER.warning("[Vulkan] OPAQUE composite alpha not supported (supported=0x"
                    + Long.toHexString(supported) + "); using 0x" + Integer.toHexString(compositeAlpha));
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSwapchainCreateInfoKHR scCI = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType$Default()
                    .surface(vk.surface())
                    .minImageCount(use)
                    .imageFormat(colorFormat)
                    .imageColorSpace(vk.colorSpace(srgb))
                    .imageUsage((int) grantedUsage)
                    .imageArrayLayers(1)
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    // currentTransform 非 IDENTITY（旋转屏）时 imageExtent/viewport 逻辑尚未适配，
                    // init() 的启动日志会标出；目标机为 IDENTITY。
                    .preTransform(caps.currentTransform())
                    .compositeAlpha(compositeAlpha)
                    .presentMode(presentMode)
                    .clipped(true);

            scCI.imageExtent().set(w, h);

            LongBuffer pSc = stack.mallocLong(1);
            int err = vkCreateSwapchainKHR(vk.device(), scCI, null, pSc);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateSwapchainKHR failed: " + err);
            }
            swapchain = pSc.get(0);
            this.presentMode = presentMode;

            IntBuffer pCount = stack.ints(0);
            vkGetSwapchainImagesKHR(vk.device(), swapchain, pCount, null);

            int count = pCount.get(0);
            LongBuffer pImgs = stack.mallocLong(count);
            vkGetSwapchainImagesKHR(vk.device(), swapchain, pCount, pImgs);

            images = new long[count];
            imageViews = new long[count];

            imageLayouts = new int[count];
            for (int i = 0; i < count; i++) {
                imageLayouts[i] = VK_IMAGE_LAYOUT_UNDEFINED;
            }

            for (int i = 0; i < count; i++) {
                long img = pImgs.get(i);
                images[i] = img;
                imageViews[i] = rf.createImageView(img,colorFormat, VK_IMAGE_ASPECT_COLOR_BIT);
            }

            depth = rf.createDepth(w, h, vk.depthFormat());
        }
        depthLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    }

    public void cleanup() {
        if (imageViews != null) {
            for (long v : imageViews) {
                if (v != 0L) {
                    vkDestroyImageView(vk.device(), v, null);
                }
            }
            imageViews = null;
        }

        if (depth != null) {
            rf.destroyDepth(depth);
            depth = null;
        }

        if (swapchain != 0L) {
            vkDestroySwapchainKHR(vk.device(), swapchain, null);
            swapchain = 0L;
        }

        images = null;
        imageLayouts = null;
        depthLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    }

    public long getDepthImage() {
        return depth != null ? depth.image : 0L;
    }
}