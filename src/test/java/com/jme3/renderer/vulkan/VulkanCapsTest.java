package com.jme3.renderer.vulkan;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 Vulkan 后端声明的 Caps/Limits 既能让标准 jME3 材质选中目标 Technique，
 * 又能如实反映传入的设备能力。
 */
class VulkanCapsTest {

    /** VK_SAMPLE_COUNT_1_BIT | 2 | 4 | 8 | 16，多数桌面 GPU 的典型上报值。 */
    private static final int SAMPLE_COUNTS_UP_TO_16 = 0x1 | 0x2 | 0x4 | 0x8 | 0x10;

    private static final VulkanDeviceLimits DEVICE = VulkanDeviceLimits.builder()
            .device("Test Device", 0x10DE, 0x2684, 4202496, 2000000000)
            .imageDimensions(8192, 2048, 8192)
            .maxImageArrayLayers(2048)
            .maxColorAttachments(6)
            .maxFramebufferSize(16384, 16384)
            .bufferRanges(65536, 1 << 27)
            .vertexInputs(32, 32)
            .descriptorsPerStage(1_048_576, 1_048_576, 1_048_576)
            .maxPushConstantsSize(256)
            .framebufferSampleCounts(SAMPLE_COUNTS_UP_TO_16)
            .maxSamplerAnisotropy(16f)
            .minBufferOffsetAlignment(256, 32)
            .build();

    private static final EnumSet<Caps> CAPS = EnumSet.noneOf(Caps.class);
    private static final EnumMap<Limits, Integer> LIMITS = new EnumMap<>(Limits.class);

    private static AssetManager assets;

    @BeforeAll
    static void setUp() {
        VulkanCaps.populate(CAPS, LIMITS, DEVICE);

        assets = new DesktopAssetManager(true);
        assets.registerLocator("/", ClasspathLocator.class);
        assets.registerLoader(J3MLoader.class, "j3md", "j3m");
    }

    @Test
    void declaresAllShaderLanguageCapsUsedByStockMaterials() {
        assertTrue(CAPS.containsAll(EnumSet.of(
                Caps.GLSL100, Caps.GLSL110, Caps.GLSL120, Caps.GLSL130,
                Caps.GLSL140, Caps.GLSL150, Caps.GLSL300,
                Caps.GLSL310, Caps.GLSL330, Caps.GLSL450)), CAPS.toString());
    }

    @Test
    void advancedRenderTargetCapsAreDeclared() {
        assertTrue(CAPS.contains(Caps.FrameBufferMRT), CAPS.toString());
        assertTrue(CAPS.contains(Caps.FrameBufferMultisample), CAPS.toString());
        assertTrue(CAPS.contains(Caps.TextureShadowCompare), CAPS.toString());
        assertEquals(Integer.valueOf(8), LIMITS.get(Limits.FrameBufferSamples));
    }

    @Test
    void limitsFollowTheDeviceSnapshot() {
        assertEquals(Integer.valueOf(8192), LIMITS.get(Limits.TextureSize));
        assertEquals(Integer.valueOf(8192), LIMITS.get(Limits.CubemapSize));
        assertEquals(Integer.valueOf(16384), LIMITS.get(Limits.RenderBufferSize));
        assertEquals(Integer.valueOf(6), LIMITS.get(Limits.FrameBufferMrtAttachments));
        assertEquals(Integer.valueOf(6), LIMITS.get(Limits.FrameBufferAttachments));
        assertEquals(Integer.valueOf(32), LIMITS.get(Limits.VertexAttributes));
        assertEquals(Integer.valueOf(65536), LIMITS.get(Limits.UniformBufferObjectMaxBlockSize));
        assertEquals(Integer.valueOf(1 << 27), LIMITS.get(Limits.ShaderStorageBufferObjectMaxBlockSize));
        assertEquals(Integer.valueOf(16), LIMITS.get(Limits.TextureAnisotropy));
        // 4096 = 65536 / 16，与旧硬编码值一致，但现在来自设备 UBO 范围。
        assertEquals(Integer.valueOf(4096), LIMITS.get(Limits.VertexUniformVectors));
        // "无限制" 的 1048576 被夹逼到 32。
        assertEquals(Integer.valueOf(32), LIMITS.get(Limits.VertexTextureUnits));
        assertEquals(Integer.valueOf(32), LIMITS.get(Limits.FragmentTextureUnits));
    }

