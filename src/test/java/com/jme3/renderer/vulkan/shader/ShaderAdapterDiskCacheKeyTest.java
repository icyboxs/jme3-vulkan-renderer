package com.jme3.renderer.vulkan.shader;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 磁盘缓存键纪律（远端审阅 E 的定案配套）：{@code VULKAN_INSTANCE_SSBO} marker 变体的
 * {@code maxVertexOutputComponents} 预算与 {@code INSTANCE_SSBO_VARIANT_VERSION} 只能进
 * <b>marker 条目</b>的键；非 marker 条目的哈希必须与历史完全一致（存量缓存零失效），
 * 且 marker 条目必须随预算/版本变化——否则开发期中间态的 pad 修正会跨机互供错变体
 * （C7b「键维度不得少于被缓存数据的区分度」的磁盘缓存形态）。
 */
class ShaderAdapterDiskCacheKeyTest {

    private static final String MARKER = "#define VULKAN_INSTANCE_SSBO 1\n";

    private static String key(String vert, String frag) {
        Path p = ShaderAdapterDiskCache.cacheFile(vert, null, null, null, frag);
        assertNotNull(p);
        return p.getFileName().toString();
    }

    @Test
    void nonMarkerKeyIsStableAcrossBudgetAndVersion() {
        int saved = VulkanShaderNormalizer.getMaxVertexOutputComponents();
        try {
            String v = "void main(){}";
            String f = "void main(){}";
            String base = key(v, f);
            VulkanShaderNormalizer.setMaxVertexOutputComponents(64);
            assertEquals(base, key(v, f),
                    "no-marker entries must NOT fold the vertex-output budget into the key");
            VulkanShaderNormalizer.setMaxVertexOutputComponents(128);
            assertEquals(base, key(v, f));
        } finally {
            VulkanShaderNormalizer.setMaxVertexOutputComponents(saved);
        }
    }

    @Test
    void markerKeyTracksBudget() {
        int saved = VulkanShaderNormalizer.getMaxVertexOutputComponents();
        try {
            String v = MARKER + "void main(){}";
            String f = MARKER + "void main(){}";
            VulkanShaderNormalizer.setMaxVertexOutputComponents(64);
            String low = key(v, f);
            VulkanShaderNormalizer.setMaxVertexOutputComponents(16);
            String lower = key(v, f);
            assertNotEquals(low, lower,
                    "a different vertex-output budget can flip the SKIPPED fallback,"
                            + " so marker entries must key on the budget");
        } finally {
            VulkanShaderNormalizer.setMaxVertexOutputComponents(saved);
        }
    }

    @Test
    void markerAndNonMarkerAreSeparateEntries() {
        // 正对照（负断言纪律）：加 marker 必须换键——否则 SSBO 变体会命中 uniform 变体的
        // 旧条目，或反之（normalize 分支不同却共享缓存 = 磁盘缓存上的 C7b 串材质）。
        String bodyV = "uniform mat4 g_WorldViewProjectionMatrix;\nvoid main(){}";
        String bodyF = "void main(){}";
        assertNotEquals(key(bodyV, bodyF), key(MARKER + bodyV, MARKER + bodyF));
    }
}
