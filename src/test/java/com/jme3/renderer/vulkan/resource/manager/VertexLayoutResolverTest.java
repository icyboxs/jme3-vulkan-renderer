package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.pipeline.VkVertexInputInfo;
import com.jme3.renderer.vulkan.reflection.VkReflectionResult;
import com.jme3.scene.VertexBuffer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CPU-only 回归测试：SPIR-V Stage Input → jME3 顶点属性映射（含 mat4 实例数据）。
 */
class VertexLayoutResolverTest {

    private static VkReflectionResult reflection(VkReflectionResult.StageInput... inputs) {
        return new VkReflectionResult(0, 0, 0,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Arrays.asList(inputs));
    }

    @Test
    void mapsStandardAttributesByName() {
        VkReflectionResult rr = reflection(
                new VkReflectionResult.StageInput(0, "inPosition", 3, 0),
                new VkReflectionResult.StageInput(1, "inTexCoord", 2, 0),
                new VkReflectionResult.StageInput(2, "inNormal", 3, 0),
                new VkReflectionResult.StageInput(3, "inColor", 4, 0));

        VkVertexInputInfo info = VertexLayoutResolver.buildVertexInputInfo(rr);

        assertEquals(4, info.getAttributeCount());
        assertEquals(0, info.getLocationForType(VertexBuffer.Type.Position));
        assertEquals(1, info.getLocationForType(VertexBuffer.Type.TexCoord));
        assertEquals(2, info.getLocationForType(VertexBuffer.Type.Normal));
        assertEquals(3, info.getLocationForType(VertexBuffer.Type.Color));
    }

    @Test
    void mat4InstanceDataMapsToInstanceDataType() {
        VkReflectionResult rr = reflection(
                new VkReflectionResult.StageInput(0, "inPosition", 3, 0),
                new VkReflectionResult.StageInput(1, "inInstanceData", 16, 0));

        VkVertexInputInfo info = VertexLayoutResolver.buildVertexInputInfo(rr);

        assertEquals(2, info.getAttributeCount());
        assertTrue(info.hasType(VertexBuffer.Type.InstanceData));
        assertEquals(1, info.getLocationForType(VertexBuffer.Type.InstanceData));

        VkVertexInputInfo.Attribute instanceAttr = null;
        for (VkVertexInputInfo.Attribute attr : info.attributes) {
            if (attr.jmeType == VertexBuffer.Type.InstanceData) {
                instanceAttr = attr;
            }
        }
        assertEquals(16, instanceAttr.components);
    }

    @Test
    void unknownInputsAreIgnored() {
        VkReflectionResult rr = reflection(
                new VkReflectionResult.StageInput(0, "inSomethingCustom", 2, 0));

        VkVertexInputInfo info = VertexLayoutResolver.buildVertexInputInfo(rr);
        assertEquals(0, info.getAttributeCount());
    }
}
