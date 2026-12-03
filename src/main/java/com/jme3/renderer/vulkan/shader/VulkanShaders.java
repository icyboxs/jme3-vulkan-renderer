package com.jme3.renderer.vulkan.shader;

import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.renderer.vulkan.util.ShadercUtil;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * VulkanShaders：管理 VkShaderModule + ShaderArtifact（含 SPIR-V）。
 * @author icyboxs
 */
public final class VulkanShaders {

    private final VkContext vk;
    private final com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats;

    /** 所有创建过的模块句柄，destroy() 统一销毁 */
    private final List<Long> modules = new ArrayList<>();

    /** 缓存 key=(stage + glslHash) -> artifact */
    private final Map<Long, ShaderArtifact> shaderCache = new HashMap<>();

    // jME3 统计回调：创建新 shader 时通知 Statistics.onNewShader()
    private Runnable onNewShaderCallback;

    public void setOnNewShaderCallback(Runnable callback) {
        this.onNewShaderCallback = callback;
    }

    public VulkanShaders(VkContext vk) {
        this(vk, null);
    }

    public VulkanShaders(VkContext vk, com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats stats) {
        this.vk = vk;
        this.stats = stats;
    }

    /**
     * 从 classpath 加载 GLSL 并创建模块（不走 artifact 缓存）。
     */
    public long createModuleFromGlsl(String classpath, int stage) throws IOException {
        long start = System.nanoTime();
        ByteBuffer spirv = ShadercUtil.glslToSpirv(classpath, stage);
        countCompile(start);
        long mod = createModule(spirv);
        modules.add(mod);
        return mod;
    }

    /**
     * 兼容旧接口：返回 module。
     */
    public long getOrCreateModuleFromRawGlsl(String glsl, int stage, String debugName) {
        return getOrCreateArtifactFromRawGlsl(glsl, stage, debugName).module;
    }

    /**
     * 新接口：返回完整 artifact（module + spirv + hash + stage）。
     */
    public ShaderArtifact getOrCreateArtifactFromRawGlsl(String glsl, int stage, String debugName) {
        if (glsl == null) {
            throw new IllegalArgumentException("glsl is null");
        }

        long key = (((long) stage) << 32) ^ (glsl.hashCode() & 0xffffffffL);
        ShaderArtifact cached = shaderCache.get(key);
        if (cached != null) {
            return cached;
        }

        byte[] cachedSpirv = SpirvDiskCache.load(stage, glsl);
        if (cachedSpirv != null) {
            ByteBuffer direct = toDirect(cachedSpirv);
            long mod = createModule(direct);
            modules.add(mod);
            ShaderArtifact artifact = new ShaderArtifact(mod, direct.asReadOnlyBuffer(),
                    glsl.hashCode(), stage);
            shaderCache.put(key, artifact);
            if (stats != null) {
                stats.shaderCacheHit++;
            }
            return artifact;
        }

        ByteBuffer spirvCompiled;
        long start = System.nanoTime();
        try {
            spirvCompiled = ShadercUtil.glslToSpirvFromString(glsl, debugName, stage);
        } finally {
            countCompile(start);
        }
        SpirvDiskCache.save(stage, glsl, spirvCompiled);
        ByteBuffer spirvCopy = cloneDirect(spirvCompiled).asReadOnlyBuffer();

        long mod = createModule(spirvCompiled);
        modules.add(mod);

        ShaderArtifact artifact = new ShaderArtifact(mod, spirvCopy, glsl.hashCode(), stage);
        shaderCache.put(key, artifact);
        return artifact;
    }

    public void destroy() {
        for (long m : modules) {
            vkDestroyShaderModule(vk.device(), m, null);
        }
        modules.clear();
        shaderCache.clear();
    }

    private void countCompile(long startNanos) {
        if (stats != null) {
            stats.shaderCompile++;
            stats.shaderCompileNanos += System.nanoTime() - startNanos;
        }
    }

    private static ByteBuffer toDirect(byte[] data) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(data.length);
        buffer.put(data);
        buffer.position(0);
        buffer.limit(data.length);
        return buffer;
    }

    private long createModule(ByteBuffer code) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkShaderModuleCreateInfo ci = VkShaderModuleCreateInfo.calloc(stack)
                    .sType$Default()
                    .pCode(code);

            LongBuffer p = stack.mallocLong(1);
            int err = vkCreateShaderModule(vk.device(), ci, null, p);
            if (err != VK_SUCCESS) {
                throw new RuntimeException("vkCreateShaderModule failed: " + err);
            }
            // 通知 jME3 统计：新生成了一个 shader
            if (onNewShaderCallback != null) {
                onNewShaderCallback.run();
            }
            return p.get(0);
        }
    }

    private static ByteBuffer cloneDirect(ByteBuffer src) {
        ByteBuffer s = src.duplicate();
        s.position(0);
        ByteBuffer out = ByteBuffer.allocateDirect(s.remaining());
        out.put(s);
        out.flip();
        return out;
    }
}
