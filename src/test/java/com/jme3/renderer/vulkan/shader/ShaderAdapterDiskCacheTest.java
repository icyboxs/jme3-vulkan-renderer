package com.jme3.renderer.vulkan.shader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ShaderAdapterDiskCache} 的序列化/校验规则（纯 IO，不需要 GPU）。
 */
class ShaderAdapterDiskCacheTest {

    @TempDir
    Path cacheRoot;

    private String previousDir;

    @BeforeEach
    void useTempDirectory() {
        previousDir = System.getProperty("jme3.vulkan.pipelineCacheDir");
        System.setProperty("jme3.vulkan.pipelineCacheDir", cacheRoot.toString());
        ShaderAdapterDiskCache.resetCounters();
    }

    @AfterEach
    void restoreDirectory() {
        if (previousDir == null) {
            System.clearProperty("jme3.vulkan.pipelineCacheDir");
        } else {
            System.setProperty("jme3.vulkan.pipelineCacheDir", previousDir);
        }
        System.clearProperty("jme3.vulkan.shaderCache");
    }

    private static VulkanShaderAdapter.Result result(String vert, String frag) {
        return new VulkanShaderAdapter.Result(vert, null, null, null, frag,
                Arrays.asList("g_WorldViewProjectionMatrix", "m_Time"),
                Collections.singletonList("mat4 g_WorldMatrix"),
                Arrays.asList("m_DiffuseMap"),
                Collections.singletonList("normalized 3 samplers"));
    }

    @Test
    void roundTripPreservesEveryField() {
        String vert = "#version 450\nvoid main() { gl_Position = vec4(0.0); }";
        String frag = "#version 450\nlayout(location=0) out vec4 o;\nvoid main() { o = vec4(1.0); }";

        assertNull(ShaderAdapterDiskCache.load(vert, frag), "cold cache must miss");

        ShaderAdapterDiskCache.save(vert, frag, result(vert, frag));
        VulkanShaderAdapter.Result loaded = ShaderAdapterDiskCache.load(vert, frag);

        assertNotNull(loaded);
        assertEquals(vert, loaded.vertGlsl);
        assertEquals(frag, loaded.fragGlsl);
        assertEquals(Arrays.asList("g_WorldViewProjectionMatrix", "m_Time"), loaded.uboMembers);
        assertEquals(Collections.singletonList("m_DiffuseMap"), loaded.samplers);
        assertEquals(Collections.singletonList("normalized 3 samplers"), loaded.warnings);
        assertEquals(1L, ShaderAdapterDiskCache.hits());
    }

    @Test
    void nullFragmentStageIsSupported() {
        String vert = "void main() {}";
        ShaderAdapterDiskCache.save(vert, null, result(vert, null));

        VulkanShaderAdapter.Result loaded = ShaderAdapterDiskCache.load(vert, null);
        assertNotNull(loaded);
        assertEquals(vert, loaded.vertGlsl);
        assertNull(loaded.fragGlsl);
    }

    @Test
    void entriesAreKeyedByBothSources() {
        assertNotEquals(
                ShaderAdapterDiskCache.cacheFile("a", "b"),
                ShaderAdapterDiskCache.cacheFile("a", "c"));
        assertNotEquals(
                ShaderAdapterDiskCache.cacheFile("a", null),
                ShaderAdapterDiskCache.cacheFile(null, "a"));
    }

    @Test
    void corruptEntryIsDiscardedAndDeleted() throws Exception {
        String vert = "void main() {}";
        ShaderAdapterDiskCache.save(vert, null, result(vert, null));
        Path file = ShaderAdapterDiskCache.cacheFile(vert, null);
        assertNotNull(file);

        Files.write(file, new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12});
        assertNull(ShaderAdapterDiskCache.load(vert, null));
        assertTrue(!Files.exists(file), "corrupt entry should be deleted");
    }

    @Test
    void truncatedPayloadIsDiscarded() throws Exception {
        String vert = "void main() {}";
        ShaderAdapterDiskCache.save(vert, null, result(vert, null));
        Path file = ShaderAdapterDiskCache.cacheFile(vert, null);
        assertNotNull(file);

        byte[] all = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(all, all.length - 6));
        assertNull(ShaderAdapterDiskCache.load(vert, null));
    }

    @Test
    void disablingThePropertySkipsCache() {
        String vert = "void main() {}";
        ShaderAdapterDiskCache.save(vert, null, result(vert, null));
        System.setProperty("jme3.vulkan.shaderCache", "false");

        assertNull(ShaderAdapterDiskCache.load(vert, null));

        System.clearProperty("jme3.vulkan.shaderCache");
        assertNotNull(ShaderAdapterDiskCache.load(vert, null));
    }

    @Test
    void fileLivesUnderAdapterSubdirectory() {
        Path file = ShaderAdapterDiskCache.cacheFile("v", "f");
        assertNotNull(file);
        assertEquals("adapter", file.getParent().getFileName().toString());
        assertTrue(file.getFileName().toString().matches("adapter-v\\d+-[0-9a-f]{64}\\.bin"),
                file.toString());
    }
}
