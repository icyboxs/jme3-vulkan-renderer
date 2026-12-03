#version 450

layout(location = 0) in vec2 vTexCoord;
layout(location = 0) out vec4 outColor;

layout(set = 1, binding = 0) uniform sampler2D m_Map;

// 应用级 UBO：由 Renderer.setUniformBufferObject(1, bufferObject) 提供。
layout(set = 0, binding = 1) uniform TintBlock {
    vec4 m_Tint;
} tint;

void main() {
    vec4 texel = texture(m_Map, vTexCoord);
    outColor = vec4(texel.rgb * tint.m_Tint.rgb, 1.0);
}
