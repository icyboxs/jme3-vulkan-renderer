/*
 * Copyright LWJGL. All rights reserved.
 * License terms: https://www.lwjgl.org/license
 */
package com.jme3.renderer.vulkan.util;

import com.jme3.renderer.vulkan.VkDebugFlags;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.logging.Logger;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.*;
import org.lwjgl.vulkan.*;

import static org.lwjgl.BufferUtils.createByteBuffer;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.NVRayTracing.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Shaderc（GLSL → SPIR-V）编译工具类。
 *
 * <p>从 {@link VKUtil} 中抽出的着色器编译职责，包括 GLSL 源码的预处理、
 * Shaderc 编译器调用、SPIR-V 结果提取等功能。独立为工具类以便聚焦维护。</p>
 */
public final class ShadercUtil {

    private static final Logger LOGGER = Logger.getLogger(ShadercUtil.class.getName());

    private ShadercUtil() {}

    /**
     * 将 Vulkan shader stage 枚举映射为 Shaderc 内部枚举。
     */
    private static int vulkanStageToShadercKind(int stage) {
        switch (stage) {
            case VK_SHADER_STAGE_VERTEX_BIT:
                return shaderc_vertex_shader;
            case VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT:
                return shaderc_tess_control_shader;
            case VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT:
                return shaderc_tess_evaluation_shader;
            case VK_SHADER_STAGE_GEOMETRY_BIT:
                return shaderc_geometry_shader;
            case VK_SHADER_STAGE_FRAGMENT_BIT:
                return shaderc_fragment_shader;
            case VK_SHADER_STAGE_RAYGEN_BIT_NV:
                return shaderc_raygen_shader;
            case VK_SHADER_STAGE_CLOSEST_HIT_BIT_NV:
                return shaderc_closesthit_shader;
            case VK_SHADER_STAGE_MISS_BIT_NV:
                return shaderc_miss_shader;
            case VK_SHADER_STAGE_ANY_HIT_BIT_NV:
                return shaderc_anyhit_shader;
            case VK_SHADER_STAGE_INTERSECTION_BIT_NV:
                return shaderc_intersection_shader;
            case VK_SHADER_STAGE_COMPUTE_BIT:
                return shaderc_compute_shader;
            default:
                throw new IllegalArgumentException("Stage: " + stage);
        }
    }

