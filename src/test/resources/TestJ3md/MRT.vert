// MRT 测试顶点着色器（标准 jME3 风格，经 VulkanShaderAdapter 适配）。
uniform mat4 g_WorldViewProjectionMatrix;

in vec3 inPosition;
in vec2 inTexCoord;

out vec2 vTexCoord;

void main() {
    vTexCoord = inTexCoord;
    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
}
