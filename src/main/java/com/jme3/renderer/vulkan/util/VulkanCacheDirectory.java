package com.jme3.renderer.vulkan.util;

import com.jme3.renderer.vulkan.VulkanRuntimeOptions;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * 后端缓存目录的统一解析。
 *
 * <p>优先使用 {@code jme3.vulkan.pipelineCacheDir} 覆盖；否则按平台选择：</p>
 * <ul>
 *   <li>Windows：{@code %LOCALAPPDATA%\jme3-vulkan}（缺失时 {@code ~\AppData\Local\jme3-vulkan}）</li>
 *   <li>macOS：{@code ~/Library/Caches/jme3-vulkan}</li>
 *   <li>其它：{@code $XDG_CACHE_HOME/jme3-vulkan} 或 {@code ~/.cache/jme3-vulkan}</li>
 * </ul>
 *
 * <p>子目录约定：管线缓存 blob 直接放根目录，SPIR-V 缓存放 {@code spv/}。</p>
 */
public final class VulkanCacheDirectory {

    private VulkanCacheDirectory() {
    }

    public static Path root() {
        String override = VulkanRuntimeOptions.pipelineCacheDirectory();
        if (override != null) {
            return Paths.get(override);
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home");
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            Path base = localAppData != null && !localAppData.isEmpty()
                    ? Paths.get(localAppData)
                    : Paths.get(home, "AppData", "Local");
            return base.resolve("jme3-vulkan");
        }
        if (os.contains("mac")) {
            return Paths.get(home, "Library", "Caches", "jme3-vulkan");
        }
        String xdg = System.getenv("XDG_CACHE_HOME");
        Path base = xdg != null && !xdg.isEmpty() ? Paths.get(xdg) : Paths.get(home, ".cache");
        return base.resolve("jme3-vulkan");
    }

    public static Path spirvDirectory() {
        return root().resolve("spv");
    }
}