    /**
     * 从 classpath 资源文件编译 GLSL 到 SPIR-V。
     *
     * @param classPath  着色器文件路径（classpath 相对路径）
     * @param vulkanStage Vulkan shader stage（VK_SHADER_STAGE_*）
     * @return SPIR-V 字节码
     */
    public static ByteBuffer glslToSpirv(String classPath, int vulkanStage) throws IOException {
        ByteBuffer src = com.jme3.util.vulkan.IOUtils.ioResourceToByteBuffer(classPath, 1024);

        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();

        ShadercIncludeResolve resolver;
        ShadercIncludeResultRelease releaser;

        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_4);
        shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_zero);

        shaderc_compile_options_set_include_callbacks(options,
                resolver = new ShadercIncludeResolve() {
            public long invoke(long user_data, long requested_source, int type, long requesting_source, long include_depth) {
                ShadercIncludeResult res = ShadercIncludeResult.calloc();
                try {
                    String src = classPath.substring(0, classPath.lastIndexOf('/')) + "/" + memUTF8(requested_source);
                    res.content(com.jme3.util.vulkan.IOUtils.ioResourceToByteBuffer(src, 1024));
                    res.source_name(memUTF8(src));
                    return res.address();
                } catch (IOException e) {
                    throw new AssertionError("Failed to resolve include: " + src);
                }
            }
        },
                releaser = new ShadercIncludeResultRelease() {
            public void invoke(long user_data, long include_result) {
                ShadercIncludeResult result = ShadercIncludeResult.create(include_result);
                memFree(result.source_name());
                result.free();
            }
        },
                0L
        );

        long res;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            res = shaderc_compile_into_spv(
                    compiler,
                    src,
                    vulkanStageToShadercKind(vulkanStage),
                    stack.UTF8(classPath),
                    stack.UTF8("main"),
                    options
            );
            if (res == 0L) {
                throw new AssertionError("Internal error during compilation!");
            }
        }

        if (shaderc_result_get_compilation_status(res) != shaderc_compilation_status_success) {
            throw new AssertionError("Shader compilation failed: " + shaderc_result_get_error_message(res));
        }

        int size = (int) shaderc_result_get_length(res);
        ByteBuffer resultBytes = createByteBuffer(size);
        resultBytes.put(shaderc_result_get_bytes(res));
        resultBytes.flip();

        shaderc_result_release(res);
        shaderc_compile_options_release(options);
        shaderc_compiler_release(compiler);
        releaser.free();
        resolver.free();

        return resultBytes;
    }

    /**
     * 从内存字符串编译 GLSL → SPIR-V（纯 raw 路径，无 variant 注入）。
     *
     * @param source      GLSL 源码字符串
     * @param virtualPath 虚拟文件名（仅用于错误报告）
     * @param vulkanStage Vulkan shader stage
     * @return SPIR-V 字节码
     */
    public static ByteBuffer glslToSpirvFromString(String source, String virtualPath, int vulkanStage) {
        if (source == null) {
            throw new IllegalArgumentException("source is null");
        }

        // 移除旧 #version 声明（防止多重声明冲突）
        String cleanedSource = source.replaceAll("(?m)^\\s*#version\\s+.*$", "");

        // 强制插入 #version 450
        String finalSource = "#version 450\n" + cleanedSource.trim();

        if (virtualPath == null) {
            virtualPath = "<memory>";
        }

        String stageName = stageName(vulkanStage);

        if (VkDebugFlags.SHADER_PRINT_SOURCE && !VkDebugFlags.SHADER_PRINT_ONLY_ON_ERROR) {
            System.err.println("==== [ShaderDump:BEFORE] " + virtualPath + " stage=" + stageName + " ====");
            System.err.println(withLineNumbers(finalSource));
        }

        if (VkDebugFlags.SHADER_CHECK_PP_BALANCE) {
            checkPreprocessorBalanceOrThrow(finalSource, virtualPath, stageName);
        }

        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();

        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_4);
        shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_zero);

        long res;
        // 源码不要放到 MemoryStack 上（默认 64 KiB）：大体积 GLSL 会直接抛
        // "OutOfMemoryError: Out of stack space."。堆外缓冲区 + ByteBuffer 重载即可。
        ByteBuffer src = memUTF8(finalSource, false);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            res = shaderc_compile_into_spv(
                    compiler,
                    src,
                    vulkanStageToShadercKind(vulkanStage),
                    stack.UTF8(virtualPath),
                    stack.UTF8("main"),
                    options
            );
        } finally {
            memFree(src);
        }

        if (res == 0L) {
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
            throw new AssertionError("Internal error during shader compilation!");
        }

        if (shaderc_result_get_compilation_status(res) != shaderc_compilation_status_success) {
            String msg = shaderc_result_get_error_message(res);

            if (VkDebugFlags.SHADER_PRINT_SOURCE || VkDebugFlags.SHADER_PRINT_ONLY_ON_ERROR) {
                System.err.println("==== [ShaderDump:ERROR] " + virtualPath + " stage=" + stageName + " ====");
                System.err.println(withLineNumbers(finalSource));
                System.err.println("==== shaderc error ====");
                System.err.println(msg);
            }

            shaderc_result_release(res);
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
            throw new AssertionError("Shader compilation failed: " + msg);
        }

        int size = (int) shaderc_result_get_length(res);
        ByteBuffer resultBytes = createByteBuffer(size);
        resultBytes.put(shaderc_result_get_bytes(res)).flip();

        shaderc_result_release(res);
        shaderc_compile_options_release(options);
        shaderc_compiler_release(compiler);
        return resultBytes;
    }

    /**
     * 加载着色器文件并创建 VkShaderModule。
     *
     * @param info      待填充的 VkPipelineShaderStageCreateInfo
     * @param specInfo  specialization info
     * @param stack     MemoryStack
     * @param device    Vulkan 逻辑设备
     * @param classPath 着色器 classpath
     * @param stage     Vulkan shader stage
     */
    public static void loadShader(VkPipelineShaderStageCreateInfo info,
            VkSpecializationInfo specInfo,
            MemoryStack stack,
            VkDevice device,
            String classPath,
            int stage) throws IOException {
        ByteBuffer shaderCode = glslToSpirv(classPath, stage);
        LongBuffer pShaderModule = stack.mallocLong(1);

        VKUtil._CHECK_(
                vkCreateShaderModule(device,
                        VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(shaderCode).flags(0),
                        null,
                        pShaderModule),
                "Failed to create shader module"
        );

        info.stage(stage)
                .pSpecializationInfo(specInfo)
                .module(pShaderModule.get(0))
                .pName(stack.UTF8("main"));
    }

    private static String withLineNumbers(String s) {
        String[] lines = s.split("\n", -1);
        StringBuilder out = new StringBuilder(lines.length * 32);
        for (int i = 0; i < lines.length; i++) {
            out.append(String.format("%4d", i + 1)).append(": ").append(lines[i]).append('\n');
        }
        return out.toString();
    }

    private static String stageName(int stage) {
        switch (stage) {
            case VK_SHADER_STAGE_VERTEX_BIT:
                return "vert";
            case VK_SHADER_STAGE_FRAGMENT_BIT:
                return "frag";
            case VK_SHADER_STAGE_COMPUTE_BIT:
                return "comp";
            default:
                return "stage_" + stage;
        }
    }

    private static void checkPreprocessorBalanceOrThrow(String src, String virtualPath, String stageName) {
        String[] lines = src.split("\n", -1);
        java.util.ArrayDeque<Integer> stack = new java.util.ArrayDeque<>();

        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith("//")) {
                continue;
            }

            if (t.startsWith("#if ") || t.equals("#if") || t.startsWith("#ifdef") || t.startsWith("#ifndef")) {
                stack.push(i + 1);
            } else if (t.startsWith("#elif") || t.startsWith("#else")) {
                if (stack.isEmpty()) {
                    throw new IllegalStateException("[PP-BALANCE] unexpected " + t + " at line " + (i + 1)
                            + " in " + virtualPath + " (" + stageName + ")");
                }
            } else if (t.startsWith("#endif")) {
                if (stack.isEmpty()) {
                    throw new IllegalStateException("[PP-BALANCE] unexpected #endif at line " + (i + 1)
                            + " in " + virtualPath + " (" + stageName + ")");
                }
                stack.pop();
            }
        }

        if (!stack.isEmpty()) {
            throw new IllegalStateException("[PP-BALANCE] missing #endif, opened at line " + stack.peek()
                    + " in " + virtualPath + " (" + stageName + ")");
        }
    }
}
