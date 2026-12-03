package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.scene.VertexBuffer;
import org.lwjgl.system.MemoryUtil;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * jME3 顶点数据 → Vulkan 顶点输入（紧密 float32）转换器。
 *
 * <p>Vulkan 后端把顶点输入统一成“每属性一个紧密排布的 float32 缓冲”，
 * 因此这里负责在<b>上传阶段</b>做一次抽取/转换：</p>
 *
 * <ul>
 *   <li><b>交错 / 共享缓冲</b>：按 {@link VertexBuffer#getStride()} /
 *       {@link VertexBuffer#getOffset()} 从数据块中抽取属性；</li>
 *   <li><b>{@code Type.InterleavedData}</b>：jME 的 {@code Mesh.setInterleaved()}
 *       会把各属性数据合并进共享字节块并把属性自身的 data 置空，
 *       此时从该共享块按 stride/offset 抽取；</li>
 *   <li><b>格式转换</b>：Byte/UnsignedByte/Short/UnsignedShort/Int/UnsignedInt/
 *       Half/Double → float32，并按 {@link VertexBuffer#isNormalized()} 归一化；
 *       {@code Color}/{@code BoneWeight} 沿用 jME 惯例默认归一化。</li>
 * </ul>
 *
 * <p>转换结果要么是原始数据（已经是紧密 float32 时，不分配内存），
 * 要么是新分配的紧密 float32 字节块（{@link Result#allocated} 为 true，
 * 调用方负责 {@link MemoryUtil#memFree}）。</p>
 */
public final class VertexDataConverter {

    /** 转换结果。 */
    public static final class Result {

        /** 顶点数据（紧密 float32；或原始 float 缓冲）。 */
        public final Buffer data;
        /** 数据字节数。 */
        public final int bytes;
        /** true 表示 {@link #data} 由本类分配，调用方需要释放。 */
        public final boolean allocated;

        Result(Buffer data, int bytes, boolean allocated) {
            this.data = data;
            this.bytes = bytes;
            this.allocated = allocated;
        }
    }

    private VertexDataConverter() {
    }

    /**
     * 把顶点缓冲转换为紧密 float32。
     *
     * @param vb              属性缓冲（可为 null）
     * @param type            属性类型（用于 Color/BoneWeight 的归一化惯例）
     * @param interleaved     mesh 的 {@code Type.InterleavedData} 缓冲（可为 null）
     * @param fallbackElements 共享块无法推断元素数时使用的顶点数
     * @return 转换结果；数据不可用时返回 null
     */
    public static Result convert(VertexBuffer vb, VertexBuffer.Type type,
            VertexBuffer interleaved, int fallbackElements) {
        if (vb == null) {
            return null;
        }

        int components = vb.getNumComponents();
        VertexBuffer.Format format = vb.getFormat();
        if (components <= 0 || format == null) {
            return null;
        }

        int componentSize = format.getComponentSize();
        int tightStride = components * componentSize;
        int stride = vb.getStride() > 0 ? vb.getStride() : tightStride;
        int sourceOffset = Math.max(0, vb.getOffset());

        Buffer src;
        int elements;

        boolean fromInterleaved = vb.getData() == null
                && vb.getStride() > 0
                && interleaved != null
                && interleaved.getData() != null;

        if (fromInterleaved) {
            src = interleaved.getData();
            elements = fallbackElements > 0 ? fallbackElements : vb.getNumElements();
        } else {
            src = vb.getData();
            if (src == null) {
                return null;
            }
            elements = vb.getNumElements();
            if (stride > tightStride && elements > 0) {
                // 数据自带 stride（属性之间有空隙）时，按缓冲区长度修正元素数。
                int availableBytes = (src instanceof ByteBuffer)
                        ? src.limit()
                        : src.limit() * componentSize;
                int derived = (availableBytes - sourceOffset) / stride;
                if (derived > 0 && derived < elements) {
                    elements = derived;
                }
            }
        }

        if (elements <= 0) {
            return null;
        }

        // 快路径：已经是紧密 float32，直接复用原缓冲（不再 duplicate；position 非 0 时才复制视图）
        if (!fromInterleaved
                && format == VertexBuffer.Format.Float
                && stride == tightStride
                && sourceOffset == 0) {
            Buffer raw = vb.getData();
            if (raw.position() == 0) {
                return new Result(raw, elements * tightStride, false);
            }
            Buffer copy = raw.duplicate();
            copy.clear();
            return new Result(copy, elements * tightStride, false);
        }

        int bytes = elements * components * 4;
        ByteBuffer out = MemoryUtil.memAlloc(bytes);
        try {
            if (format == VertexBuffer.Format.Float) {
                // float32 批量路径：按顶点整行 memcpy，避免逐分量 switch
                int rowBytes = components * 4;
                long outPtr = MemoryUtil.memAddress(out);
                // 读取按“缓冲区基址 + 绝对偏移”，与 readComponent 的绝对索引一致；
                // memAddress(Buffer) 已计入 position，这里要减回去。
                long srcPtr = baseAddress(src);
                if (stride == rowBytes) {
                    if (sourceOffset == 0) {
                        MemoryUtil.memCopy(srcPtr, outPtr, (long) elements * rowBytes);
                    } else {
                        for (int e = 0; e < elements; e++) {
                            MemoryUtil.memCopy(
                                    srcPtr + sourceOffset + (long) e * stride,
                                    outPtr + (long) e * rowBytes,
                                    rowBytes);
                        }
                    }
                } else {
                    for (int e = 0; e < elements; e++) {
                        MemoryUtil.memCopy(
                                srcPtr + sourceOffset + (long) e * stride,
                                outPtr + (long) e * rowBytes,
                                rowBytes);
                    }
                }
            } else {
                boolean normalized = vb.isNormalized()
                        || type == VertexBuffer.Type.Color
                        || type == VertexBuffer.Type.BoneWeight;
                for (int e = 0; e < elements; e++) {
                    int base = sourceOffset + e * stride;
                    for (int c = 0; c < components; c++) {
                        out.putFloat(readComponent(src, format,
                                base + c * componentSize, normalized));
                    }
                }
            }
            out.position(0);
            out.limit(bytes);
        } catch (RuntimeException ex) {
            MemoryUtil.memFree(out);
            throw ex;
        }

        return new Result(out, bytes, true);
    }

    /**
     * 缓冲区“基址”（不含 position）。{@code MemoryUtil.memAddress(Buffer)} 会加上
     * position，而本类的偏移都是相对数据块起点的绝对偏移，因此这里减回去。
     */
    private static long baseAddress(Buffer src) {
        long addr = MemoryUtil.memAddress(src);
        if (src instanceof ByteBuffer) {
            return addr - src.position();
        }
        if (src instanceof FloatBuffer || src instanceof IntBuffer) {
            return addr - (long) src.position() * 4L;
        }
        if (src instanceof ShortBuffer) {
            return addr - (long) src.position() * 2L;
        }
        if (src instanceof DoubleBuffer) {
            return addr - (long) src.position() * 8L;
        }
        return addr;
    }

    /**
     * 从原始缓冲的指定字节位置读取一个分量并转换为 float。
     *
     * <p>jME3 的交错/打包数据通常是 {@link ByteBuffer}，而属性格式仍可能是
     * Float/Short/Int/Double，因此这里按“格式 + 字节偏移”读取。</p>
     */
    static float readComponent(Buffer src, VertexBuffer.Format format,
            int bytePos, boolean normalized) {
        if (src instanceof ByteBuffer) {
            ByteBuffer bb = (ByteBuffer) src;
            switch (format) {
                case Float:
                    return bb.getFloat(bytePos);
                case Double:
                    return (float) bb.getDouble(bytePos);
                case Half:
                    return halfToFloat(bb.getShort(bytePos));
                case Byte: {
                    int v = bb.get(bytePos);
                    return normalized ? Math.max(v / 127f, -1f) : v;
                }
                case UnsignedByte: {
                    int v = bb.get(bytePos) & 0xFF;
                    return normalized ? (v / 255f) : v;
                }
                case Short: {
                    int v = bb.getShort(bytePos);
                    return normalized ? Math.max(v / 32767f, -1f) : v;
                }
                case UnsignedShort: {
                    int v = bb.getShort(bytePos) & 0xFFFF;
                    return normalized ? (v / 65535f) : v;
                }
                case Int: {
                    int v = bb.getInt(bytePos);
                    return normalized ? Math.max(v / 2147483647f, -1f) : v;
                }
                case UnsignedInt:
                default: {
                    long v = bb.getInt(bytePos) & 0xFFFFFFFFL;
                    return normalized ? (float) (v / 4294967295.0) : (float) v;
                }
            }
        }

        switch (format) {
            case Byte: {
                int v = ((ByteBuffer) src).get(bytePos);
                if (normalized) {
                    return Math.max(v / 127f, -1f);
                }
                return v;
            }
            case UnsignedByte: {
                int v = ((ByteBuffer) src).get(bytePos) & 0xFF;
                return normalized ? (v / 255f) : v;
            }
            case Short: {
                int v = ((ShortBuffer) src).get(bytePos / 2);
                if (normalized) {
                    return Math.max(v / 32767f, -1f);
                }
                return v;
            }
            case UnsignedShort: {
                int v = ((ShortBuffer) src).get(bytePos / 2) & 0xFFFF;
                return normalized ? (v / 65535f) : v;
            }
            case Int: {
                int v = ((IntBuffer) src).get(bytePos / 4);
                if (normalized) {
                    return Math.max(v / 2147483647f, -1f);
                }
                return v;
            }
            case UnsignedInt: {
                long v = ((IntBuffer) src).get(bytePos / 4) & 0xFFFFFFFFL;
                return normalized ? (float) (v / 4294967295.0) : (float) v;
            }
            case Half: {
                return halfToFloat(((ShortBuffer) src).get(bytePos / 2));
            }
            case Double: {
                return (float) ((DoubleBuffer) src).get(bytePos / 8);
            }
            case Float:
            default:
                return ((FloatBuffer) src).get(bytePos / 4);
        }
    }

    /**
     * IEEE 754 half（16 位）→ float32。
     */
    static float halfToFloat(short value) {
        int h = value & 0xFFFF;
        int sign = (h & 0x8000) << 16;
        int exp = (h >>> 10) & 0x1F;
        int man = h & 0x03FF;

        if (exp == 0) {
            if (man == 0) {
                return Float.intBitsToFloat(sign);
            }
            // 次正规数：左移直到隐含位 1 出现
            int e = 127 - 15 + 1;
            while ((man & 0x0400) == 0) {
                man <<= 1;
                e--;
            }
            man &= 0x03FF;
            return Float.intBitsToFloat(sign | (e << 23) | (man << 13));
        }
        if (exp == 0x1F) {
            return Float.intBitsToFloat(sign | 0x7F800000 | (man << 13));
        }
        return Float.intBitsToFloat(sign | ((exp - 15 + 127) << 23) | (man << 13));
    }
}
