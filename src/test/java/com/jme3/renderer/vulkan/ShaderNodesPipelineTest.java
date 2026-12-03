package com.jme3.renderer.vulkan;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.material.plugins.ShaderNodeDefinitionLoader;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.vulkan.shader.GlslToSpirv;
import com.jme3.renderer.vulkan.shader.ShaderSourceExtractor;
import com.jme3.shader.DefineList;
import com.jme3.shader.Shader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * 验证 ShaderNodes 材质（{@code .j3sn} + {@code ShaderGenerator}）能走通
 * jME3 生成器 → Vulkan 适配器 → SPIR-V 全链路。
 */
class ShaderNodesPipelineTest {

    private static AssetManager assets;
    private static EnumSet<Caps> caps;

    @BeforeAll
    static void setUp() {
        assets = new DesktopAssetManager(true);
        assets.registerLocator("/", ClasspathLocator.class);
        assets.registerLoader(J3MLoader.class, "j3md", "j3m");
        assets.registerLoader(ShaderNodeDefinitionLoader.class, "j3sn");

        caps = EnumSet.noneOf(Caps.class);
        VulkanCaps.populate(caps, new EnumMap<Limits, Integer>(Limits.class));
    }

    @Test
    void unshadedNodesMaterialCompilesForVulkan() {
        MaterialDef def = (MaterialDef) assets.loadAsset("Common/MatDefs/Misc/UnshadedNodes.j3md");
        List<TechniqueDef> techniques = def.getTechniqueDefs(TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        assertFalse(techniques.isEmpty(), "UnshadedNodes has no default technique");

        TechniqueDef technique = techniques.get(0);
        DefineList defines = technique.createDefineList();
        for (String name : technique.getDefineNames()) {
            if (name == null) {
                continue;
            }
            Integer id = technique.getShaderParamDefineId(name);
            if (id == null) {
                continue;
            }
            String upper = name.toUpperCase();
            if (upper.contains("COLORMAP") || upper.contains("LIGHTMAP")
                    || upper.contains("VERTEXCOLOR") || upper.contains("DISCARD")
                    || upper.equals("HAS_COLOR")) {
                enableDefine(defines, id);
            }
        }

        Shader shader = technique.getShader(assets, caps, defines);
        assertNotNull(shader, "ShaderGenerator produced no shader");

        ShaderSourceExtractor extractor = new ShaderSourceExtractor();
        ShaderSourceExtractor.CachedShaderData data = extractor.getOrBuild(shader);

        assertNotNull(data.finalVertSrc, "generated vertex shader is missing");
        assertNotNull(data.finalFragSrc, "generated fragment shader is missing");
        assertTrue(data.finalVertSrc.startsWith("#version 450"), data.finalVertSrc);
        // 适配过的 stage 一定带 Vulkan 侧资源块：普通 uniform 进 VkDefaultUniforms，
        // per-object uniform 进 VkPerObject（单元测试环境 push constant 预算默认非 0）。
        // 注意：如果该 shader 一个 uniform 都不用（shader-nodes 生成的极简 stage），
        // 两个块都可能不存在——这属于正常结果。
        assertTrue(data.finalFragSrc.contains("VkDefaultUniforms")
                        || data.finalFragSrc.contains("VkPerObject")
                        || !data.finalFragSrc.contains("uniform "),
                "adapted fragment shader should contain a Vulkan resource block: " + data.finalFragSrc);
        assertNotNull(GlslToSpirv.compileVulkan(data.finalVertSrc, VK_SHADER_STAGE_VERTEX_BIT));
        assertNotNull(GlslToSpirv.compileVulkan(data.finalFragSrc, VK_SHADER_STAGE_FRAGMENT_BIT));
    }

    private static void enableDefine(DefineList defines, int id) {
        try {
            defines.set(id, true);
        } catch (RuntimeException e) {
            defines.set(id, 1);
        }
    }
}
