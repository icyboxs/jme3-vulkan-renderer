package com.jme3.renderer.vulkan.shader;

import com.jme3.shader.Shader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 点精灵诊断：启用 {@code POINT_SPRITE} 且使用 {@code gl_PointCoord} 时必须给出
 * 带 shader 名字的明确异常，而不是让 glslang 抛出难懂的错误。
 */
class PointSpriteGuardTest {

    private static final String FRAG =
            "#version 300\n"
            + "uniform sampler2D m_Texture;\n"
            + "out vec4 outFrag;\n"
            + "void main() {\n"
            + "#ifdef POINT_SPRITE\n"
            + "    outFrag = texture2D(m_Texture, gl_PointCoord);\n"
            + "#else\n"
            + "    outFrag = texture2D(m_Texture, vec2(0.5));\n"
            + "#endif\n"
            + "}\n";

    private static Shader particleShader(String defines) {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Fragment, "ParticleSprite", FRAG, defines, "GLSL300");
        return shader;
    }

    @Test
    void pointSpriteShaderIsRejectedWithAnActionableMessage() {
        Shader shader = particleShader("#define POINT_SPRITE 1\n");

        UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
                () -> new ShaderSourceExtractor().getOrBuild(shader));

        String message = ex.getMessage();
        assertTrue(message.contains("Point sprites are not supported"), message);
        assertTrue(message.contains("ParticleSprite"), "message must name the shader: " + message);
        assertTrue(message.contains("gl_PointCoord"), message);
        assertTrue(message.contains("PointSprite=false"), "message must suggest a fix: " + message);
    }

    @Test
    void inactivePointSpriteBranchIsNotRejected() {
        // 未定义 POINT_SPRITE：材质 PointSprite=false，#ifdef 分支不会生效
        Shader shader = particleShader("");
        assertDoesNotThrow(() -> new ShaderSourceExtractor().getOrBuild(shader));
    }

    @Test
    void pointCoordWithoutTheDefineIsIgnored() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Fragment, "NotPointSprite",
                "#version 300\nout vec4 o;\nvoid main(){ o = vec4(gl_PointCoord, 0.0, 1.0); }\n",
                "", "GLSL300");
        assertDoesNotThrow(() -> new ShaderSourceExtractor().getOrBuild(shader));
    }
}
