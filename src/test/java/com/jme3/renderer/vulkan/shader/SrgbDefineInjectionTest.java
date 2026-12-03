package com.jme3.renderer.vulkan.shader;

import com.jme3.shader.Shader;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 伽马校正兼容性：jME 的 GL 后端在 {@code linearizeSrgbImages=true} 时会往每个 stage
 * 注入 {@code #define SRGB 1}（`Lighting.glsllib` 据此选择线性空间的光衰减公式）。
 * 后端必须做同样的事，否则点光/聚光的亮度和 GL/ANGLE 不一致。
 */
class SrgbDefineInjectionTest {

    private static final String FRAG =
            "#version 300\n"
            + "#ifdef SRGB\n"
            + "const vec3 kEncodedPath = vec3(0.111);\n"
            + "#else\n"
            + "const vec3 kLinearPath = vec3(0.222);\n"
            + "#endif\n"
            + "out vec4 outFrag;\n"
            + "void main() {\n"
            + "    outFrag = vec4(1.0);\n"
            + "}\n";

    private static Shader shader(String defines) {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Fragment, "SrgbProbe", FRAG, defines, "GLSL300");
        return shader;
    }

    @Test
    void srgbDefineIsInjectedWhenLinearizeSrgbIsOn() {
        ShaderSourceExtractor extractor = new ShaderSourceExtractor(null, () -> true);
        ShaderSourceExtractor.CachedShaderData data = extractor.getOrBuild(shader(""));

        assertTrue(data.fragDefines.contains("#define SRGB 1"),
                "SRGB define must be injected, got: " + data.fragDefines);
        assertTrue(data.srgb, "cached data must remember the SRGB state");
    }

    @Test
    void srgbDefineIsAbsentWhenLinearizeSrgbIsOff() {
        ShaderSourceExtractor extractor = new ShaderSourceExtractor(null, () -> false);
        ShaderSourceExtractor.CachedShaderData data = extractor.getOrBuild(shader("#define HAS_TEXTURE 1\n"));

        assertFalse(data.fragDefines.contains("SRGB"), "no SRGB define expected: " + data.fragDefines);
        assertTrue(data.fragDefines.contains("HAS_TEXTURE"),
                "material defines must be preserved: " + data.fragDefines);
        assertFalse(data.srgb, "cached data must remember the SRGB state");
    }

    @Test
    void togglingTheSrgbFlagInvalidatesTheCacheEntry() {
        AtomicBoolean srgb = new AtomicBoolean(false);
        ShaderSourceExtractor extractor = new ShaderSourceExtractor(null, srgb::get);
        Shader shader = shader("");

        ShaderSourceExtractor.CachedShaderData linear = extractor.getOrBuild(shader);
        assertFalse(linear.fragDefines.contains("SRGB"));

        srgb.set(true);
        ShaderSourceExtractor.CachedShaderData encoded = extractor.getOrBuild(shader);

        assertNotSame(linear, encoded, "toggling SRGB must rebuild the cached shader data");
        assertTrue(encoded.fragDefines.contains("#define SRGB 1"));
    }
}
