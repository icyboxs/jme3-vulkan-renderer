package com.jme3.renderer.vulkan.reflection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 跨着色器阶段的绑定合并与去重工具
 *
 * <p>从 {@link SpirvReflector} 中抽取，负责将多个着色器阶段（如顶点+片元）的反射结果进行合并：
 * <ul>
 *   <li>合并同一 set/binding/type 的 Descriptor 绑定，合并 stageFlags</li>
 *   <li>对 UBO 成员进行去重，避免重复记录</li>
 * </ul>
 */
final class BindingMerger {

    private BindingMerger() {
    }

    /**
     * 合并多个阶段的 Descriptor 绑定。
     * 相同 set/binding/type 的绑定会被合并为一个，stageFlags 按位或。
     */
    static List<VkReflectionResult.DescriptorBinding> mergeBindings(
            List<VkReflectionResult.DescriptorBinding> in) {

        final class Key {
            final int set;
            final int binding;
            final String type;

            Key(int set, int binding, String type) {
                this.set = set;
                this.binding = binding;
                this.type = type;
            }

            @Override
            public boolean equals(Object o) {
                if (this == o) return true;
                if (!(o instanceof Key)) return false;
                Key key = (Key) o;
                return set == key.set && binding == key.binding && Objects.equals(type, key.type);
            }

            @Override
            public int hashCode() {
                return Objects.hash(set, binding, type);
            }
        }

        Map<Key, VkReflectionResult.DescriptorBinding> m = new LinkedHashMap<>();
        for (VkReflectionResult.DescriptorBinding b : in) {
            Key k = new Key(b.set, b.binding, b.type);
            VkReflectionResult.DescriptorBinding old = m.get(k);
            if (old == null) {
                m.put(k, b);
            } else {
                m.put(k, new VkReflectionResult.DescriptorBinding(
                        old.set,
                        old.binding,
                        old.type,
                        old.stageFlags | b.stageFlags,
                        (old.name != null && !old.name.isEmpty()) ? old.name : b.name,
                        old.imageViewType,
                        old.depthCompare
                ));
            }
        }

        return new ArrayList<>(m.values());
    }

    /**
     * 对 UBO 成员进行去重。
     * 使用 "块名|成员名|偏移量" 作为唯一键。
     */
    static List<VkReflectionResult.UboMember> dedupUboMembers(List<VkReflectionResult.UboMember> in) {
        if (in == null || in.isEmpty()) {
            return Collections.emptyList();
        }
        LinkedHashMap<String, VkReflectionResult.UboMember> m = new LinkedHashMap<>();
        for (VkReflectionResult.UboMember u : in) {
            if (u == null) {
                continue;
            }
            String key = (u.blockName != null ? u.blockName : "")
                    + "|"
                    + (u.memberName != null ? u.memberName : "")
                    + "|"
                    + u.offset;
            m.putIfAbsent(key, u);
        }
        return new ArrayList<>(m.values());
    }
}
