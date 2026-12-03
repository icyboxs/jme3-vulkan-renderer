package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.resource.manager.VertexDataConverter;
import com.jme3.scene.VertexBuffer;
import org.junit.jupiter.api.Test;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CPU-only 回归测试：顶点数据 → 紧密 float32 的转换（交错/共享缓冲、格式、归一化）。
 */
class VertexDataConverterTest {

    private static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private static VertexBuffer buffer(VertexBuffer.Type type, int components,
            VertexBuffer.Format format, Buffer data) {
        VertexBuffer vb = new VertexBuffer(type);
        vb.setupData(VertexBuffer.Usage.Static, components, format, data);
        return vb;
    }

    private static float[] floats(Buffer buffer) {
        FloatBuffer fb = (buffer instanceof FloatBuffer)
                ? (FloatBuffer) buffer
                : ((ByteBuffer) buffer).asFloatBuffer();
        float[] result = new float[fb.limit()];
        for (int i = 0; i < result.length; i++) {
            result[i] = fb.get(i);
        }
        return result;
    }

    @Test
    void tightFloatDataIsReused() {
        FloatBuffer data = direct(6 * 4).asFloatBuffer();
        data.put(new float[]{1, 2, 3, 4, 5, 6}).flip();

        VertexBuffer vb = buffer(VertexBuffer.Type.Position, 3, VertexBuffer.Format.Float, data);
        VertexDataConverter.Result r =
                VertexDataConverter.convert(vb, VertexBuffer.Type.Position, null, 0);

        assertNotNull(r);
        assertFalse(r.allocated, "tight float data must not be re-allocated");
        assertEquals(24, r.bytes);
        assertEquals(6, ((FloatBuffer) r.data).remaining());
    }

    @Test
    void interleavedFloatAttributesAreExtracted() {
        // 2 个顶点，stride = 32 字节：position(12) + normal(12) + padding(8)
        ByteBuffer block = direct(2 * 32);
        block.putFloat(0, 1f).putFloat(4, 2f).putFloat(8, 3f);
        block.putFloat(12, 0f).putFloat(16, 1f).putFloat(20, 0f);
        block.putFloat(32, 4f).putFloat(36, 5f).putFloat(40, 6f);
        block.putFloat(44, 0f).putFloat(48, 0f).putFloat(52, 1f);

        VertexBuffer positions = buffer(VertexBuffer.Type.Position, 3,
                VertexBuffer.Format.Float, block);
        positions.setStride(32);
        positions.setOffset(0);

        VertexDataConverter.Result r =
                VertexDataConverter.convert(positions, VertexBuffer.Type.Position, null, 0);

        assertNotNull(r);
        assertTrue(r.allocated);
        assertEquals(2 * 3 * 4, r.bytes);
        assertEquals("[1.0, 2.0, 3.0, 4.0, 5.0, 6.0]",
                java.util.Arrays.toString(floats(r.data)));
    }

    @Test
    void normalizedUnsignedByteColorBecomesUnitRange() {
        ByteBuffer data = direct(4);
        data.put(0, (byte) 0x00).put(1, (byte) 0x80).put(2, (byte) 0xFF).put(3, (byte) 0xFF);

        VertexBuffer color = buffer(VertexBuffer.Type.Color, 4,
                VertexBuffer.Format.UnsignedByte, data);
        VertexDataConverter.Result r =
                VertexDataConverter.convert(color, VertexBuffer.Type.Color, null, 0);

        assertNotNull(r);
        float[] v = floats(r.data);
        assertEquals(0f, v[0], 1e-6f);
        assertEquals(128f / 255f, v[1], 1e-6f);
        assertEquals(1f, v[2], 1e-6f);
        assertEquals(1f, v[3], 1e-6f);
    }

    @Test
    void normalizedSignedByteKeepsNegativeValues() {
        ByteBuffer data = direct(4);
        data.put(0, (byte) 0x00).put(1, (byte) 0x7F).put(2, (byte) 0x80).put(3, (byte) 0xFF);

        VertexBuffer normal = buffer(VertexBuffer.Type.Normal, 4, VertexBuffer.Format.Byte, data);
        normal.setNormalized(true);
        VertexDataConverter.Result r =
                VertexDataConverter.convert(normal, VertexBuffer.Type.Normal, null, 0);

        assertNotNull(r);
        float[] v = floats(r.data);
        assertEquals(0f, v[0], 1e-6f);
        assertEquals(1f, v[1], 1e-6f);
        assertEquals(-1f, v[2], 1e-6f);
        assertEquals(-1f / 127f, v[3], 1e-6f);
    }

