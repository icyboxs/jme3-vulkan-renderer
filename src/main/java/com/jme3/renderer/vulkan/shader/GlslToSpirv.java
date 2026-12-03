package com.jme3.renderer.vulkan.shader;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;

import static org.lwjgl.BufferUtils.createByteBuffer;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * 通用 GLSL → SPIR-V 编译入口。
 *
 * <p>与 {@code ShadercUtil} 的区别：这里显式区分“OpenGL 语义”与 “Vulkan 语义”两次编译，
 * 用于 ANGLE 式着色器兼容流水线：</p>
 *
 * <pre>
 *   jME3 GLSL(110/150/310)
 *     --compileOpenGl--> SPIR-V(OpenGL)
 *     --SPIRV-Cross----> 规范化 GLSL 450
 *     --规范化改写------> Vulkan GLSL
 *     --compileVulkan--> SPIR-V(Vulkan)
 * </pre>
 *
 * <p>OpenGL 语义编译允许非 opaque uniform 出现在默认 block 中（Vulkan 语义下非法），
 * 这是该流水线能处理标准 jME3 材质的根本原因。</p>
 */
public final class GlslToSpirv {

    private GlslToSpirv() {
    }

    /**
     * 以 OpenGL 4.5 语义编译（允许默认 uniform block，自动分配 location）。
     */
    public static ByteBuffer compileOpenGl(String source, int vulkanStage) {
        return compile(source, vulkanStage,
                shaderc_target_env_opengl, shaderc_env_version_opengl_4_5,
                shaderc_spirv_version_1_0, true, "opengl");
    }

    /**
     * 以 Vulkan 1.2 语义编译（要求 UBO/sampler 显式 set/binding、接口显式 location）。
     */
    public static ByteBuffer compileVulkan(String source, int vulkanStage) {
        return compile(source, vulkanStage,
                shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2,
                shaderc_spirv_version_1_4, false, "vulkan");
    }

    private static ByteBuffer compile(String source,
            int vulkanStage,
            int targetEnv,
            int envVersion,
            int spirvVersion,
            boolean autoMapLocations,
            String label) {
        if (source == null) {
            throw new IllegalArgumentException("source is null");
        }

        // 统一为单一的 #version 450，避免重复声明。
        String cleaned = source.replaceAll("(?m)^\\s*#version\\s+.*$", "");
        String finalSource = "#version 450\n" + cleaned.trim() + "\n";

        int kind = stageKind(vulkanStage);

        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();
        // 源码绝不能走 LWJGL 的线程本地 MemoryStack（默认仅 64 KiB）：shaderc_compile_into_spv
        // 的 CharSequence 重载会用 stack.nUTF8() 把整份源码编码到栈上，而标准 PBR 片元着色器
        // （Common/MatDefs/Light/PBRLighting.frag，#import 展开后约 57 KiB）已经吃掉约 90% 的栈，
        // 再多一点的 defines / 着色器节点就会抛 "OutOfMemoryError: Out of stack space."。
        // 这里改用堆外缓冲区 + ByteBuffer 重载，栈上只放文件名与入口名这几个字节。
        ByteBuffer srcUtf8 = memUTF8(finalSource, false);
        try {
            shaderc_compile_options_set_target_env(options, targetEnv, envVersion);
            shaderc_compile_options_set_target_spirv(options, spirvVersion);
            shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_zero);
            if (autoMapLocations) {
                shaderc_compile_options_set_auto_map_locations(options, true);
            }

            long result;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                result = shaderc_compile_into_spv(compiler, srcUtf8, kind,
                        stack.UTF8(label + ".glsl"), stack.UTF8("main"), options);
            }
            if (result == 0L) {
                throw new IllegalStateException("shaderc returned a null result");
            }
            try {
                if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                    String message = shaderc_result_get_error_message(result);
                    System.err.println("==== [" + label + "] shader compilation failed, source follows ====");
                    System.err.println(finalSource);
                    throw new IllegalStateException("[" + label + "] shader compilation failed: " + message);
                }
                ByteBuffer bytes = shaderc_result_get_bytes(result);
                ByteBuffer copy = createByteBuffer(bytes.remaining());
                copy.put(bytes).flip();
                return copy;
            } finally {
                shaderc_result_release(result);
            }
        } finally {
            memFree(srcUtf8);
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        }
    }

    private static int stageKind(int vulkanStage) {
        switch (vulkanStage) {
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
            case VK_SHADER_STAGE_COMPUTE_BIT:
                return shaderc_compute_shader;
            default:
                throw new IllegalArgumentException("Unsupported stage: " + vulkanStage);
        }
    }
}
