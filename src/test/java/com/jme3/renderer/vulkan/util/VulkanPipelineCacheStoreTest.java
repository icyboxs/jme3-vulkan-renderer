package com.jme3.renderer.vulkan.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VulkanPipelineCacheStore} 的清理/校验规则测试（纯 IO，不需要 GPU）。
 */
class VulkanPipelineCacheStoreTest {

    private static final int VENDOR = 0x10DE;
    private static final int DEVICE = 0x2684;
    private static final byte[] UUID = {
        1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16
    };
    private static final byte[] OTHER_UUID = {
        9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9
    };

    /** 构造一个头部合法的假 blob（32 字节头 + payload）。 */
    private static byte[] blob(int payloadBytes, int vendor, int device, byte[] uuid) {
        ByteBuffer bb = ByteBuffer.allocate(32 + payloadBytes).order(ByteOrder.nativeOrder());
        bb.putInt(32).putInt(1).putInt(vendor).putInt(device).put(uuid);
        for (int i = 0; i < payloadBytes; i++) {
            bb.put((byte) i);
        }
        return bb.array();
    }

    private static VulkanPipelineCacheStore store(Path dir, long maxBytes) {
        return VulkanPipelineCacheStore.open(dir, VENDOR, DEVICE, UUID, maxBytes, true);
    }

    @Test
    void saveThenLoadRoundTrips(@TempDir Path dir) {
        byte[] data = blob(64, VENDOR, DEVICE, UUID);
        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            cache.save(ByteBuffer.wrap(data));
            assertEquals(data.length, cache.savedBytes());
            assertTrue(Files.isRegularFile(cache.file()), "blob file should exist");

            try (VulkanPipelineCacheStore reopened = store(dir, 1 << 20)) {
                assertArrayEquals(data, reopened.load());
                assertEquals(data.length, reopened.loadedBytes());
            }
        }
    }

    @Test
    void missingFileLoadsAsColdStart(@TempDir Path dir) {
        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            assertNull(cache.load());
            assertEquals(0L, cache.loadedBytes());
        }
    }

    @Test
    void blobFromAnotherDeviceIsDiscarded(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, UUID));
        Files.createDirectories(dir);
        // 头部里的 deviceID 与当前设备不符
        Files.write(file, blob(16, VENDOR, 0x1234, UUID));

        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            assertNull(cache.load());
            assertFalse(Files.exists(file), "incompatible blob must be deleted");
        }
    }

    @Test
    void blobFromAnotherDriverIsDiscarded(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, UUID));
        Files.createDirectories(dir);
        Files.write(file, blob(16, VENDOR, DEVICE, OTHER_UUID));

        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            assertNull(cache.load());
            assertFalse(Files.exists(file), "blob with a different pipelineCacheUUID must be deleted");
        }
    }

    @Test
    void truncatedOrCorruptBlobIsDiscarded(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, UUID));
        Files.createDirectories(dir);
        Files.write(file, new byte[] {1, 2, 3});

        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            assertNull(cache.load());
            assertFalse(Files.exists(file));
        }
    }

    @Test
    void oversizedBlobIsNotWritten(@TempDir Path dir) {
        byte[] data = blob(4096, VENDOR, DEVICE, UUID);
        try (VulkanPipelineCacheStore cache = store(dir, 1024)) {
            cache.save(ByteBuffer.wrap(data));
            assertEquals(0L, cache.savedBytes());
            assertFalse(Files.exists(cache.file()));
        }
    }

    @Test
    void onlyTheNewestBlobsPerDeviceAreKept(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir);
        // 三个不同驱动版本（UUID）的旧 blob
        for (int i = 0; i < 3; i++) {
            byte[] uuid = new byte[16];
            uuid[0] = (byte) (100 + i);
            Files.write(dir.resolve(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, uuid)),
                    blob(8, VENDOR, DEVICE, uuid));
            Files.setLastModifiedTime(
                    dir.resolve(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, uuid)),
                    java.nio.file.attribute.FileTime.fromMillis(1_000_000L + i * 10_000L));
        }

        try (VulkanPipelineCacheStore cache = store(dir, 1 << 20)) {
            cache.save(ByteBuffer.wrap(blob(32, VENDOR, DEVICE, UUID)));
            List<String> names;
            try (Stream<Path> stream = Files.list(dir)) {
                names = stream.map(p -> p.getFileName().toString())
                        .filter(n -> n.endsWith(".bin"))
                        .collect(Collectors.toList());
            }
            assertEquals(2, names.size(), "should keep at most 2 blobs per device: " + names);
            assertTrue(names.contains(VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, UUID)));
        }
    }

    @Test
    void lockIsExclusiveAcrossInstances(@TempDir Path dir) {
        try (VulkanPipelineCacheStore first = store(dir, 1 << 20);
                VulkanPipelineCacheStore second = store(dir, 1 << 20)) {
            // 第一个实例持有锁；第二个实例抢不到锁，只能读，写盘应被跳过。
            byte[] data = blob(32, VENDOR, DEVICE, UUID);
            second.save(ByteBuffer.wrap(data));
            assertEquals(0L, second.savedBytes());
            assertFalse(Files.exists(second.file()), "read-only instance must not write");

            first.save(ByteBuffer.wrap(data));
            assertEquals(data.length, first.savedBytes());
        }
    }

    @Test
    void fileNameEncodesDeviceAndUuid(@TempDir Path dir) {
        String name = VulkanPipelineCacheStore.fileName(VENDOR, DEVICE, UUID);
        assertTrue(name.startsWith("pipeline-v1-000010de-00002684-"), name);
        assertTrue(name.endsWith(".bin"), name);
        assertTrue(name.contains("0102030405"), name);
    }

    @Test
    void defaultDirectoryHonoursSystemProperty() {
        String previous = System.getProperty("jme3.vulkan.pipelineCacheDir");
        System.setProperty("jme3.vulkan.pipelineCacheDir", "P:\\custom-cache");
        try {
            assertEquals("P:\\custom-cache", VulkanPipelineCacheStore.defaultDirectory().toString());
        } finally {
            if (previous == null) {
                System.clearProperty("jme3.vulkan.pipelineCacheDir");
            } else {
                System.setProperty("jme3.vulkan.pipelineCacheDir", previous);
            }
        }
    }
}
