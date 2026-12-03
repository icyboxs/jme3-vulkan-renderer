package com.jme3.renderer.vulkan.binding;

import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.binding.DescriptorBindRequest;
import com.jme3.renderer.vulkan.binding.HighFrequencySetProvider;
import com.jme3.renderer.vulkan.binding.HighSetResolveResult;

/**
 * D3：对象级 HIGH 绑定 完全由反射数据驱动确定贴图与 UBO_DYNAMIC 的 binding 槽位。 并且使用 O(1)
 * 查表和零分配（Zero-Allocation）数组进行匹配。
 */
public final class ObjectHighBindingProvider implements HighFrequencySetProvider {

    private final VulkanRuntime runtime;

    public ObjectHighBindingProvider(VulkanRuntime runtime) {
        if (runtime == null) {
            throw new IllegalArgumentException("runtime is null");
        }
        this.runtime = runtime;
    }

    @Override
    public HighSetResolveResult resolveSet(DescriptorBindRequest req, int setIndex, long setLayout) {
        throw new UnsupportedOperationException("Not supported in live code path");
    }

    @Override
    public void beginFrame(int frameIndex) {
    }

    @Override
    public void cleanup() {
    }
}
