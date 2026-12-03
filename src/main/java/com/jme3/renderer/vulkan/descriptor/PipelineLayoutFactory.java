package com.jme3.renderer.vulkan.descriptor;

import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.reflection.VkPipelineLayoutSignature;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.lwjgl.vulkan.VK10.*;

/**
 * 管线布局与描述符集布局工厂
 *
 * <p>从 {@link VulkanPipelineManager} 中抽取，负责：
 * <ul>
 *   <li>根据 SPIR-V 反射结果创建 VkDescriptorSetLayout 和 VkPipelineLayout</li>
 *   <li>缓存已创建的布局，避免重复创建</li>
 *   <li>在销毁时统一释放所有缓存的布局资源</li>
 * </ul>
 */
public final class PipelineLayoutFactory {

    private final Map<VkPipelineLayoutSignature, Long> layoutCache = new HashMap<>();
    private final Map<SetLayoutSignature, Long> descriptorSetLayoutCache = new HashMap<>();
    private final VkContext vk;

    public PipelineLayoutFactory(VkContext vk) {
        this.vk = vk;
    }

    public long getCachedLayout(VkPipelineLayoutSignature sig) {
        return layoutCache.getOrDefault(sig, 0L);
    }

    public void cacheLayout(VkPipelineLayoutSignature sig, long layout) {
        layoutCache.put(sig, layout);
    }

    /**
     * 根据管线布局签名构建所有需要的描述符集布局。
     * 按 set 编号分组，为每个 set 创建或获取缓存的 VkDescriptorSetLayout。
     */
    public long[] buildSetLayoutsForSignature(VkPipelineLayoutSignature sig) {
        int maxSet = 0;
        if (sig != null && sig.bindings != null) {
            for (VkPipelineLayoutSignature.BindingSig b : sig.bindings) {
                if (b != null && b.set > maxSet) {
                    maxSet = b.set;
                }
            }
        }

        int setCount = Math.max(1, maxSet + 1);
        long[] layouts = new long[setCount];

        for (int i = 0; i < setCount; i++) {
            List<VkPipelineLayoutSignature.BindingSig> setBindings = new ArrayList<>();
            if (sig != null && sig.bindings != null) {
                for (VkPipelineLayoutSignature.BindingSig b : sig.bindings) {
                    if (b != null && b.set == i) {
                        setBindings.add(b);
                    }
                }
            }
            layouts[i] = getOrCreateDescriptorSetLayout(i, setBindings);
        }
        return layouts;
    }

    /**
     * 创建包含 Push Constant 范围的 VkPipelineLayout。
     */
    public long createPipelineLayoutWithPushConstants(VkPipelineLayoutSignature sig, long[] setLayouts) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer setLayoutsBuf = stack.mallocLong(setLayouts.length);
            for (long l : setLayouts) {
                setLayoutsBuf.put(l);
            }
            setLayoutsBuf.flip();

            VkPipelineLayoutCreateInfo ci = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default().pSetLayouts(setLayoutsBuf);

            if (sig != null && sig.pushConstants != null && !sig.pushConstants.isEmpty()) {
                VkPushConstantRange.Buffer pcr = VkPushConstantRange.calloc(sig.pushConstants.size(), stack);
                for (int i = 0; i < sig.pushConstants.size(); i++) {
                    VkPipelineLayoutSignature.PushConstantSig s = sig.pushConstants.get(i);
                    pcr.get(i).offset(s.offset).size(s.size).stageFlags(s.stageFlags);
                }
                ci.pPushConstantRanges(pcr);
            }

            LongBuffer p = stack.mallocLong(1);
            if (vkCreatePipelineLayout(vk.device(), ci, null, p) != VK_SUCCESS) {
                throw new RuntimeException("vkCreatePipelineLayout failed");
            }
            return p.get(0);
        }
    }

    /**
     * 销毁所有缓存的管线布局和描述符集布局。
     */
    public void destroy() {
        if (vk != null && vk.device() != null) {
            java.util.HashSet<Long> destroyed = new java.util.HashSet<>();
            for (Long layout : layoutCache.values()) {
                if (layout != null && layout != 0L && destroyed.add(layout)) {
                    vkDestroyPipelineLayout(vk.device(), layout, null);
                }
            }
        }
        layoutCache.clear();

        if (vk != null && vk.device() != null) {
            for (long layout : descriptorSetLayoutCache.values()) {
                if (layout != 0L) {
                    vkDestroyDescriptorSetLayout(vk.device(), layout, null);
                }
            }
        }
        descriptorSetLayoutCache.clear();
    }

    private long getOrCreateDescriptorSetLayout(int setIndex,
            List<VkPipelineLayoutSignature.BindingSig> bindings) {
        SetLayoutSignature sigKey = new SetLayoutSignature(bindings);
        Long cached = descriptorSetLayoutCache.get(sigKey);
        if (cached != null) {
            return cached;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutCreateInfo ci =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default();

            if (!bindings.isEmpty()) {
                VkDescriptorSetLayoutBinding.Buffer b =
                        VkDescriptorSetLayoutBinding.calloc(bindings.size(), stack);
                for (int i = 0; i < bindings.size(); i++) {
                    VkPipelineLayoutSignature.BindingSig bs = bindings.get(i);
                    b.get(i).binding(bs.binding).descriptorType(parseDescriptorType(bs.type))
                            .descriptorCount(Math.max(1, bs.descriptorCount)).stageFlags(bs.stageFlags);
                }
                ci.pBindings(b);
            }

            LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorSetLayout(vk.device(), ci, null, p) != VK_SUCCESS) {
                throw new RuntimeException("vkCreateDescriptorSetLayout failed");
            }
            descriptorSetLayoutCache.put(sigKey, p.get(0));
            return p.get(0);
        }
    }

    /**
     * 将字符串类型的描述符类型映射为 Vulkan 枚举值。
     */
    private static int parseDescriptorType(String type) {
        if (type == null) {
            return VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        }
        switch (type.toUpperCase()) {
            case "UNIFORM_BUFFER_DYNAMIC":
                return VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
            case "UNIFORM_BUFFER":
                return VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case "STORAGE_BUFFER":
                return VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case "STORAGE_BUFFER_DYNAMIC":
                return VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC;
            case "STORAGE_IMAGE":
                return VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case "COMBINED_IMAGE_SAMPLER":
                return VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            default:
                return VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        }
    }

    /**
     * 描述符集布局的签名，用于缓存去重。
     */
    private static final class SetLayoutSignature {

        private final List<VkPipelineLayoutSignature.BindingSig> bindings;

        SetLayoutSignature(List<VkPipelineLayoutSignature.BindingSig> bindings) {
            this.bindings = new ArrayList<>(bindings);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof SetLayoutSignature)) {
                return false;
            }
            return Objects.equals(bindings, ((SetLayoutSignature) o).bindings);
        }

        @Override
        public int hashCode() {
            return Objects.hash(bindings);
        }
    }
}

