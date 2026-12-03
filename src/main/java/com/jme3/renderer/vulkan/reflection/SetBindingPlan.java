package com.jme3.renderer.vulkan.reflection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class SetBindingPlan {

    public final int setIndex;
    public final List<BindingPlanEntry> bindings;
    public final CacheClass cacheClass;

    /**
     * 该 set 中所有 combined image sampler 的 binding 编号（升序）。
     *
     * <p>材质描述符集缓存 key 需要遍历采样器，绘制期直接用它替代
     * “遍历 bindings + 逐条 toUpperCase + contains” 的旧路径。</p>
     */
    public final int[] samplerBindings;

    /** 与 {@link #samplerBindings} 一一对应的 imageViewType（缺省 0 = 2D）。 */
    public final int[] samplerImageViewTypes;

    /** 该 set 中所有 uniform buffer 的 binding 编号（升序）。 */
    public final int[] uniformBufferBindings;

    /** 该 set 是否含有 dynamic 绑定（预计算，省掉每 draw 的遍历）。 */
    public final boolean hasDynamic;

    /**
     * C12：本 set 是否是「实例 SSBO union」的宿主——(0,0) 为 STORAGE_BUFFER 且 dynamic
     * （解析器按 VkPerDrawInst 名分流）。执行器的合并门直接读这个常量级标志，
     * 而不是逐 draw 扫 bindings；非变体管线恒 false。
     */
    public final boolean unionIsInstanceSsbo;

    /** 该 set 是否完全由静态绑定组成（无 dynamic / 无 BufferObject 类绑定）。 */

    public SetBindingPlan(int setIndex,
                          List<BindingPlanEntry> bindings,
                          CacheClass cacheClass) {
        this.setIndex = setIndex;
        this.bindings = bindings == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(bindings));
        this.cacheClass = cacheClass != null ? cacheClass : CacheClass.NONE;

        int samplerCount = 0;
        int uboCount = 0;
        boolean dynamic = false;
        boolean unionSsbo = false;
        for (int i = 0, n = this.bindings.size(); i < n; i++) {
            BindingPlanEntry e = this.bindings.get(i);
            if (e == null) {
                continue;
            }
            if (e.kind == BindingPlanEntry.DescriptorKind.SAMPLER) {
                samplerCount++;
            } else if (e.kind == BindingPlanEntry.DescriptorKind.UNIFORM_BUFFER) {
                uboCount++;
            }
            if (e.dynamic) {
                dynamic = true;
            }
            if (setIndex == 0 && e.binding == 0 && e.dynamic
                    && e.kind == BindingPlanEntry.DescriptorKind.STORAGE_BUFFER) {
                unionSsbo = true;
            }
        }

        int[] samplers = new int[samplerCount];
        int[] samplerViewTypes = new int[samplerCount];
        int[] ubos = new int[uboCount];
        int si = 0;
        int ui = 0;
        for (int i = 0, n = this.bindings.size(); i < n; i++) {
            BindingPlanEntry e = this.bindings.get(i);
            if (e == null) {
                continue;
            }
            if (e.kind == BindingPlanEntry.DescriptorKind.SAMPLER) {
                samplers[si] = e.binding;
                samplerViewTypes[si] = e.imageViewType;
                si++;
            } else if (e.kind == BindingPlanEntry.DescriptorKind.UNIFORM_BUFFER) {
                ubos[ui++] = e.binding;
            }
        }
        this.samplerBindings = samplers;
        this.samplerImageViewTypes = samplerViewTypes;
        this.uniformBufferBindings = ubos;
        this.hasDynamic = dynamic;
        this.unionIsInstanceSsbo = unionSsbo;
    }

    public boolean hasDynamicBinding() {
        return hasDynamic;
    }

    @Override
    public String toString() {
        return "SetBindingPlan{setIndex=" + setIndex
                + ", cacheClass=" + cacheClass
                + ", bindings=" + bindings + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SetBindingPlan)) return false;
        SetBindingPlan that = (SetBindingPlan) o;
        return setIndex == that.setIndex
                && Objects.equals(bindings, that.bindings)
                && cacheClass == that.cacheClass;
    }

    @Override
    public int hashCode() {
        return Objects.hash(setIndex, bindings, cacheClass);
    }
}
