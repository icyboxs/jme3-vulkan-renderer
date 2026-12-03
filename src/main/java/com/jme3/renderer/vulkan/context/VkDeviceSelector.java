package com.jme3.renderer.vulkan.context;

import com.jme3.renderer.vulkan.VkDebugFlags;
import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Locale;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.EXTDebugUtils.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;

import org.lwjgl.vulkan.KHRDynamicRendering;

/**
 * Vulkan 物理/逻辑设备选择器。
 * 负责物理设备评分选择、设备扩展检查、队列族查找及深度格式探测。
 * 从 VkContext 中拆分出的独立职责。
 */
final class VkDeviceSelector {

    private static final Logger LOGGER = Logger.getLogger(VkDeviceSelector.class.getName());

    private VkDeviceSelector() {}

    static VkPhysicalDevice selectPhysicalDevice(VkInstance instance, long surface,
            PointerBuffer pDevs, int devCount) {
        String requested = VulkanRuntimeOptions.requestedDevice();
        VkPhysicalDevice best = null;
        int bestScore = -1;

        for (int i = 0; i < devCount; i++) {
            VkPhysicalDevice dev = new VkPhysicalDevice(pDevs.get(i), instance);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc();
            vkGetPhysicalDeviceProperties(dev, props);
            int type = props.deviceType();
            String name = props.deviceNameString();
            boolean usable = hasGraphicsAndPresent(dev, surface);

            // 显式选择（-Djme3.vulkan.device）优先：索引或名称子串匹配，
            // 仍要求 graphics+present，否则回退到下面的评分逻辑。
            if (requested != null && usable && matchesRequested(requested, i, name, devCount)) {
                LOGGER.info("[Vulkan] Using requested physical device #" + i + ": " + name);
                props.free();
                return dev;
            }

            int score;
            if (type == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) {
                score = 3;
            } else if (type == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) {
                score = 2;
            } else {
                score = 1;
            }

            if (score > bestScore && usable) {
                bestScore = score;
                best = dev;
                if (VkDebugFlags.VK_CONTEXT_INIT_LOG) {
                    LOGGER.info("[Vulkan] Physical device #" + i + ": score=" + score
                            + " type=" + type + " name=" + name);
                }
            }
            props.free();
        }

        if (requested != null) {
            LOGGER.warning("[Vulkan] Requested physical device '" + requested
                    + "' not found (or missing graphics+present); falling back to automatic selection");
        }

        if (best != null) {
            return best;
        }
        throw new RuntimeException("No suitable physical device found "
                + "(need graphics + present queue family)");
    }

    /**
     * 判断该设备是否就是 {@code jme3.vulkan.device} 请求的设备。
     *
     * <p>请求值为数字且小于设备总数时按枚举索引匹配；否则按名称做大小写不敏感的
     * 双向子串匹配（Windows 的驱动描述名与 Vulkan 设备名偶尔有 {@code (R)}、
     * {@code (TM)} 等差异，双向包含能覆盖绝大多数情况）。这样 {@code 1} 表示索引，
     * 而 {@code 3070} 这类型号数字仍然按名称匹配。</p>
     *
     * @param requested 属性值，{@code null} 或空白表示未请求
     * @param index     设备在 {@code vkEnumeratePhysicalDevices} 结果中的索引
     * @param name      设备名（{@code vkGetPhysicalDeviceProperties().deviceName}）
     * @param deviceCount {@code vkEnumeratePhysicalDevices} 返回的设备总数
     * @return true 表示匹配
     */
    static boolean matchesRequested(String requested, int index, String name, int deviceCount) {
        if (requested == null) {
            return false;
        }
        String query = requested.trim();
        if (query.isEmpty()) {
            return false;
        }
        if (isAllDigits(query)) {
            int parsed = parseIndexOrNegative(query);
            if (parsed >= 0 && parsed < deviceCount) {
                return parsed == index;
            }
            // 超出设备总数的数字按型号名继续匹配（例如 "3070"）
        }
        if (name == null) {
            return false;
        }
        String needle = query.toLowerCase(Locale.ROOT);
        String haystack = name.toLowerCase(Locale.ROOT);
        return !haystack.isEmpty() && (haystack.contains(needle) || needle.contains(haystack));
    }

