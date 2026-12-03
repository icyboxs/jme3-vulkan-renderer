package com.jme3.renderer.vulkan.context;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code -Djme3.vulkan.device} 的匹配规则（纯字符串逻辑，不创建 Vulkan 上下文）。
 */
class VkDeviceSelectorTest {

    @Test
    void missingRequestNeverMatches() {
        assertFalse(VkDeviceSelector.matchesRequested(null, 0, "NVIDIA GeForce RTX 3060", 2));
        assertFalse(VkDeviceSelector.matchesRequested("", 0, "NVIDIA GeForce RTX 3060", 2));
        assertFalse(VkDeviceSelector.matchesRequested("   ", 0, "NVIDIA GeForce RTX 3060", 2));
    }

    @Test
    void numericRequestMatchesEnumerationIndex() {
        assertTrue(VkDeviceSelector.matchesRequested("1", 1, "Intel(R) Iris(R) Xe Graphics", 2));
        assertFalse(VkDeviceSelector.matchesRequested("1", 0, "Intel(R) Iris(R) Xe Graphics", 2));
        assertTrue(VkDeviceSelector.matchesRequested(" 01 ", 1, "Intel(R) Iris(R) Xe Graphics", 2));
    }

    @Test
    void numericRequestBeyondDeviceCountIsTreatedAsModelNumber() {
        // 双显卡机器上 "3070" 显然是型号，不是索引 3070
        assertTrue(VkDeviceSelector.matchesRequested("3070", 0,
                "NVIDIA GeForce RTX 3070 Ti", 2));
        assertFalse(VkDeviceSelector.matchesRequested("3070", 0,
                "Intel(R) Iris(R) Xe Graphics", 2));
        assertFalse(VkDeviceSelector.matchesRequested("5", 0, "NVIDIA GeForce RTX 3060", 2));
    }

    @Test
    void nameRequestMatchesCaseInsensitiveSubstring() {
        assertTrue(VkDeviceSelector.matchesRequested("rtx 3060", 0,
                "NVIDIA GeForce RTX 3060 Laptop GPU", 2));
        assertTrue(VkDeviceSelector.matchesRequested("INTEL", 1,
                "Intel(R) Iris(R) Xe Graphics", 2));
        assertFalse(VkDeviceSelector.matchesRequested("rtx 4090", 0,
                "NVIDIA GeForce RTX 3060 Laptop GPU", 2));
    }

    @Test
    void nameRequestMatchesWhenDriverNameIsLongerOrShorter() {
        // Windows 驱动描述名比 Vulkan 设备名长（缺 (R)/(TM) 后缀的另一种写法）
        assertTrue(VkDeviceSelector.matchesRequested("NVIDIA GeForce RTX 3060 Laptop GPU", 0,
                "NVIDIA GeForce RTX 3060", 2));
        assertTrue(VkDeviceSelector.matchesRequested("NVIDIA GeForce RTX 3060", 0,
                "NVIDIA GeForce RTX 3060 Laptop GPU", 2));
    }

    @Test
    void blankDeviceNameNeverMatchesNonNumericRequest() {
        assertFalse(VkDeviceSelector.matchesRequested("nvidia", 0, "", 2));
        assertFalse(VkDeviceSelector.matchesRequested("nvidia", 0, null, 2));
    }
}
