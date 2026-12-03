package com.jme3.renderer.vulkan.util;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * {@code VkPipelineCache} 的磁盘持久化。
 *
 * <p>驱动的管线缓存 blob 与「设备 + 驱动版本」强绑定：blob 头部的
 * {@code pipelineCacheUUID} 一旦变化（换卡、升级驱动），旧数据要么被驱动忽略，
 * 要么让 {@code vkCreatePipelineCache} 返回 {@code VK_ERROR_INCOMPATIBLE_DRIVER}。
 * 因此这里的清理规则是：</p>
 *
 * <ul>
 *   <li>文件名带上 {@code vendorId / deviceId / pipelineCacheUUID}，天然按驱动隔离；</li>
 *   <li>加载时校验 blob 头部（header 版本、vendor、device、UUID），不符就删掉重建；</li>
 *   <li>只保留同一设备最近 {@value #MAX_FILES_PER_DEVICE} 个 blob，其余按修改时间删除；</li>
 *   <li>单个 blob 超过 {@code jme3.vulkan.pipelineCacheMaxMb}（默认 32 MB）就丢弃并删除；</li>
 *   <li>写入走「临时文件 + 原子重命名」，崩溃最多留下一个 {@code .tmp} 文件；</li>
 *   <li>用 {@code .lock} 文件做跨进程互斥：拿不到锁的进程只读不写（{@code gpuSmoke} 会并发起 24 个 JVM）。</li>
 * </ul>
 *
 * <p>任何 IO 异常都只降级为「本次不持久化」，绝不影响渲染启动。</p>
 */
public final class VulkanPipelineCacheStore implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(VulkanPipelineCacheStore.class.getName());

    /** 缓存布局/命名规则版本；改动命名或写入方式时递增。 */
    private static final int SCHEMA_VERSION = 1;

    /** VkPipelineCacheHeaderVersionOne：headerSize/headerVersion/vendorID/deviceID/pipelineCacheUUID。 */
    private static final int HEADER_SIZE = 32;
    private static final int HEADER_VERSION_ONE = 1;
    private static final int UUID_SIZE = 16;

    /** 同一 (vendor, device) 保留几个 blob（含当前设备）。 */
    private static final int MAX_FILES_PER_DEVICE = 2;

    private final Path file;
    private final Path lockFile;
    private final long maxBytes;
    private final int vendorId;
    private final int deviceId;
    private final byte[] pipelineCacheUuid;

    private RandomAccessFile lockRaf;
    private FileChannel lockChannel;
    private FileLock lock;
    /** false 表示没抢到跨进程锁，只读不写。 */
    private final boolean writable;

    private long loadedBytes;
    private long savedBytes;

    private VulkanPipelineCacheStore(Path file, int vendorId, int deviceId, byte[] pipelineCacheUuid,
            long maxBytes, boolean acquireLock) {
        this.file = file;
        this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
        this.vendorId = vendorId;
        this.deviceId = deviceId;
        this.pipelineCacheUuid = pipelineCacheUuid;
        this.maxBytes = maxBytes;
        this.writable = !acquireLock || tryLock();
    }

    /**
     * 按运行时属性打开缓存。返回 {@code null} 表示缓存被禁用。
     *
     * @param vendorId           {@code VkPhysicalDeviceProperties.vendorID}
     * @param deviceId           {@code VkPhysicalDeviceProperties.deviceID}
     * @param pipelineCacheUuid  {@code VkPhysicalDeviceProperties.pipelineCacheUUID}（16 字节）
     */
    public static VulkanPipelineCacheStore open(int vendorId, int deviceId, byte[] pipelineCacheUuid) {
        if (!VulkanRuntimeOptions.isPipelineCacheEnabled() || pipelineCacheUuid == null
                || pipelineCacheUuid.length != UUID_SIZE) {
            return null;
        }
        Path dir = defaultDirectory();
        return open(dir, vendorId, deviceId, pipelineCacheUuid,
                VulkanRuntimeOptions.pipelineCacheMaxBytes(), true);
    }

    /**
     * 可注入目录/上限的入口，供单元测试使用。
     */
    public static VulkanPipelineCacheStore open(Path directory, int vendorId, int deviceId,
            byte[] pipelineCacheUuid, long maxBytes, boolean acquireLock) {
        Path file = directory.resolve(fileName(vendorId, deviceId, pipelineCacheUuid));
        return new VulkanPipelineCacheStore(file, vendorId, deviceId, pipelineCacheUuid,
                maxBytes, acquireLock);
    }

    /**
     * 读出可用的 blob；文件不存在、头部不匹配或损坏时返回 {@code null} 并删除坏文件。
     *
     * @return 驱动可直接喂给 {@code VkPipelineCacheCreateInfo.pInitialData} 的字节，或 {@code null}
     */
    public byte[] load() {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            byte[] data = Files.readAllBytes(file);
            if (!headerMatches(data)) {
                LOGGER.warning("Discarding incompatible VkPipelineCache blob (device/driver changed): " + file);
                deleteQuietly(file);
                return null;
            }
            loadedBytes = data.length;
            if (LOGGER.isLoggable(java.util.logging.Level.FINE)) {
                LOGGER.fine("Loaded VkPipelineCache: " + data.length + " bytes from " + file);
            }
            return data;
        } catch (IOException e) {
            LOGGER.warning("Failed to read VkPipelineCache (" + e.getMessage() + "); starting cold.");
            deleteQuietly(file);
            return null;
        }
    }

    /**
     * 原子写入 blob。超过大小上限、未拿到锁或数据非法时静默跳过。
     *
     * @param data {@code vkGetPipelineCacheData} 返回的字节（position/limit 会被消费）
     */
    public void save(ByteBuffer data) {
        if (!writable || data == null) {
            return;
        }
        int size = data.remaining();
        if (size < HEADER_SIZE) {
            return;
        }
        if (size > maxBytes) {
            LOGGER.warning("VkPipelineCache blob is " + size + " bytes, above the "
                    + maxBytes + " byte limit; persistence skipped and the stale blob removed.");
            deleteQuietly(file);
            return;
        }

        Path tmp = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid());
        try {
            Files.createDirectories(file.getParent());
            try (FileChannel channel = FileChannel.open(tmp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                while (data.hasRemaining()) {
                    channel.write(data);
                }
                channel.force(true);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            savedBytes = size;
            prune();
            if (LOGGER.isLoggable(java.util.logging.Level.FINE)) {
                LOGGER.fine("Saved VkPipelineCache: " + size + " bytes to " + file);
            }
        } catch (IOException e) {
            LOGGER.warning("Failed to persist VkPipelineCache (" + e.getMessage() + ").");
            deleteQuietly(tmp);
        }
    }

    public Path file() {
        return file;
    }

    public long loadedBytes() {
        return loadedBytes;
    }

    public long savedBytes() {
        return savedBytes;
    }

    @Override
    public void close() {
        if (lock != null) {
            try {
                lock.release();
            } catch (IOException ignored) {
                // 关闭阶段，忽略
            }
            lock = null;
        }
        closeQuietly(lockChannel);
        lockChannel = null;
        closeQuietly(lockRaf);
        lockRaf = null;
    }

    // ==================================================================
    // 清理规则
    // ==================================================================

    /**
     * 删除同一设备下超出保留数量的旧 blob（按最后修改时间，越新越保留）。
     */
    void prune() {
        Path dir = file.getParent();
        if (dir == null) {
            return;
        }
        String prefix = fileNamePrefix(vendorId, deviceId);
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(".bin");
                    })
                    .forEach(candidates::add);
        } catch (IOException e) {
            return;
        }
        if (candidates.size() <= MAX_FILES_PER_DEVICE) {
            return;
        }
        candidates.sort(Comparator.comparingLong(VulkanPipelineCacheStore::lastModified).reversed());
        for (int i = MAX_FILES_PER_DEVICE; i < candidates.size(); i++) {
            deleteQuietly(candidates.get(i));
        }
    }

    private boolean tryLock() {
        try {
            Files.createDirectories(lockFile.getParent());
            lockRaf = new RandomAccessFile(lockFile.toFile(), "rw");
            lockChannel = lockRaf.getChannel();
            lock = lockChannel.tryLock();
            if (lock == null) {
                closeQuietly(lockChannel);
                lockChannel = null;
                closeQuietly(lockRaf);
                lockRaf = null;
                if (LOGGER.isLoggable(java.util.logging.Level.FINE)) {
                    LOGGER.fine("VkPipelineCache is locked by another process; running read-only.");
                }
                return false;
            }
            return true;
        } catch (IOException | OverlappingFileLockException | SecurityException e) {
            closeQuietly(lockChannel);
            lockChannel = null;
            closeQuietly(lockRaf);
            lockRaf = null;
            return false;
        }
    }

    // ==================================================================
    // 校验 & 路径
    // ==================================================================

    private boolean headerMatches(byte[] data) {
        if (data.length < HEADER_SIZE) {
            return false;
        }
        ByteBuffer header = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
        int headerSize = header.getInt(0);
        int headerVersion = header.getInt(4);
        if (headerSize < HEADER_SIZE || headerVersion != HEADER_VERSION_ONE) {
            return false;
        }
        if (header.getInt(8) != vendorId || header.getInt(12) != deviceId) {
            return false;
        }
        for (int i = 0; i < UUID_SIZE; i++) {
            if (data[16 + i] != pipelineCacheUuid[i]) {
                return false;
            }
        }
        return true;
    }

    static String fileName(int vendorId, int deviceId, byte[] uuid) {
        StringBuilder sb = new StringBuilder(fileNamePrefix(vendorId, deviceId));
        for (byte b : uuid) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.append(".bin").toString();
    }

    private static String fileNamePrefix(int vendorId, int deviceId) {
        return String.format(Locale.ROOT, "pipeline-v%d-%08x-%08x-", SCHEMA_VERSION,
                vendorId, deviceId);
    }

    /**
     * @return 用户缓存目录：Windows {@code %LOCALAPPDATA%\jme3-vulkan}，
     *         macOS {@code ~/Library/Caches/jme3-vulkan}，
     *         其它 {@code $XDG_CACHE_HOME/jme3-vulkan} 或 {@code ~/.cache/jme3-vulkan}
     */
    static Path defaultDirectory() {
        return VulkanCacheDirectory.root();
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

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // 关闭阶段，忽略
        }
    }
}
