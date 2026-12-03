package com.jme3.renderer.vulkan.shader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpirvDiskCache} 的命中/校验规则（纯 IO，不需要 GPU）。
 */
class SpirvDiskCacheTest {

    private static final int VERT = 0x1;   // VK_SHADER_STAGE_VERTEX_BIT
    private static final int FRAG = 0x10;  // VK_SHADER_STAGE_FRAGMENT_BIT

    @TempDir
    Path cacheRoot;

    private String previousDir;

    @BeforeEach
    void useTempDirectory() {
        previousDir = System.getProperty("jme3.vulkan.pipelineCacheDir");
        System.setProperty("jme3.vulkan.pipelineCacheDir", cacheRoot.toString());
        SpirvDiskCache.resetCounters();
    }

    @AfterEach
    void restoreDirectory() {
        if (previousDir == null) {
            System.clearProperty("jme3.vulkan.pipelineCacheDir");
        } else {
            System.setProperty("jme3.vulkan.pipelineCacheDir", previousDir);
        }
    }

    /** 最小合法 SPIR-V：magic + version + generator + bound + schema + 一个 NOP。 */
    private static byte[] spirv(int extraWords) {
        ByteBuffer bb = ByteBuffer.allocate(20 + extraWords * 4).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0x07230203);   // magic
        bb.putInt(0x00010000);   // version 1.0
        bb.putInt(0);            // generator
        bb.putInt(1);            // bound
        bb.putInt(0);            // schema
        for (int i = 0; i < extraWords; i++) {
            bb.putInt(0);        // OpNop
        }
        return bb.array();
    }

    @Test
    void missThenHitRoundTrips() {
        byte[] module = spirv(4);
        String glsl = "void main() {}";

        assertNull(SpirvDiskCache.load(VERT, glsl), "cold cache must miss");
        assertEquals(1L, SpirvDiskCache.misses());

        SpirvDiskCache.save(VERT, glsl, ByteBuffer.wrap(module));
        assertArrayEquals(module, SpirvDiskCache.load(VERT, glsl));
        assertEquals(1L, SpirvDiskCache.hits());
    }

    @Test
    void stagesAndSourcesAreKeyedSeparately() {
        byte[] vertModule = spirv(2);
        byte[] fragModule = spirv(6);
        SpirvDiskCache.save(VERT, "void main() { a(); }", ByteBuffer.wrap(vertModule));
        SpirvDiskCache.save(FRAG, "void main() { b(); }", ByteBuffer.wrap(fragModule));

        assertArrayEquals(vertModule, SpirvDiskCache.load(VERT, "void main() { a(); }"));
        assertArrayEquals(fragModule, SpirvDiskCache.load(FRAG, "void main() { b(); }"));
        // 同一份源码换阶段 → 不同文件
        assertNull(SpirvDiskCache.load(FRAG, "void main() { a(); }"));
        assertNotEquals(
                SpirvDiskCache.cacheFile(VERT, "x"),
                SpirvDiskCache.cacheFile(FRAG, "x"));
    }

    @Test
    void corruptEntryIsDiscarded() throws Exception {
        String glsl = "void main() {}";
        SpirvDiskCache.save(VERT, glsl, ByteBuffer.wrap(spirv(1)));
        Path file = SpirvDiskCache.cacheFile(VERT, glsl);
        assertNotNull(file);
        assertTrue(Files.isRegularFile(file));

        Files.write(file, new byte[] {1, 2, 3, 4, 5, 6, 7, 8,
            9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20});
        assertNull(SpirvDiskCache.load(VERT, glsl), "bad magic must not be used");
        assertTrue(!Files.exists(file), "corrupt entry should be deleted");
    }

    @Test
    void invalidModuleIsNotStored() {
        String glsl = "void main() {}";
        // 长度不是 4 的倍数
        SpirvDiskCache.save(VERT, glsl, ByteBuffer.wrap(new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8,
            9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20}));
        assertNull(SpirvDiskCache.load(VERT, glsl));
        // 魔数不对
        SpirvDiskCache.save(VERT, glsl, ByteBuffer.wrap(new byte[24]));
        assertNull(SpirvDiskCache.load(VERT, glsl));
    }

    @Test
    void disablingThePropertySkipsCache() {
        String glsl = "void main() {}";
        SpirvDiskCache.save(VERT, glsl, ByteBuffer.wrap(spirv(1)));
        System.setProperty("jme3.vulkan.shaderCache", "false");
        try {
            assertNull(SpirvDiskCache.load(VERT, glsl));
        } finally {
            System.clearProperty("jme3.vulkan.shaderCache");
        }
        // 恢复后仍能命中之前写入的条目
        assertNotNull(SpirvDiskCache.load(VERT, glsl));
    }

    @Test
    void fileNameUsesStageAndHash() {
        Path file = SpirvDiskCache.cacheFile(VERT, "void main() {}");
        assertNotNull(file);
        String name = file.getFileName().toString();
        assertTrue(name.matches("spv-v\\d+-1-[0-9a-f]{64}\\.spv"), name);
        assertTrue(name.endsWith(".spv"), name);
        assertEquals("spv", file.getParent().getFileName().toString());
    }
}
