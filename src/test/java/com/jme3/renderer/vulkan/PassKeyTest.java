package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.pipeline.PassKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;

/**
 * CPU-only 回归测试：MRT 每个颜色附件的格式必须参与 PassKey 判等。
 */
class PassKeyTest {

    @Test
    void colorFormatsArePerAttachment() {
        PassKey key = new PassKey(
                new int[]{VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16G16B16A16_SFLOAT},
                VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT);

        assertEquals(2, key.colorCount);
        assertEquals(VK_FORMAT_R8G8B8A8_UNORM, key.getColorFormat(0));
        assertEquals(VK_FORMAT_R16G16B16A16_SFLOAT, key.getColorFormat(1));
        assertEquals(VK_FORMAT_UNDEFINED, key.getColorFormat(5));
    }

    @Test
    void orderAndValuesOfColorFormatsMatter() {
        PassKey a = new PassKey(
                new int[]{VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16G16B16A16_SFLOAT},
                VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT);
        PassKey b = new PassKey(
                new int[]{VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R8G8B8A8_UNORM},
                VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT);
        PassKey c = new PassKey(1, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_UNDEFINED,
                VK_SAMPLE_COUNT_1_BIT);

        assertNotEquals(a, b, "attachment order must be part of the key");
        assertNotEquals(a, c, "attachment count must be part of the key");
        assertEquals(a, new PassKey(
                new int[]{VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16G16B16A16_SFLOAT},
                VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT));
    }

    @Test
    void singleFormatConstructorRepeats() {
        PassKey key = new PassKey(3, VK_FORMAT_R8G8B8A8_UNORM,
                VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT);
        assertEquals(3, key.colorCount);
        assertEquals(VK_FORMAT_R8G8B8A8_UNORM, key.getColorFormat(2));

        PassKey depthOnly = new PassKey(0, 0, VK_FORMAT_UNDEFINED, VK_SAMPLE_COUNT_1_BIT);
        assertEquals(0, depthOnly.colorCount);
    }
}
