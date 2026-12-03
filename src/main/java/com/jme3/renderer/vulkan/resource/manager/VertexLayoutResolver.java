package com.jme3.renderer.vulkan.resource.manager;

import com.jme3.renderer.vulkan.pipeline.VkVertexInputInfo;
import com.jme3.renderer.vulkan.reflection.VkReflectionResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * 顶点输入布局解析器
 *
 * <p>从 {@link VulkanPipelineManager} 中抽取，负责：
 * <ul>
 *   <li>将 SPIR-V 反射出的 StageInput 映射为 jME3 的 VertexBuffer.Type</li>
 *   <li>根据顶点分量数选择对应的 VkFormat</li>
 *   <li>缓存已解析的顶点布局，避免重复反射</li>
 * </ul>
 */
final class VertexLayoutResolver {

    private final Map<Long, VkVertexInputInfo> cache = new HashMap<>();

    VertexLayoutResolver() {
    }

    VkVertexInputInfo getCached(int vertHash, int fragHash) {
        long cacheKey = ((long) vertHash << 32) | (fragHash & 0xFFFFFFFFL);
        return cache.get(cacheKey);
    }

    void cache(int vertHash, int fragHash, VkVertexInputInfo info) {
        long cacheKey = ((long) vertHash << 32) | (fragHash & 0xFFFFFFFFL);
        cache.put(cacheKey, info);
    }

    /**
     * 根据反射结果构建顶点输入信息。
     * 将着色器中的 StageInput 映射为 jME3 的 VertexBuffer.Type，并按 location 排序。
     */
    static VkVertexInputInfo buildVertexInputInfo(VkReflectionResult rr) {
        if (rr == null || rr.stageInputs == null || rr.stageInputs.isEmpty()) {
            return VkVertexInputInfo.empty();
        }

        List<VkVertexInputInfo.Attribute> attrs = new ArrayList<>();
        for (VkReflectionResult.StageInput si : rr.stageInputs) {
            com.jme3.scene.VertexBuffer.Type jmeType = mapShaderNameToJmeType(si.name);
            if (jmeType != null) {
                int vkFormat = componentsToVkFormat(si.components);
                attrs.add(new VkVertexInputInfo.Attribute(si.location, jmeType, si.components, vkFormat));
            }
        }

        attrs.sort((a, b) -> Integer.compare(a.location, b.location));
        return new VkVertexInputInfo(attrs.toArray(new VkVertexInputInfo.Attribute[0]));
    }

    /**
     * 将着色器中的变量名映射为 jME3 的 VertexBuffer.Type。
     * 支持 inPosition、a_position、m_texcoord 等多种命名前缀。
     */
    private static com.jme3.scene.VertexBuffer.Type mapShaderNameToJmeType(String shaderName) {
        if (shaderName == null || shaderName.isEmpty()) {
            return null;
        }
        String lower = shaderName.toLowerCase();
        if (lower.startsWith("in")) {
            lower = lower.substring(2);
        } else if (lower.startsWith("m_") || lower.startsWith("m")) {
            lower = lower.substring(lower.startsWith("m_") ? 2 : 1);
        } else if (lower.startsWith("a_") || lower.startsWith("a")) {
            lower = lower.substring(lower.startsWith("a_") ? 2 : 1);
        }

        switch (lower) {
            case "position":
            case "pos":
                return com.jme3.scene.VertexBuffer.Type.Position;
            case "texcoord":
            case "texcoord0":
            case "uv":
            case "uv0":
                return com.jme3.scene.VertexBuffer.Type.TexCoord;
            case "color":
            case "colour":
                return com.jme3.scene.VertexBuffer.Type.Color;
            case "normal":
            case "norm":
                return com.jme3.scene.VertexBuffer.Type.Normal;
            case "tangent":
            case "tan":
                return com.jme3.scene.VertexBuffer.Type.Tangent;
            case "boneweight":
                return com.jme3.scene.VertexBuffer.Type.BoneWeight;
            case "boneindex":
                return com.jme3.scene.VertexBuffer.Type.BoneIndex;
            case "hwboneweight":
                return com.jme3.scene.VertexBuffer.Type.HWBoneWeight;
            case "hwboneindex":
                return com.jme3.scene.VertexBuffer.Type.HWBoneIndex;
            case "texcoord2":
            case "uv2":
                return com.jme3.scene.VertexBuffer.Type.TexCoord2;
            case "texcoord3":
            case "uv3":
                return com.jme3.scene.VertexBuffer.Type.TexCoord3;
            case "texcoord4":
            case "uv4":
                return com.jme3.scene.VertexBuffer.Type.TexCoord4;
            case "texcoord5":
            case "uv5":
                return com.jme3.scene.VertexBuffer.Type.TexCoord5;
            case "texcoord6":
            case "uv6":
                return com.jme3.scene.VertexBuffer.Type.TexCoord6;
            case "texcoord7":
            case "uv7":
                return com.jme3.scene.VertexBuffer.Type.TexCoord7;
            case "texcoord8":
            case "uv8":
                return com.jme3.scene.VertexBuffer.Type.TexCoord8;
            case "instancedata":
                return com.jme3.scene.VertexBuffer.Type.InstanceData;
            case "size":
                return com.jme3.scene.VertexBuffer.Type.Size;
            case "binormal":
                return com.jme3.scene.VertexBuffer.Type.Binormal;
            default:
                if (lower.startsWith("morphtarget")) {
                    try {
                        int idx = Integer.parseInt(lower.substring("morphtarget".length()));
                        if (idx >= 0 && idx <= 13) {
                            return com.jme3.scene.VertexBuffer.Type.values()[
                                com.jme3.scene.VertexBuffer.Type.MorphTarget0.ordinal() + idx];
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                return null;
        }
    }

    /**
     * 根据顶点分量数选择对应的 VkFormat。
     */
    private static int componentsToVkFormat(int components) {
        switch (components) {
            case 1: return VK_FORMAT_R32_SFLOAT;
            case 2: return VK_FORMAT_R32G32_SFLOAT;
            case 3: return VK_FORMAT_R32G32B32_SFLOAT;
            default: return VK_FORMAT_R32G32B32A32_SFLOAT;
        }
    }

    void clear() {
        cache.clear();
    }
}