    @Test
    void halfAndDoubleFormatsConvertToFloat() {
        // Half 顶点数据在 jME 中以字节缓冲承载（componentSize = 2）。
        ByteBuffer halfData = direct(4 * 2);
        halfData.putShort(0, (short) 0x3C00)
                .putShort(2, (short) 0xC000)
                .putShort(4, (short) 0x0000)
                .putShort(6, (short) 0x3800);
        VertexBuffer half = buffer(VertexBuffer.Type.TexCoord, 2, VertexBuffer.Format.Half, halfData);

        VertexDataConverter.Result hr =
                VertexDataConverter.convert(half, VertexBuffer.Type.TexCoord, null, 0);
        assertNotNull(hr);
        assertEquals("[1.0, -2.0, 0.0, 0.5]", java.util.Arrays.toString(floats(hr.data)));

        DoubleBuffer doubleData = direct(2 * 8).asDoubleBuffer();
        doubleData.put(new double[]{1.5, -2.25});
        doubleData.flip();
        VertexBuffer dbl = buffer(VertexBuffer.Type.Position, 1, VertexBuffer.Format.Double, doubleData);

        VertexDataConverter.Result dr =
                VertexDataConverter.convert(dbl, VertexBuffer.Type.Position, null, 0);
        assertNotNull(dr);
        assertEquals("[1.5, -2.25]", java.util.Arrays.toString(floats(dr.data)));
    }

    @Test
    void interleavedDataBlockIsUsedWhenAttributeDataWasCleared() {
        // Mesh.setInterleaved() 的行为：属性自身 data 置空，数据在 Type.InterleavedData 里。
        ByteBuffer block = direct(2 * 12);
        block.putFloat(0, 1f).putFloat(4, 2f).putFloat(8, 3f);
        block.putFloat(12, 4f).putFloat(16, 5f).putFloat(20, 6f);

        Buffer dummy = direct(2 * 12).asFloatBuffer();
        VertexBuffer positions = buffer(VertexBuffer.Type.Position, 3,
                VertexBuffer.Format.Float, dummy);
        positions.setStride(12);
        positions.setOffset(0);
        positions.updateData(null);

        VertexBuffer interleaved = buffer(VertexBuffer.Type.InterleavedData, 1,
                VertexBuffer.Format.UnsignedByte, block);

        VertexDataConverter.Result r = VertexDataConverter.convert(
                positions, VertexBuffer.Type.Position, interleaved, 2);

        assertNotNull(r);
        assertTrue(r.allocated);
        assertEquals("[1.0, 2.0, 3.0, 4.0, 5.0, 6.0]",
                java.util.Arrays.toString(floats(r.data)));
    }

    @Test
    void missingDataYieldsNull() {
        VertexBuffer vb = new VertexBuffer(VertexBuffer.Type.Position);
        assertNull(VertexDataConverter.convert(vb, VertexBuffer.Type.Position, null, 0));
        assertNull(VertexDataConverter.convert(null, VertexBuffer.Type.Position, null, 0));
    }

    private static float[] readFloats(VertexBuffer vb) {
        FloatBuffer fb = (FloatBuffer) vb.getData();
        float[] result = new float[fb.limit()];
        for (int i = 0; i < result.length; i++) {
            result[i] = fb.get(i);
        }
        return result;
    }

    @Test
    @SuppressWarnings("deprecation")
    void meshSetInterleavedRoundTrips() {
        com.jme3.scene.shape.Box box = new com.jme3.scene.shape.Box(1f, 2f, 3f);
        float[] expectedPosition = readFloats(box.getBuffer(VertexBuffer.Type.Position));
        float[] expectedTexCoord = readFloats(box.getBuffer(VertexBuffer.Type.TexCoord));
        int vertexCount = box.getVertexCount();

        box.setInterleaved();

        VertexBuffer interleaved = box.getBuffer(VertexBuffer.Type.InterleavedData);
        assertNotNull(interleaved, "setInterleaved() must create an InterleavedData buffer");

        VertexDataConverter.Result positions = VertexDataConverter.convert(
                box.getBuffer(VertexBuffer.Type.Position),
                VertexBuffer.Type.Position, interleaved, vertexCount);
        assertNotNull(positions);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                expectedPosition, floats(positions.data), 1e-6f);

        VertexDataConverter.Result texCoords = VertexDataConverter.convert(
                box.getBuffer(VertexBuffer.Type.TexCoord),
                VertexBuffer.Type.TexCoord, interleaved, vertexCount);
        assertNotNull(texCoords);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                expectedTexCoord, floats(texCoords.data), 1e-6f);
    }
}
