package com.jme3.renderer.vulkan.shader;

import com.jme3.renderer.vulkan.resource.VkUboLayout;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Uniform 数据打包工具
 *
 * <p>从 {@link com.jme3.renderer.vulkan.cmd.DrawCmdBuilder} 中抽取，负责将 jME3 的各种数学类型
 * （Vector2f/3f/4f、Matrix3f/4f、ColorRGBA 等）序列化为 float[] 数组，
 * 以便写入 UBO 缓冲区。</p>
 *
 * <p>矩阵类型按列主序（column-major）写入，与 GLSL/Vulkan 的默认布局一致。</p>
 *
 * <p>{@link #writeUboField} 进一步按 SPIR-V 反射出的 std140 元数据重排数组：
 * std140 下 {@code float[]}/{@code vec2[]}/{@code vec3[]} 的元素步长会被补齐到 16 字节，
 * 而 jME3 的 {@code Uniform.multiData} 是紧密排列的，因此必须按 {@code arrayStride} 展开。</p>
 */
public final class UboDataPacker {

    private UboDataPacker() {
    }

    /**
     * 按反射布局写入一个 UBO 成员。
     *
     * @param field        反射出的成员布局
     * @param value        {@code Uniform.getValue()}，可能为 null（数组类型只写 multiData）
     * @param multiData    {@code Uniform.getMultiData()}
     * @param data         目标 float 数组
     * @param offsetFloats 写入起始位置（以 float 为单位）
     */
    public static void writeUboField(VkUboLayout.UboField field, Object value, FloatBuffer multiData,
            float[] data, int offsetFloats) {
        Object payload = (value != null) ? value : multiData;
        if (payload == null) {
            return;
        }
        if (payload instanceof FloatBuffer) {
            writeBuffer((FloatBuffer) payload, field, data, offsetFloats);
        } else if (payload instanceof IntBuffer) {
            writeIntBuffer((IntBuffer) payload, field, data, offsetFloats);
        } else {
            writeValToFloatArray(payload, data, offsetFloats);
        }
    }

    private static boolean hasArrayLayout(VkUboLayout.UboField field) {
        // 元数据缺失时（vecSize=1/columns=1/arraySize=1/stride=0）退回紧密拷贝。
        return field.vecSize > 1 || field.columns > 1
                || field.arraySize > 1 || field.arrayStride > 0;
    }

    private static void writeBuffer(FloatBuffer buffer, VkUboLayout.UboField field,
            float[] data, int offsetFloats) {
        if (!hasArrayLayout(field)) {
            // 标量/单矩阵（或反射元数据缺失）：保持旧的紧密拷贝行为。
            int pos = buffer.position();
            int len = Math.min(buffer.remaining(), data.length - offsetFloats);
            for (int i = 0; i < len; i++) {
                data[offsetFloats + i] = buffer.get(pos + i);
            }
            return;
        }
        int pos = buffer.position();
        int elementFloats = Math.max(1, field.vecSize * field.columns);
        int elements = Math.min(field.arraySize, buffer.remaining() / elementFloats);
        int strideFloats = (field.arrayStride > 0) ? field.arrayStride / 4 : elementFloats;
        for (int element = 0; element < elements; element++) {
            int src = pos + element * elementFloats;
            int dst = offsetFloats + element * strideFloats;
            for (int column = 0; column < field.columns; column++) {
                int dstColumn = dst + ((field.columns > 1) ? column * 4 : 0);
                int srcColumn = src + column * field.vecSize;
                for (int row = 0; row < field.vecSize; row++) {
                    int target = dstColumn + row;
                    if (target >= 0 && target < data.length) {
                        data[target] = buffer.get(srcColumn + row);
                    }
                }
            }
        }
    }

    private static void writeIntBuffer(IntBuffer buffer, VkUboLayout.UboField field,
            float[] data, int offsetFloats) {
        if (!hasArrayLayout(field)) {
            int pos = buffer.position();
            int len = Math.min(buffer.remaining(), data.length - offsetFloats);
            for (int i = 0; i < len; i++) {
                data[offsetFloats + i] = Float.intBitsToFloat(buffer.get(pos + i));
            }
            return;
        }
        int pos = buffer.position();
        int elementFloats = Math.max(1, field.vecSize * field.columns);
        int elements = Math.min(field.arraySize, buffer.remaining() / elementFloats);
        int strideFloats = (field.arrayStride > 0) ? field.arrayStride / 4 : elementFloats;
        for (int element = 0; element < elements; element++) {
            int src = pos + element * elementFloats;
            int dst = offsetFloats + element * strideFloats;
            for (int column = 0; column < field.columns; column++) {
                int dstColumn = dst + ((field.columns > 1) ? column * 4 : 0);
                int srcColumn = src + column * field.vecSize;
                for (int row = 0; row < field.vecSize; row++) {
                    int target = dstColumn + row;
                    if (target >= 0 && target < data.length) {
                        data[target] = Float.intBitsToFloat(buffer.get(srcColumn + row));
                    }
                }
            }
        }
    }

    /**
     * 将任意 jME3 数学类型的值写入 float 数组的指定偏移位置。
     *
     * <p>支持的类型：Float、Integer、Boolean、Vector2f/3f/4f、ColorRGBA、
     * Matrix4f、Matrix3f、FloatBuffer、IntBuffer。
     * 矩阵按列主序写入（m00, m10, m20, m30, m01, ...）。
     *
     * @param val 要写入的值
     * @param data 目标 float 数组
     * @param offset 写入起始位置（以 float 为单位）
     */
    public static void writeValToFloatArray(Object val, float[] data, int offset) {
        if (val instanceof Float && offset < data.length) {
            data[offset] = (Float) val;
        } else if (val instanceof Integer && offset < data.length) {
            data[offset] = Float.intBitsToFloat((Integer) val);
        } else if (val instanceof Boolean && offset < data.length) {
            data[offset] = Float.intBitsToFloat(((Boolean) val) ? 1 : 0);
        } else if (val instanceof com.jme3.math.Vector2f && offset + 1 < data.length) {
            com.jme3.math.Vector2f v = (com.jme3.math.Vector2f) val;
            data[offset] = v.x;
            data[offset + 1] = v.y;
        } else if (val instanceof com.jme3.math.Vector3f && offset + 2 < data.length) {
            com.jme3.math.Vector3f v = (com.jme3.math.Vector3f) val;
            data[offset] = v.x;
            data[offset + 1] = v.y;
            data[offset + 2] = v.z;
        } else if (val instanceof com.jme3.math.Vector4f && offset + 3 < data.length) {
            com.jme3.math.Vector4f v = (com.jme3.math.Vector4f) val;
            data[offset] = v.x;
            data[offset + 1] = v.y;
            data[offset + 2] = v.z;
            data[offset + 3] = v.w;
        } else if (val instanceof com.jme3.math.ColorRGBA && offset + 3 < data.length) {
            com.jme3.math.ColorRGBA c = (com.jme3.math.ColorRGBA) val;
            data[offset] = c.r;
            data[offset + 1] = c.g;
            data[offset + 2] = c.b;
            data[offset + 3] = c.a;
        } else if (val instanceof com.jme3.math.Matrix4f && offset + 15 < data.length) {
            com.jme3.math.Matrix4f m = (com.jme3.math.Matrix4f) val;
            data[offset] = m.m00;
            data[offset + 1] = m.m10;
            data[offset + 2] = m.m20;
            data[offset + 3] = m.m30;
            data[offset + 4] = m.m01;
            data[offset + 5] = m.m11;
            data[offset + 6] = m.m21;
            data[offset + 7] = m.m31;
            data[offset + 8] = m.m02;
            data[offset + 9] = m.m12;
            data[offset + 10] = m.m22;
            data[offset + 11] = m.m32;
            data[offset + 12] = m.m03;
            data[offset + 13] = m.m13;
            data[offset + 14] = m.m23;
            data[offset + 15] = m.m33;
        } else if (val instanceof com.jme3.math.Matrix3f && offset + 11 < data.length) {
            com.jme3.math.Matrix3f m = (com.jme3.math.Matrix3f) val;
            data[offset] = m.get(0, 0);
            data[offset + 1] = m.get(1, 0);
            data[offset + 2] = m.get(2, 0);
            data[offset + 4] = m.get(0, 1);
            data[offset + 5] = m.get(1, 1);
            data[offset + 6] = m.get(2, 1);
            data[offset + 8] = m.get(0, 2);
            data[offset + 9] = m.get(1, 2);
            data[offset + 10] = m.get(2, 2);
        } else if (val instanceof java.nio.FloatBuffer) {
            java.nio.FloatBuffer fb = (java.nio.FloatBuffer) val;
            int pos = fb.position();
            int len = Math.min(fb.remaining(), data.length - offset);
            for (int i = 0; i < len; i++) {
                data[offset + i] = fb.get(pos + i);
            }
        } else if (val instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer ib = (java.nio.IntBuffer) val;
            int pos = ib.position();
            int len = Math.min(ib.remaining(), data.length - offset);
            for (int i = 0; i < len; i++) {
                data[offset + i] = Float.intBitsToFloat(ib.get(pos + i));
            }
        }
    }
}