    @Test
    void sampleCountReflectsDeviceAndIsCappedAtValidatedValue() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .framebufferSampleCounts(0x1 | 0x2 | 0x4 | 0x8)
                .build());
        assertEquals(Integer.valueOf(8), limits.get(Limits.FrameBufferSamples));

        // 只支持 2x 的设备不能被告知有 4x。
        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .framebufferSampleCounts(0x1 | 0x2)
                .build());
        assertEquals(Integer.valueOf(2), limits.get(Limits.FrameBufferSamples));

        // 颜色支持 8x、深度只支持 4x 时取交集。
        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .framebufferSampleCounts(0x1 | 0x2 | 0x4 | 0x8, 0x1 | 0x2 | 0x4)
                .build());
        assertEquals(Integer.valueOf(4), limits.get(Limits.FrameBufferSamples));
    }

    @Test
    void multisampleCapIsOnlyDeclaredWhenTheDeviceSupportsIt() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .framebufferSampleCounts(0x1)
                .build());
        assertFalse(caps.contains(Caps.FrameBufferMultisample), caps.toString());
        assertEquals(Integer.valueOf(1), limits.get(Limits.FrameBufferSamples));
    }

    @Test
    void mainWindowMultisampleCapFollowsTheRequestedSampleCount() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits, DEVICE, 1);
        assertFalse(caps.contains(Caps.Multisample), "no main-window MSAA requested");

        VulkanCaps.populate(caps, limits, DEVICE, 4);
        assertTrue(caps.contains(Caps.Multisample),
                "main-window MSAA at 4x must be declared: " + caps);
    }

    @Test
    void conservativeDefaultsKeepTheLegacyNumbers() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits);

        assertEquals(Integer.valueOf(16384), limits.get(Limits.TextureSize));
        assertEquals(Integer.valueOf(16384), limits.get(Limits.CubemapSize));
        assertEquals(Integer.valueOf(4096), limits.get(Limits.VertexUniformVectors));
        assertEquals(Integer.valueOf(4), limits.get(Limits.FrameBufferSamples));
        assertTrue(caps.contains(Caps.FrameBufferMultisample));
    }

    @Test
    void textureAndFormatCapsAreDeclared() {
        assertTrue(CAPS.containsAll(EnumSet.of(
                Caps.TextureArray,
                Caps.FloatTexture, Caps.HalfFloatTexture,
                Caps.IntegerTexture, Caps.PackedFloatTexture, Caps.SharedExponentTexture,
                Caps.TextureCompressionS3TC, Caps.TextureCompressionRGTC,
                Caps.TextureCompressionBPTC, Caps.TextureCompressionETC1,
                Caps.TextureCompressionETC2)), CAPS.toString());
        assertTrue(CAPS.contains(Caps.Depth24), CAPS.toString());
        assertTrue(CAPS.contains(Caps.Depth32), CAPS.toString());
        assertTrue(CAPS.contains(Caps.FloatDepthBuffer), CAPS.toString());
        assertTrue(CAPS.contains(Caps.FrameBufferBlit), CAPS.toString());
        assertTrue(CAPS.contains(Caps.SeamlessCubemap), CAPS.toString());
    }

    @Test
    void anisotropicFilteringFollowsTheDevice() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .maxSamplerAnisotropy(16f)
                .build());
        assertTrue(caps.contains(Caps.TextureFilterAnisotropic), caps.toString());
        assertEquals(Integer.valueOf(16), limits.get(Limits.TextureAnisotropy));

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .maxSamplerAnisotropy(1f)
                .build());
        assertFalse(caps.contains(Caps.TextureFilterAnisotropic), caps.toString());
        assertEquals(Integer.valueOf(1), limits.get(Limits.TextureAnisotropy));
    }

    @Test
    void unsupportedCapsAreNotDeclared() {
        assertFalse(CAPS.contains(Caps.GeometryShader), CAPS.toString());
        assertFalse(CAPS.contains(Caps.TesselationShader), CAPS.toString());
        assertFalse(CAPS.contains(Caps.Multisample),
                "main-window MSAA is not implemented yet");
        assertFalse(CAPS.contains(Caps.TextureMultisample), CAPS.toString());
        assertFalse(CAPS.contains(Caps.TextureBuffer), CAPS.toString());
    }

    @Test
    void tessellationAndGeometryCapsFollowDeviceFeatures() {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .shaderStages(true, true)
                .build());
        assertTrue(caps.contains(Caps.TesselationShader), caps.toString());
        assertTrue(caps.contains(Caps.GeometryShader), caps.toString());

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .shaderStages(true, false)
                .build());
        assertTrue(caps.contains(Caps.TesselationShader), caps.toString());
        assertFalse(caps.contains(Caps.GeometryShader), caps.toString());

        VulkanCaps.populate(caps, limits, VulkanDeviceLimits.builder()
                .shaderStages(false, false)
                .build());
        assertFalse(caps.contains(Caps.TesselationShader), caps.toString());
        assertFalse(caps.contains(Caps.GeometryShader), caps.toString());
    }

    @Test
    void defaultTechniqueOfStockMaterialsIsSelectable() {
        assertTechniqueSelectable("Common/MatDefs/Misc/Unshaded.j3md");
        assertTechniqueSelectable("Common/MatDefs/Light/Lighting.j3md");
        assertTechniqueSelectable("Common/MatDefs/Light/PBRLighting.j3md");
        assertTechniqueSelectable("Common/MatDefs/Misc/Sky.j3md");
    }

    private static void assertTechniqueSelectable(String j3mdPath) {
        Object loaded = assets.loadAsset(j3mdPath);
        assertNotNull(loaded, "cannot load " + j3mdPath);
        MaterialDef def = (MaterialDef) loaded;

        List<TechniqueDef> techniques = def.getTechniqueDefs(TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        assertFalse(techniques.isEmpty(), j3mdPath + " has no default technique");

        boolean selectable = false;
        StringBuilder required = new StringBuilder();
        for (TechniqueDef technique : techniques) {
            required.append(technique.getRequiredCaps()).append(' ');
            if (CAPS.containsAll(technique.getRequiredCaps())) {
                selectable = true;
            }
        }
        assertTrue(selectable, j3mdPath + " is not selectable, required caps: " + required);
    }
}