    private static int parseIndexOrNegative(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static boolean isAllDigits(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static void requireDeviceExtension(VkPhysicalDevice phys, String extensionName) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.ints(0);
            int err = vkEnumerateDeviceExtensionProperties(phys, (java.nio.ByteBuffer) null, pCount, null);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkEnumerateDeviceExtensionProperties(count) failed: " + err);
            }

            int count = pCount.get(0);
            if (count <= 0) {
                throw new RuntimeException("No device extensions reported, required: " + extensionName);
            }
            if (count > 4096) {
                throw new RuntimeException("Unreasonable device extension count: " + count);
            }

            VkExtensionProperties.Buffer exts = VkExtensionProperties.malloc(count);
            try {
                pCount.put(0, count);
                err = vkEnumerateDeviceExtensionProperties(phys, (java.nio.ByteBuffer) null, pCount, exts);
                if (err != VK_SUCCESS) {
                    throw new RuntimeException("vkEnumerateDeviceExtensionProperties(list) failed: " + err);
                }
                int actual = pCount.get(0);
                if (actual < 0 || actual > count) {
                    throw new RuntimeException("Invalid extension count returned: " + actual + ", requested buffer=" + count);
                }
                for (int i = 0; i < actual; i++) {
                    if (extensionName.equals(exts.get(i).extensionNameString())) {
                        return;
                    }
                }
            } finally {
                exts.free();
            }
            throw new RuntimeException("Required device extension not supported: " + extensionName);
        }
    }

    static int selectDepthFormat(VkPhysicalDevice phys) {
        int[] candidates = {
            VK_FORMAT_D24_UNORM_S8_UINT,
            VK_FORMAT_D32_SFLOAT_S8_UINT,
            VK_FORMAT_D32_SFLOAT,
            VK_FORMAT_D16_UNORM
        };
        for (int fmt : candidates) {
            VkFormatProperties fp = VkFormatProperties.calloc();
            vkGetPhysicalDeviceFormatProperties(phys, fmt, fp);
            boolean supported = (fp.optimalTilingFeatures()
                    & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0;
            fp.free();
            if (supported) {
                return fmt;
            }
        }
        throw new RuntimeException("No supported depth format found on physical device");
    }

    static int findQueueFamilyIndex(VkPhysicalDevice phys, long surface) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(phys, pCount, null);
            int count = pCount.get(0);
            if (count <= 0) {
                throw new RuntimeException("No queue families found");
            }

            VkQueueFamilyProperties.Buffer qProps = VkQueueFamilyProperties.calloc(count, stack);
            vkGetPhysicalDeviceQueueFamilyProperties(phys, pCount, qProps);

            Integer fallbackGraphicsOnly = null;

            for (int i = 0; i < count; i++) {
                boolean graphics = (qProps.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0;

                IntBuffer pPresent = stack.ints(VK_FALSE);
                int err = vkGetPhysicalDeviceSurfaceSupportKHR(phys, i, surface, pPresent);
                if (err != VK_SUCCESS) {
                    throw new RuntimeException("vkGetPhysicalDeviceSurfaceSupportKHR failed: " + err + ", family=" + i);
                }
                boolean present = pPresent.get(0) == VK_TRUE;

                if (graphics && present) {
                    return i;
                }
                if (graphics && fallbackGraphicsOnly == null) {
                    fallbackGraphicsOnly = i;
                }
            }

            if (fallbackGraphicsOnly != null) {
                throw new RuntimeException("Found graphics queue family=" + fallbackGraphicsOnly
                        + " but no unified graphics+present family. Current backend requires unified family.");
            }
            throw new RuntimeException("No suitable graphics queue family found.");
        }
    }

    private static boolean hasGraphicsAndPresent(VkPhysicalDevice dev, long surface) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pCount = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(dev, pCount, null);
            int count = pCount.get(0);
            if (count <= 0) {
                return false;
            }

            VkQueueFamilyProperties.Buffer qps = VkQueueFamilyProperties.calloc(count, stack);
            vkGetPhysicalDeviceQueueFamilyProperties(dev, pCount, qps);

            for (int i = 0; i < count; i++) {
                if ((qps.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
                    IntBuffer pPresent = stack.ints(VK_FALSE);
                    int err = vkGetPhysicalDeviceSurfaceSupportKHR(dev, i, surface, pPresent);
                    if (err == VK_SUCCESS && pPresent.get(0) == VK_TRUE) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
