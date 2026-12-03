package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.resource.VkUboLayout;
import com.jme3.renderer.vulkan.shader.UboDataPacker;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * std140 数组打包回归测试。
 *
 * <p>jME3 的 {@code Uniform.multiData} 是紧密排列的，而 std140 下
 * {@code float[]}/{@code vec2[]}/{@code vec3[]} 的元素步长会被补齐到 16 字节，
 * {@code mat3[]} 的列步长是 16 字节。这里验证按反射元数据重排后的结果。</p>
 */
class UboPackingTest {

    private static VkUboLayout.UboField field(int offset, int vecSize, int columns,
            int arraySize, int arrayStride) {
        return new VkUboLayout.UboField("test", 0, 0, offset, 0, vecSize, columns, arraySize, arrayStride);
    }

    @Test
    void vec3ArrayUsesSixteenByteStride() {
        float[] out = new float[8];
        FloatBuffer data = FloatBuffer.wrap(new float[] {1, 2, 3, 4, 5, 6});

        UboDataPacker.writeUboField(field(0, 3, 1, 2, 16), data, null, out, 0);

        assertArrayEquals(new float[] {1, 2, 3, 0, 4, 5, 6, 0}, out);
    }

    @Test
    void floatArrayUsesSixteenByteStride() {
        float[] out = new float[12];
        FloatBuffer data = FloatBuffer.wrap(new float[] {1, 2, 3});

        UboDataPacker.writeUboField(field(0, 1, 1, 3, 16), data, null, out, 0);

        assertArrayEquals(new float[] {1, 0, 0, 0, 2, 0, 0, 0, 3, 0, 0, 0}, out);
    }

    @Test
    void matrix4ArrayIsPackedContiguously() {
        float[] input = new float[32];
        for (int i = 0; i < input.length; i++) {
            input[i] = i;
        }
        float[] out = new float[32];

        UboDataPacker.writeUboField(field(0, 4, 4, 2, 64), FloatBuffer.wrap(input), null, out, 0);

        assertArrayEquals(input, out);
    }

    @Test
    void singleMatrix3PadsColumns() {
        float[] out = new float[16];
        FloatBuffer data = FloatBuffer.wrap(new float[] {
                1, 2, 3,
                4, 5, 6,
                7, 8, 9
        });

        UboDataPacker.writeUboField(field(0, 3, 3, 1, 0), data, null, out, 0);

        assertEquals(1f, out[0]);
        assertEquals(2f, out[1]);
        assertEquals(3f, out[2]);
        assertEquals(0f, out[3]);
        assertEquals(4f, out[4]);
        assertEquals(5f, out[5]);
        assertEquals(6f, out[6]);
        assertEquals(0f, out[7]);
        assertEquals(7f, out[8]);
        assertEquals(8f, out[9]);
        assertEquals(9f, out[10]);
    }

    @Test
    void intArrayPreservesBitsWithStride() {
        float[] out = new float[8];
        IntBuffer data = IntBuffer.wrap(new int[] {7, 9});

        UboDataPacker.writeUboField(field(0, 1, 1, 2, 16), data, null, out, 0);

        assertEquals(Float.intBitsToFloat(7), out[0]);
        assertEquals(0f, out[1]);
        assertEquals(Float.intBitsToFloat(9), out[4]);
    }

    @Test
    void missingMetadataFallsBackToTightCopy() {
        float[] out = new float[16];
        FloatBuffer data = FloatBuffer.wrap(new float[] {1, 2, 3, 4});

        UboDataPacker.writeUboField(field(4, 1, 1, 1, 0), data, null, out, 4);

        assertEquals(0f, out[0]);
        assertEquals(1f, out[4]);
        assertEquals(2f, out[5]);
        assertEquals(3f, out[6]);
        assertEquals(4f, out[7]);
    }
}
