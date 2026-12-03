package com.jme3.renderer.vulkan.reflection;

import com.jme3.renderer.vulkan.shader.GlslToSpirv;
import com.jme3.renderer.vulkan.shader.VulkanShaderAdapter;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;

/**
 * 采样器数组（{@code uniform sampler2D m_Tex[4]}）的反射/signature 断言。
 * 纯 CPU：用 shaderc + SPIRV-Cross 编译并解析，不需要 GPU。
 */
class SamplerArrayReflectionTest {

    private static VkReflectionResult.DescriptorBinding find(
            List<VkReflectionResult.DescriptorBinding> bindings, int set, int binding) {
        for (VkReflectionResult.DescriptorBinding b : bindings) {
            if (b.set == set && b.binding == binding) {
                return b;
            }
        }
        return null;
    }

    private static VkReflectionResult reflectFragment(String glsl) {
        ByteBuffer spv = GlslToSpirv.compileVulkan(glsl, VK_SHADER_STAGE_FRAGMENT_BIT);
        assertNotNull(spv, "fragment shader failed to compile:\n" + glsl);
        SpirvStageParser.StageResult stage =
                SpirvStageParser.reflectStage(spv, VK_SHADER_STAGE_FRAGMENT_BIT);
        return new VkReflectionResult(0, 0, 0, stage.bindings,
                Collections.emptyList(), Collections.emptyList());
    }

    @Test
    void vulkanNativeSamplerArrayReportsDescriptorCount() {
        String frag = "#version 450\n"
                + "layout(set = 1, binding = 0) uniform sampler2D m_Tex[4];\n"
                + "layout(set = 1, binding = 1) uniform sampler2D m_Single;\n"
                + "layout(location = 0) out vec4 o;\n"
                + "void main() {\n"
                + "    o = texture(m_Tex[0], vec2(0.5)) + texture(m_Tex[3], vec2(0.5))\n"
                + "      + texture(m_Single, vec2(0.5));\n"
                + "}\n";

        VkReflectionResult result = reflectFragment(frag);

        VkReflectionResult.DescriptorBinding array = find(result.descriptorBindings, 1, 0);
        assertNotNull(array, "binding 1:0 missing: " + result.descriptorBindings);
        assertEquals(4, array.descriptorCount);
        assertEquals("COMBINED_IMAGE_SAMPLER", array.type);

        VkReflectionResult.DescriptorBinding single = find(result.descriptorBindings, 1, 1);
        assertNotNull(single, "binding 1:1 missing: " + result.descriptorBindings);
        assertEquals(1, single.descriptorCount);
    }

    @Test
    void adaptedJmeSamplerArrayKeepsItsArraySuffix() {
        // jME 风格的默认块 uniform：由适配流水线补 layout 并保留 [4]
        String frag = "#version 150\n"
                + "uniform sampler2D m_Tex[4];\n"
                + "out vec4 outFrag;\n"
                + "void main() {\n"
                + "    outFrag = texture(m_Tex[0], vec2(0.5)) + texture(m_Tex[2], vec2(0.5));\n"
                + "}\n";

        VulkanShaderAdapter.Result adapted = VulkanShaderAdapter.adapt(null, frag);
        assertNotNull(adapted, "adapter returned null");
        assertNotNull(adapted.fragGlsl, "adapter produced no fragment source");
        assertTrue(adapted.fragGlsl.contains("m_Tex[4]"),
                "array suffix was lost:\n" + adapted.fragGlsl);

        VkReflectionResult result = reflectFragment(adapted.fragGlsl);
        VkReflectionResult.DescriptorBinding array = null;
        for (VkReflectionResult.DescriptorBinding b : result.descriptorBindings) {
            if ("m_Tex".equals(b.name)) {
                array = b;
                break;
            }
        }
        assertNotNull(array, "m_Tex not reflected: " + result.descriptorBindings);
        assertEquals(4, array.descriptorCount);
    }

    @Test
    void layoutSignatureCarriesDescriptorCount() {
        VkReflectionResult arrayResult = new VkReflectionResult(0, 0, 0,
                Collections.singletonList(new VkReflectionResult.DescriptorBinding(
                        1, 0, "COMBINED_IMAGE_SAMPLER", VK_SHADER_STAGE_FRAGMENT_BIT, "m_Tex",
                        org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D, false, 4)),
                Collections.emptyList(), Collections.emptyList());

        VkReflectionResult singleResult = new VkReflectionResult(0, 0, 0,
                Collections.singletonList(new VkReflectionResult.DescriptorBinding(
                        1, 0, "COMBINED_IMAGE_SAMPLER", VK_SHADER_STAGE_FRAGMENT_BIT, "m_Tex")),
                Collections.emptyList(), Collections.emptyList());

        VkPipelineLayoutSignature arraySig = VkPipelineLayoutSignature.fromReflection(arrayResult);
        VkPipelineLayoutSignature singleSig = VkPipelineLayoutSignature.fromReflection(singleResult);

        assertEquals(4, arraySig.bindings.get(0).descriptorCount);
        assertEquals(1, singleSig.bindings.get(0).descriptorCount);
        assertNotEquals(arraySig, singleSig,
                "descriptorCount must take part in the layout cache key");
    }

    @Test
    void bindingPlanEntryCarriesDescriptorCount() {
        BindingPlanEntry entry = new BindingPlanEntry(0, "COMBINED_IMAGE_SAMPLER", false,
                VK_SHADER_STAGE_FRAGMENT_BIT, "m_Tex",
                org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D, false, 4);
        assertEquals(4, entry.descriptorCount);
        assertEquals(entry, new BindingPlanEntry(0, "COMBINED_IMAGE_SAMPLER", false,
                VK_SHADER_STAGE_FRAGMENT_BIT, "m_Tex",
                org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D, false, 4));
    }
}
