package com.jme3.renderer.vulkan.shader;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.util.VulkanCacheDirectory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * 适配后 GLSL 的 SPIR-V 磁盘缓存。
 *
 * <p>{@code VulkanShaders} 每次启动都要把适配后的 GLSL 再跑一遍 glslang（Vulkan 1.2
 * target）。实测单阶段约 100 ms，是当前冷启动最大的一块开销；而这一步的输入
 * （{@code ShaderSourceExtractor} 产出的最终 GLSL）是确定性的，可以直接按源码哈希
 * 命中磁盘上的 SPIR-V，跳过整次编译。</p>
 *
 * <p>键 = {@code (schema 版本, 阶段, 最终 GLSL 源码)}；文件名
 * {@code spv-v1-<stage>-<sha256>.spv}。校验只看 SPIR-V 头（magic + 长度对齐），
 * 因为文件内容完全由我们自己的哈希决定；驱动/显卡差异由 {@code VkPipelineCache}
 * 那一层负责，SPIR-V 本身与设备无关。</p>
 *
 * <p>任何 IO 失败都降级为“缓存未命中”，不影响渲染。</p>
 */
public final class SpirvDiskCache {

    private static final Logger LOGGER = Logger.getLogger(SpirvDiskCache.class.getName());

    /** 缓存格式/生成逻辑版本；改动适配器或开启新优化时递增。 */
    private static final int SCHEMA_VERSION = 5;

    /** 单个 SPIR-V 模块上限（8 MB），异常大的模块直接不缓存。 */
    private static final long MAX_ENTRY_BYTES = 8L * 1024 * 1024;

    /** 最多保留的条目数，超出后按最后修改时间删除最旧的。 */
    private static final int MAX_ENTRIES = 1024;

    /** SPIR-V 魔数 {@code 0x07230203}，小端字节序。 */
    private static final int SPIRV_MAGIC = 0x07230203;

    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();

    private SpirvDiskCache() {
    }

    public static long hits() {
        return HITS.get();
    }

    public static long misses() {
        return MISSES.get();
    }

    public static void resetCounters() {
        HITS.set(0L);
        MISSES.set(0L);
    }

    /**
     * @param stage      {@code VkShaderStageFlagBits}
     * @param glsl       适配后的最终 GLSL
     * @return 缓存的 SPIR-V 字节；未命中/失效时返回 {@code null}
     */
    public static byte[] load(int stage, String glsl) {
        if (!VulkanRuntimeOptions.isShaderCacheEnabled()) {
            MISSES.incrementAndGet();
            return null;
        }
        Path file = cacheFile(stage, glsl);
        if (file == null) {
            MISSES.incrementAndGet();
            return null;
        }
        if (!Files.isRegularFile(file)) {
            MISSES.incrementAndGet();
            return null;
        }
        try {
            byte[] data = Files.readAllBytes(file);
            if (!looksLikeSpirv(data)) {
                LOGGER.warning("Discarding corrupt SPIR-V cache entry: " + file);
                deleteQuietly(file);
                MISSES.incrementAndGet();
                return null;
            }
            HITS.incrementAndGet();
            return data;
        } catch (IOException e) {
            MISSES.incrementAndGet();
            return null;
        }
    }

    /**
     * 写入 SPIR-V 缓存（原子写）。失败只记录日志。
     *
     * @param stage {@code VkShaderStageFlagBits}
     * @param glsl  适配后的最终 GLSL
     * @param spirv 刚编译出的 SPIR-V（position/limit 会被读取，不会修改）
     */
    public static void save(int stage, String glsl, ByteBuffer spirv) {
        if (spirv == null || !VulkanRuntimeOptions.isShaderCacheEnabled()) {
            return;
        }
        Path file = cacheFile(stage, glsl);
        if (file == null) {
            return;
        }
        int size = spirv.remaining();
        if (size < 20 || size > MAX_ENTRY_BYTES || (size & 3) != 0) {
            return;
        }
        byte[] data = new byte[size];
        ByteBuffer view = spirv.duplicate();
        view.position(0);
        view.limit(size);
        view.get(data);
        if (!looksLikeSpirv(data)) {
            return;
        }

        Path tmp = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid());
        try {
            Files.createDirectories(file.getParent());
            Files.write(tmp, data, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            prune();
        } catch (IOException e) {
            deleteQuietly(tmp);
            if (LOGGER.isLoggable(Level.FINE)) {
                LOGGER.fine("Failed to cache SPIR-V (" + e.getMessage() + ").");
            }
        }
    }

    /**
     * 删除整个 SPIR-V 缓存目录内容（测试/排障用）。
     */
    public static void clear() {
        Path dir = VulkanCacheDirectory.spirvDirectory();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(SpirvDiskCache::deleteQuietly);
        } catch (IOException ignored) {
            // 清理失败不影响运行
        }
    }

    // ==================================================================

    static Path cacheFile(int stage, String glsl) {
        if (glsl == null) {
            return null;
        }
        String hash = sha256(stage + "\u0000" + glsl);
        if (hash == null) {
            return null;
        }
        return VulkanCacheDirectory.spirvDirectory()
                .resolve("spv-v" + SCHEMA_VERSION + "-" + stage + "-" + hash + ".spv");
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static boolean looksLikeSpirv(byte[] data) {
        if (data.length < 20 || (data.length & 3) != 0) {
            return false;
        }
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(0) == SPIRV_MAGIC;
    }

    private static void prune() {
        Path dir = VulkanCacheDirectory.spirvDirectory();
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".spv"))
                    .forEach(entries::add);
        } catch (IOException e) {
            return;
        }
        if (entries.size() <= MAX_ENTRIES) {
            return;
        }
        entries.sort(Comparator.comparingLong(SpirvDiskCache::lastModified).reversed());
        for (int i = MAX_ENTRIES; i < entries.size(); i++) {
            deleteQuietly(entries.get(i));
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 清理失败不影响运行
        }
    }
}
