package com.jme3.renderer.vulkan.shader;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;
import com.jme3.renderer.vulkan.util.VulkanCacheDirectory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * GLSL 适配结果（{@link VulkanShaderAdapter.Result}）的磁盘缓存。
 *
 * <p>{@code VulkanShaderAdapter.adapt()} 每进程要跑 glslang(OpenGL 4.5) → SPIRV-Cross →
 * 规范化 → glslang(Vulkan) 中的前三步，实测 3 组 PBR 材质约 660 ms，而且这部分
 * {@code VkPipelineCache} 覆盖不到。适配是纯函数（同样输入必得同样输出），因此按
 * 输入源码哈希缓存整个 {@code Result} 即可。</p>
 *
 * <p>键 = {@code (schema, vertWithDefines, fragWithDefines)}；文件名
 * {@code adapter-v1-<sha256>.bin}。升级适配器逻辑时递增 {@link #SCHEMA_VERSION}。</p>
 */
public final class ShaderAdapterDiskCache {

    private static final Logger LOGGER = Logger.getLogger(ShaderAdapterDiskCache.class.getName());

    /** 结果格式版本；适配器输出变化时必须递增。 */
    private static final int SCHEMA_VERSION = 5;

    private static final int MAGIC = 0x4A4D564B; // "JMVK"

    private static final int MAX_ENTRIES = 512;
    private static final long MAX_ENTRY_BYTES = 4L * 1024 * 1024;

    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();

    private ShaderAdapterDiskCache() {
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
     * @return 缓存的结果；未命中/损坏/禁用时返回 {@code null}
     */
    // 兼容旧调用（只有 vert/frag 两个 stage）
    static VulkanShaderAdapter.Result load(String vertWithDefines, String fragWithDefines) {
        return load(vertWithDefines, null, null, null, fragWithDefines);
    }

    static VulkanShaderAdapter.Result load(String vertWithDefines, String tescWithDefines,
            String teseWithDefines, String geomWithDefines, String fragWithDefines) {
        if (!VulkanRuntimeOptions.isShaderCacheEnabled()) {
            MISSES.incrementAndGet();
            return null;
        }
        Path file = cacheFile(vertWithDefines, tescWithDefines, teseWithDefines,
                geomWithDefines, fragWithDefines);
        if (file == null || !Files.isRegularFile(file)) {
            MISSES.incrementAndGet();
            return null;
        }
        try {
            byte[] data = Files.readAllBytes(file);
            VulkanShaderAdapter.Result result = deserialize(data);
            if (result == null) {
                LOGGER.warning("Discarding corrupt shader adapter cache entry: " + file);
                deleteQuietly(file);
                MISSES.incrementAndGet();
                return null;
            }
            HITS.incrementAndGet();
            return result;
        } catch (IOException e) {
            MISSES.incrementAndGet();
            return null;
        }
    }

    // 兼容旧调用（只有 vert/frag 两个 stage）
    static void save(String vertWithDefines, String fragWithDefines,
            VulkanShaderAdapter.Result result) {
        save(vertWithDefines, null, null, null, fragWithDefines, result);
    }

    static void save(String vertWithDefines, String tescWithDefines,
            String teseWithDefines, String geomWithDefines, String fragWithDefines,
            VulkanShaderAdapter.Result result) {
        if (result == null || !VulkanRuntimeOptions.isShaderCacheEnabled()) {
            return;
        }
        Path file = cacheFile(vertWithDefines, tescWithDefines, teseWithDefines,
                geomWithDefines, fragWithDefines);
        if (file == null) {
            return;
        }
        byte[] data = serialize(result);
        if (data.length > MAX_ENTRY_BYTES) {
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
                LOGGER.fine("Failed to cache shader adapter result (" + e.getMessage() + ").");
            }
        }
    }

    /**
     * 清空适配缓存目录（测试/排障用）。
     */
    public static void clear() {
        Path dir = VulkanCacheDirectory.root().resolve("adapter");
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(ShaderAdapterDiskCache::deleteQuietly);
        } catch (IOException ignored) {
            // 清理失败不影响运行
        }
    }

    // ==================================================================

    // 兼容旧调用（只有 vert/frag 两个 stage）
    static Path cacheFile(String vertWithDefines, String fragWithDefines) {
        return cacheFile(vertWithDefines, null, null, null, fragWithDefines);
    }

    static Path cacheFile(String vertWithDefines, String tescWithDefines,
            String teseWithDefines, String geomWithDefines, String fragWithDefines) {
        // push constant 预算会影响改写结果，必须进入 key，否则开关切换会命中旧缓存。
        // C10 同一形态的第二项：maxVertexOutputComponents 预算只在 INSTANCE_SSBO marker
        // 在场时参与改写（预算不足会回退 uniform 变体）——预算随之只进 marker 条目的键，
        // 非 marker 条目的哈希与历史完全一致（存量缓存零失效，跨机预算不同也互不污染）。
        boolean instanceSsbo = containsMarker(vertWithDefines) || containsMarker(tescWithDefines)
                || containsMarker(teseWithDefines) || containsMarker(geomWithDefines)
                || containsMarker(fragWithDefines);
        String hash = sha256(SCHEMA_VERSION + "\u0000"
                + VulkanShaderNormalizer.getMaxPushConstantBytes() + "\u0000"
                + (instanceSsbo
                        ? VulkanShaderNormalizer.INSTANCE_SSBO_VARIANT_VERSION + "\u0000"
                                + VulkanShaderNormalizer.getMaxVertexOutputComponents()
                                + "\u0000" : "")
                + (vertWithDefines == null ? "" : vertWithDefines) + "\u0000"
                + (tescWithDefines == null ? "" : tescWithDefines) + "\u0000"
                + (teseWithDefines == null ? "" : teseWithDefines) + "\u0000"
                + (geomWithDefines == null ? "" : geomWithDefines) + "\u0000"
                + (fragWithDefines == null ? "" : fragWithDefines));
        if (hash == null) {
            return null;
        }
        return VulkanCacheDirectory.root().resolve("adapter")
                .resolve("adapter-v" + SCHEMA_VERSION + "-" + hash + ".bin");
    }

    private static boolean containsMarker(String source) {
        return source != null && source.contains("#define "
                + VulkanShaderNormalizer.INSTANCE_SSBO_MARKER);
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(input.getBytes(StandardCharsets.UTF_8));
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

    private static byte[] serialize(VulkanShaderAdapter.Result result) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(4096);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(SCHEMA_VERSION);
            writeString(out, result.vertGlsl);
            writeString(out, result.tescGlsl);
            writeString(out, result.teseGlsl);
            writeString(out, result.geomGlsl);
            writeString(out, result.fragGlsl);
            writeList(out, result.uboMembers);
            writeList(out, result.pushConstantMembers);
            writeList(out, result.samplers);
            writeList(out, result.warnings);
        } catch (IOException e) {
            return new byte[0];
        }
        return bytes.toByteArray();
    }

    private static VulkanShaderAdapter.Result deserialize(byte[] data) {
        if (data.length < 8) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC || in.readInt() != SCHEMA_VERSION) {
                return null;
            }
            String vert = readString(in);
            String tesc = readString(in);
            String tese = readString(in);
            String geom = readString(in);
            String frag = readString(in);
            List<String> uboMembers = readList(in);
            List<String> pushConstantMembers = readList(in);
            List<String> samplers = readList(in);
            List<String> warnings = readList(in);
            if (vert == null && tesc == null && tese == null && geom == null && frag == null) {
                return null;
            }
            return new VulkanShaderAdapter.Result(vert, tesc, tese, geom, frag,
                    uboMembers, pushConstantMembers, samplers, warnings);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            return null;
        }
        if (length > in.available()) {
            throw new EOFException("string length " + length + " exceeds remaining bytes");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeList(DataOutputStream out, List<String> values) throws IOException {
        if (values == null) {
            out.writeInt(-1);
            return;
        }
        out.writeInt(values.size());
        for (String value : values) {
            writeString(out, value);
        }
    }

    private static List<String> readList(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 0) {
            return new ArrayList<>();
        }
        if (size > 100_000) {
            throw new EOFException("list size " + size + " looks corrupt");
        }
        List<String> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            values.add(readString(in));
        }
        return values;
    }

    private static void prune() {
        Path dir = VulkanCacheDirectory.root().resolve("adapter");
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".bin"))
                    .forEach(entries::add);
        } catch (IOException e) {
            return;
        }
        if (entries.size() <= MAX_ENTRIES) {
            return;
        }
        entries.sort(Comparator.comparingLong(ShaderAdapterDiskCache::lastModified).reversed());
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
