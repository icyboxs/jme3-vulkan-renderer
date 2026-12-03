package com.jme3.renderer.vulkan.reflection;

import java.util.Objects;

public final class BindingPlanEntry {

    /**
     * descriptor 语义分类。
     *
     * <p>反射阶段只解析一次 {@link #descriptorType} 字符串，绘制期的热路径
     * （{@code PlanDrivenSetResolver} / {@code DefaultDescriptorSetBinder}）只做
     * 整数比较，不再对每个 binding 调用 {@code String.toUpperCase()}。</p>
     */
    public enum DescriptorKind {
        /** {@code VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER}（含 sampler2D/数组）。 */
        SAMPLER,
        /** {@code VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER[_DYNAMIC]}。 */
        UNIFORM_BUFFER,
        /** {@code VK_DESCRIPTOR_TYPE_STORAGE_BUFFER[_DYNAMIC]}。 */
        STORAGE_BUFFER,
        /** {@code VK_DESCRIPTOR_TYPE_STORAGE_IMAGE}。 */
        STORAGE_IMAGE,
        /** 其它（本后端暂不支持，绑定时会抛异常）。 */
        OTHER;

        static DescriptorKind of(String descriptorType) {
            if (descriptorType == null || descriptorType.isEmpty()) {
                return OTHER;
            }
            // 只在计划构建时执行一次，热路径不再碰字符串
            String t = descriptorType.toUpperCase();
            if (t.contains("COMBINED_IMAGE_SAMPLER")) {
                return SAMPLER;
            }
            if (t.contains("UNIFORM_BUFFER")) {
                return UNIFORM_BUFFER;
            }
            if (t.contains("STORAGE_BUFFER")) {
                return STORAGE_BUFFER;
            }
            if (t.contains("STORAGE_IMAGE")) {
                return STORAGE_IMAGE;
            }
            return OTHER;
        }
    }

    public final int binding;
    public final String descriptorType;
    /** {@link #descriptorType} 的预解析分类（常量时间比较）。 */
    public final DescriptorKind kind;
    public final boolean dynamic;
    public final int stageFlags;
    public final String name;
    /** 图像视图类型（VK_IMAGE_VIEW_TYPE_*）；非图像资源为 0。 */
    public final int imageViewType;
    /** 是否为深度比较采样器。 */
    public final boolean depthCompare;
    /** 描述符数量（采样器数组 > 1）。 */
    public final int descriptorCount;

    public BindingPlanEntry(int binding,
                            String descriptorType,
                            boolean dynamic,
                            int stageFlags,
                            String name) {
        this(binding, descriptorType, dynamic, stageFlags, name, 0, false, 1);
    }

    public BindingPlanEntry(int binding,
                            String descriptorType,
                            boolean dynamic,
                            int stageFlags,
                            String name,
                            int imageViewType,
                            boolean depthCompare) {
        this(binding, descriptorType, dynamic, stageFlags, name, imageViewType, depthCompare, 1);
    }

    public BindingPlanEntry(int binding,
                            String descriptorType,
                            boolean dynamic,
                            int stageFlags,
                            String name,
                            int imageViewType,
                            boolean depthCompare,
                            int descriptorCount) {
        this.binding = binding;
        this.descriptorType = descriptorType;
        this.kind = DescriptorKind.of(descriptorType);
        this.dynamic = dynamic;
        this.stageFlags = stageFlags;
        this.name = name;
        this.imageViewType = imageViewType;
        this.depthCompare = depthCompare;
        this.descriptorCount = Math.max(1, descriptorCount);
    }

    /** @return 是否是 combined image sampler（贴图）绑定。 */
    public boolean isSampler() {
        return kind == DescriptorKind.SAMPLER;
    }

    /** @return 是否是 uniform buffer 绑定。 */
    public boolean isUniformBuffer() {
        return kind == DescriptorKind.UNIFORM_BUFFER;
    }

    @Override
    public String toString() {
        return "BindingPlanEntry{binding=" + binding
                + ", descriptorType=" + descriptorType
                + ", dynamic=" + dynamic
                + ", stageFlags=" + stageFlags
                + ", name=" + name
                + ", imageViewType=" + imageViewType
                + ", depthCompare=" + depthCompare
                + ", descriptorCount=" + descriptorCount + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BindingPlanEntry)) {
            return false;
        }
        BindingPlanEntry that = (BindingPlanEntry) o;
        return binding == that.binding
                && dynamic == that.dynamic
                && stageFlags == that.stageFlags
                && imageViewType == that.imageViewType
                && depthCompare == that.depthCompare
                && descriptorCount == that.descriptorCount
                && Objects.equals(descriptorType, that.descriptorType)
                && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(binding, descriptorType, dynamic, stageFlags, name, imageViewType,
                depthCompare, descriptorCount);
    }
}
