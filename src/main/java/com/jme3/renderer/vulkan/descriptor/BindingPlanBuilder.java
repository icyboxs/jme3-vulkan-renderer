package com.jme3.renderer.vulkan.descriptor;

import com.jme3.renderer.vulkan.reflection.BindingPlanEntry;
import com.jme3.renderer.vulkan.reflection.CacheClass;
import com.jme3.renderer.vulkan.reflection.DynamicBindingRef;
import com.jme3.renderer.vulkan.reflection.ParamBindingPlan;
import com.jme3.renderer.vulkan.reflection.PipelineDescriptorBindingPlan;
import com.jme3.renderer.vulkan.reflection.SetBindingPlan;
import com.jme3.renderer.vulkan.reflection.VkReflectionResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 描述符绑定计划构建器
 *
 * <p>从 {@link VulkanPipelineManager} 中抽取，负责根据 SPIR-V 反射结果构建绑定计划：
 * <ul>
 *   <li>{@link ParamBindingPlan}：用于前端快速定位贴图/UBO 槽位</li>
 *   <li>{@link PipelineDescriptorBindingPlan}：用于描述符集绑定的详细计划，
 *       包含语义分类和缓存级别判定</li>
 * </ul>
 */
public final class BindingPlanBuilder {

    private BindingPlanBuilder() {
    }

    /**
     * 构建参数绑定计划，记录每个 set 的贴图槽位和 UBO 槽位，
     * 以及按名称索引的采样器映射（用于按名查找贴图绑定）。
     */
    public static ParamBindingPlan buildParamBindingPlan(VkReflectionResult rr) {
        ParamBindingPlan p = new ParamBindingPlan();
        if (rr == null || rr.descriptorBindings == null) {
            return p;
        }

        for (VkReflectionResult.DescriptorBinding b : rr.descriptorBindings) {
            if (b == null) {
                continue;
            }
            String t = (b.type != null) ? b.type.toUpperCase() : "";
            ParamBindingPlan.BindingSlot slot = new ParamBindingPlan.BindingSlot(b.set, b.binding, b.type);

            if (t.contains("COMBINED_IMAGE_SAMPLER")) {
                ParamBindingPlan.BindingSlot extTex = p.getTextureSlot(b.set);
                if (extTex == null || b.binding < extTex.binding) {
                    p.setTextureSlot(b.set, slot);
                }

                String norm = ParamBindingPlan.normalizeParamName((b.name != null) ? b.name : "");
                if (!norm.isEmpty()) {
                    p.samplerByName.put(norm, slot);
                }

            } else if (t.contains("UNIFORM_BUFFER")) {
                ParamBindingPlan.BindingSlot extUbo = p.getUboSlot(b.set);
                if (extUbo == null || b.binding < extUbo.binding) {
                    p.setUboSlot(b.set, slot);
                }
            }
        }
        return p;
    }

    /**
     * 构建管线描述符绑定计划。
     * 将反射结果按 set 分组，为每个 set 确定语义分类和缓存级别。
     */
    public static PipelineDescriptorBindingPlan buildPipelineBindingPlan(VkReflectionResult rr) {
        if (rr == null || rr.descriptorBindings == null || rr.descriptorBindings.isEmpty()) {
            return PipelineDescriptorBindingPlan.empty();
        }

        Map<Integer, List<BindingPlanEntry>> bySet = new HashMap<>();

       for (VkReflectionResult.DescriptorBinding b : rr.descriptorBindings) {
            if (b == null) {
                continue;
            }

            String type = (b.type != null) ? b.type.toUpperCase() : "";
            boolean dynamic = type.contains("DYNAMIC");

            BindingPlanEntry e = new BindingPlanEntry(
                    b.binding, b.type, dynamic, b.stageFlags, b.name,
                    b.imageViewType, b.depthCompare, b.descriptorCount);

            bySet.computeIfAbsent(b.set, k -> new ArrayList<>()).add(e);
        }

        List<Integer> setIndices = new ArrayList<>(bySet.keySet());
        setIndices.sort(Integer::compareTo);

        List<SetBindingPlan> setPlans = new ArrayList<>();
        List<DynamicBindingRef> dynamicOrder = new ArrayList<>();

        for (Integer setIndex : setIndices) {
            List<BindingPlanEntry> entries = bySet.get(setIndex);
            if (entries == null) {
                continue;
            }

            entries.sort((a, b) -> Integer.compare(a.binding, b.binding));
            CacheClass cacheClass = chooseCacheClass(entries);

            setPlans.add(new SetBindingPlan(setIndex, entries, cacheClass));

            for (BindingPlanEntry e : entries) {
                if (e.dynamic) {
                    dynamicOrder.add(new DynamicBindingRef(setIndex, e.binding));
                }
            }
        }

        return new PipelineDescriptorBindingPlan(setPlans, dynamicOrder);
    }

  /**
     * 根据 set 中的绑定条目，决定该 set 的缓存级别。
     * 直接看 descriptorType 字符串：MATERIAL（含采样器）> PER_FRAME（含 UBO/SSBO/SI/dynamic）> NONE。
     */
    private static CacheClass chooseCacheClass(List<BindingPlanEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return CacheClass.NONE;
        }

        boolean hasDynamic = false;
        boolean hasMaterial = false;
        boolean hasAnyUbo = false;

        for (BindingPlanEntry e : entries) {
            if (e == null) {
                continue;
            }
            String dt = (e.descriptorType != null) ? e.descriptorType.toUpperCase() : "";

            if (e.dynamic) {
                hasDynamic = true;
            }
            if (dt.contains("COMBINED_IMAGE_SAMPLER")) {
                hasMaterial = true;
            }
            if (dt.contains("UNIFORM_BUFFER") || dt.contains("STORAGE_BUFFER")
                    || dt.contains("STORAGE_IMAGE")) {
                hasAnyUbo = true;
            }
        }

        if (hasMaterial) {
            return CacheClass.MATERIAL;
        }
        if (hasDynamic || hasAnyUbo) {
            return CacheClass.PER_FRAME;
        }

        return CacheClass.NONE;
    }
}
