package com.jme3.renderer.vulkan.resource;

import com.jme3.renderer.vulkan.reflection.VkReflectionResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * per-object push constant 块的布局。
 *
 * <p>由 {@code VkPerObject} 块的 SPIR-V 反射得出：成员的偏移/大小与 GLSL 编译器
 * 在 std430 下实际采用的布局完全一致，因此后端只需要按名字取值写进去。</p>
 */
public final class VkPushConstantLayout {

    public static final VkPushConstantLayout EMPTY =
            new VkPushConstantLayout(new VkUboLayout.UboField[0], 0);

    /** 块内成员（{@code set}/{@code binding} 恒为 -1）。 */
    public final VkUboLayout.UboField[] fields;
    /** 整个块的字节数（已按 4 字节对齐）。 */
    public final int size;

    private VkPushConstantLayout(VkUboLayout.UboField[] fields, int size) {
        this.fields = fields;
        this.size = size;
    }

    public boolean isEmpty() {
        return fields.length == 0;
    }

    public static VkPushConstantLayout fromReflection(VkReflectionResult rr) {
        if (rr == null || rr.pushConstantMembers == null || rr.pushConstantMembers.isEmpty()) {
            return EMPTY;
        }
        List<VkUboLayout.UboField> list = new ArrayList<>(rr.pushConstantMembers.size());
        int end = 0;
        for (VkReflectionResult.UboMember m : rr.pushConstantMembers) {
            VkUboLayout.UboField f = new VkUboLayout.UboField(m, 0);
            list.add(f);
            int memberEnd = f.offset + Math.max(0, f.size);
            if (memberEnd > end) {
                end = memberEnd;
            }
        }
        if (list.isEmpty()) {
            return EMPTY;
        }
        Collections.sort(list, (a, b) -> Integer.compare(a.offset, b.offset));
        int size = (end + 3) & ~3;
        return new VkPushConstantLayout(list.toArray(new VkUboLayout.UboField[0]), size);
    }

    @Override
    public String toString() {
        return "VkPushConstantLayout{size=" + size + ", fields=" + fields.length + '}';
    }
}
