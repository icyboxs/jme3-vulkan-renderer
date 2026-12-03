package com.jme3.renderer.vulkan.shader;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.Spvc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.util.spvc.Spvc.*;

/**
 * SPIR-V → 规范化 GLSL 的反编译封装。
 *
 * <p>输入通常是以 OpenGL 语义编译得到的 SPIR-V；输出是已经完全展开的 GLSL 450：
 * 没有 {@code #import}、没有 {@code #ifdef}、没有宏，只剩顶层声明与函数体。
 * 这使得后续的 UBO 组装、sampler 重新绑定、location 重编号都变成安全的文本操作。</p>
 */
public final class SpirvCrossGlsl {

    private SpirvCrossGlsl() {
    }

    /**
     * 将 SPIR-V 反编译为 Vulkan 语义的 GLSL 450。
     *
     * @param spirv SPIR-V 字节码（native 字节序）
     * @param label 仅用于错误信息
     * @return 规范化后的 GLSL 源码
     */
    public static String toVulkanGlsl(ByteBuffer spirv, String label) {
        if (spirv == null) {
            throw new IllegalArgumentException("spirv is null");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pContext = stack.mallocPointer(1);
            check(spvc_context_create(pContext), "spvc_context_create");
            long context = pContext.get(0);
            try {
                IntBuffer words = spirv.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
                PointerBuffer pIr = stack.mallocPointer(1);
                check(spvc_context_parse_spirv(context, words, words.remaining(), pIr),
                        "spvc_context_parse_spirv");

                PointerBuffer pCompiler = stack.mallocPointer(1);
                check(spvc_context_create_compiler(context, Spvc.SPVC_BACKEND_GLSL,
                        pIr.get(0), Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, pCompiler),
                        "spvc_context_create_compiler");
                long compiler = pCompiler.get(0);

                PointerBuffer pOptions = stack.mallocPointer(1);
                check(spvc_compiler_create_compiler_options(compiler, pOptions),
                        "spvc_compiler_create_compiler_options");
                long options = pOptions.get(0);
                spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_GLSL_VERSION, 450);
                spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_GLSL_VULKAN_SEMANTICS, true);
                check(spvc_compiler_install_compiler_options(compiler, options),
                        "spvc_compiler_install_compiler_options");

                PointerBuffer pGlsl = stack.mallocPointer(1);
                check(spvc_compiler_compile(compiler, pGlsl), "spvc_compiler_compile");
                String glsl = memUTF8(pGlsl.get(0));
                if (glsl == null || glsl.isEmpty()) {
                    throw new IllegalStateException("[" + label + "] SPIRV-Cross produced empty GLSL");
                }
                return glsl;
            } finally {
                spvc_context_destroy(context);
            }
        }
    }

    private static void check(int result, String api) {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new IllegalStateException(api + " failed, code=" + result);
        }
    }
}
