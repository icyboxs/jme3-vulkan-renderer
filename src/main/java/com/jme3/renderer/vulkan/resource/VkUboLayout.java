package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.reflection.VkReflectionResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class VkUboLayout {

    public static final class UboField {
        public final String name;
        public final int set;
        public final int binding;
        public final int offset;
        public final int size;
        /**
         * 数组/矩阵的布局元数据；用于 std140 下把 jME3 的紧密数组重排为带步长的形式。
         */
        public final int vecSize;
        public final int columns;
        public final int arraySize;
        public final int arrayStride;

        public UboField(String name, int set, int binding, int offset, int size) {
            this(name, set, binding, offset, size, 1, 1, 1, 0);
        }

        public UboField(String name, int set, int binding, int offset, int size,
                int vecSize, int columns, int arraySize, int arrayStride) {
            this.name = name;
            this.set = set;
            this.binding = binding;
            this.offset = offset;
            this.size = size;
            this.vecSize = Math.max(1, vecSize);
            this.columns = Math.max(1, columns);
            this.arraySize = Math.max(1, arraySize);
            this.arrayStride = Math.max(0, arrayStride);
        }

        public UboField(VkReflectionResult.UboMember member, int baseOffset) {
            this(member.memberName, member.set, member.binding, baseOffset + member.offset, member.size,
                    member.vecSize, member.columns, member.arraySize, member.arrayStride);
        }
    }

    public final UboField[] fields;
    public final int sliceSize;
    public final int offResolution;
    public final int offTime;
    public final Map<Long, Integer> bindingBaseOffsets;
    public final Map<Long, Integer> bindingAlignedSizes;

    // ===== Layer 3 区段描述（C9，计划 §8.5）=====
    /**
     * 与 {@link #fields} 逐位并行的区段归属：每个 union 成员是 per-object、帧级还是材质级。
     * 这只是<b>新增的描述</b>——{@link #fromReflection} 的现有输出（字段表、偏移、sliceSize、
     * 两个 Map）逐字节不变，dump 行格式也不变；消费方（C11 合并 pass 的谓词 6 与 C12 的
     * 实例槽位写入）在后续 commit 接入。
     */
    public static final byte SEGMENT_MATERIAL = 0;
    public static final byte SEGMENT_PER_OBJECT = 1;
    public static final byte SEGMENT_FRAME = 2;
    /** 帧级成员名单（与 offResolution/offTime 快速路径同一对，此处给区段用）。 */
    private static final String FRAME_MEMBER_RESOLUTION = "g_Resolution";
    private static final String FRAME_MEMBER_TIME = "g_Time";

    public final byte[] fieldSegments;

    /**
     * 成员名的区段归属（名单唯一权威：per-object = {@code PER_OBJECT_UNIFORMS}，
     * 帧级 = g_Resolution/g_Time，其余 = 材质级）。public 以便
     * {@code AutoInstanceMergeRule} 等消费方复用同一份判定，避免两处漂移。
     */
    public static byte segmentOfName(String name) {
        if (com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.PER_OBJECT_UNIFORMS.contains(name)) {
            return SEGMENT_PER_OBJECT;
        }
        if (FRAME_MEMBER_RESOLUTION.equals(name) || FRAME_MEMBER_TIME.equals(name)) {
            return SEGMENT_FRAME;
        }
        return SEGMENT_MATERIAL;
    }

    public static long setBindingKey(int set, int binding) {
        return ((long) set << 32) | (binding & 0xFFFFFFFFL);
    }

    /** C12：反射结果里是否存在 (0,0) 的 STORAGE_BUFFER_DYNAMIC（= 实例 SSBO union，见解析器名称分流）。 */
    private static boolean hasInstanceSsboBinding(VkReflectionResult rr) {
        if (rr.descriptorBindings == null) {
            return false;
        }
        for (VkReflectionResult.DescriptorBinding b : rr.descriptorBindings) {
            if (b != null && b.set == 0 && b.binding == 0
                    && "STORAGE_BUFFER_DYNAMIC".equals(b.type)) {
                return true;
            }
        }
        return false;
    }

    private static final VkUboLayout EMPTY = new VkUboLayout(
            new UboField[0], 0, -1, -1,
            Collections.emptyMap(), Collections.emptyMap(),
            new byte[0]
    );

    private VkUboLayout(UboField[] fields, int sliceSize, int offResolution, int offTime,
            Map<Long, Integer> bindingBaseOffsets,
            Map<Long, Integer> bindingAlignedSizes,
            byte[] fieldSegments) {
        this.fields = fields;
        this.sliceSize = sliceSize;
        this.offResolution = offResolution;
        this.offTime = offTime;
        this.bindingBaseOffsets = bindingBaseOffsets;
        this.bindingAlignedSizes = bindingAlignedSizes;
        this.fieldSegments = fieldSegments;
    }

    public static VkUboLayout empty() {
        return EMPTY;
    }

    /**
     * 从现成的字段表构建布局（C11）：偏移由调用方保证（来自反射，或 C12 把
     * {@code VkPerDrawInst} 摊平表并入 union 时拼接）。offResolution/offTime 与
     * bindingAlignedSizes 从字段表推导，语义与 {@link #fromReflection} 一致。
     */
    public static VkUboLayout fromFields(UboField[] fields, int sliceSize) {
        int offRes = -1;
        int offTime = -1;
        Map<Long, Integer> baseOffsets = new HashMap<>();
        Map<Long, Integer> alignedSizes = new HashMap<>();
        int maxEnd = 0;
        for (UboField f : fields) {
            if ("g_Resolution".equals(f.name)) {
                offRes = f.offset;
            } else if ("g_Time".equals(f.name)) {
                offTime = f.offset;
            }
            long key = setBindingKey(f.set, f.binding);
            baseOffsets.putIfAbsent(key, f.offset);
            int end = f.offset + Math.max(0, f.size);
            if (end > maxEnd) {
                maxEnd = end;
            }
        }
        for (Map.Entry<Long, Integer> e : baseOffsets.entrySet()) {
            int aligned = (maxEnd + 255) & ~255;
            if (aligned < 256) {
                aligned = 256;
            }
            alignedSizes.put(e.getKey(), aligned);
        }
        int totalSlice = Math.max(256, (Math.max(sliceSize, maxEnd) + 255) & ~255);
        return new VkUboLayout(fields, totalSlice, offRes, offTime,
                Collections.unmodifiableMap(baseOffsets),
                Collections.unmodifiableMap(alignedSizes),
                buildSegments(fields));
    }

    public static VkUboLayout fromReflection(VkReflectionResult rr) {
        if (rr == null) {
            return empty();
        }
        boolean hasUbo = rr.uboMembers != null && !rr.uboMembers.isEmpty();
        // C12 并表（设计定稿项 2，唯一触发源 = normalizer 的实例 SSBO 变体）：变体管线
        // 的 union 是 `buffer VkPerDrawInst`——成员在 ssboMembers。识别不用块名
        // （SPIRV-Cross 报块名还是实例名不保证跨版本），用解析器的名称分流结果：
        // STORAGE_BUFFER_DYNAMIC 只可能由 VkPerDrawInst 得到。非变体管线零命中 ⇒
        // 既有输出逐字节不变（UboBuffer.j3md 等应用 SSBO 保持静态类型，不并表）。
        boolean hasInstanceSsboUnion = hasInstanceSsboBinding(rr);

        if (!hasUbo && !hasInstanceSsboUnion) {
            return empty();
        }

        Map<Long, List<VkReflectionResult.UboMember>> bySetBinding = new TreeMap<>();
        if (hasUbo) {
            for (VkReflectionResult.UboMember m : rr.uboMembers) {
                long k = setBindingKey(m.set, m.binding);
                bySetBinding.computeIfAbsent(k, key -> new ArrayList<>()).add(m);
            }
        }
        if (hasInstanceSsboUnion) {
            for (VkReflectionResult.UboMember m : rr.ssboMembers) {
                if (m.set != 0 || m.binding != 0) {
                    continue;
                }
                if (com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.INSTANCE_SSBO_PAD_NAME
                        .equals(m.memberName)) {
                    // pad 不进字段表：没有同名 uniform，packer 天然跳过；sliceSize 的
                    // 256 对齐由下面的 roundUp 独立保证，与 pad 在不在场无关。
                    continue;
                }
                bySetBinding.computeIfAbsent(setBindingKey(m.set, m.binding),
                        key -> new ArrayList<>()).add(m);
            }
        }

        Map<Long, Integer> baseOffsets = new HashMap<>();
        Map<Long, Integer> alignedSizes = new HashMap<>();
        int currentOffset = 0;

        for (Map.Entry<Long, List<VkReflectionResult.UboMember>> entry : bySetBinding.entrySet()) {
            long key = entry.getKey();
            List<VkReflectionResult.UboMember> members = entry.getValue();

            baseOffsets.put(key, currentOffset);

            int maxEnd = 0;
            for (VkReflectionResult.UboMember m : members) {
                int end = m.offset + m.size;
                if (end > maxEnd) {
                    maxEnd = end;
                }
            }

            int aligned = (maxEnd + 255) & ~255;
            if (aligned < 256) {
                aligned = 256;
            }
            alignedSizes.put(key, aligned);
            currentOffset += aligned;
        }

        List<UboField> fieldList = new ArrayList<>();
        for (Map.Entry<Long, List<VkReflectionResult.UboMember>> entry : bySetBinding.entrySet()) {
            long key = entry.getKey();
            int base = baseOffsets.get(key);
            for (VkReflectionResult.UboMember m : entry.getValue()) {
                fieldList.add(new UboField(m, base));
            }
        }

        int offRes = -1;
        int offTime = -1;
        for (UboField f : fieldList) {
            if ("g_Resolution".equals(f.name)) {
                offRes = f.offset;
            } else if ("g_Time".equals(f.name)) {
                offTime = f.offset;
            }
        }

        int totalSlice = (currentOffset + 255) & ~255;
        if (totalSlice < 256) {
            totalSlice = 256;
        }

        UboField[] fieldArray = fieldList.toArray(new UboField[0]);
        return new VkUboLayout(
                fieldArray,
                totalSlice,
                offRes,
                offTime,
                Collections.unmodifiableMap(baseOffsets),
                Collections.unmodifiableMap(alignedSizes),
                buildSegments(fieldArray)
        );
    }

    /** C9 区段描述：纯附加，与 fields 逐位并行；任何分类失败都只会落进
     *  SEGMENT_MATERIAL（保守 = 合并谓词把它当必须逐字节相同的区段）。 */
    private static byte[] buildSegments(UboField[] fields) {
        byte[] segments = new byte[fields.length];
        for (int i = 0; i < fields.length; i++) {
            segments[i] = segmentOfName(fields[i].name);
        }
        return segments;
    }
}
