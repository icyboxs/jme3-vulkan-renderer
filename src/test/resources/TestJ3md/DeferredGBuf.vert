#version 450

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inTexCoord;
layout(location = 3) in vec4 inColor;

layout(location = 0) out vec2 texCoord;
layout(location = 1) out vec3 normal;
layout(location = 2) out vec3 albedo;

layout(set = 0, binding = 0) uniform TransformData {
    mat4 g_WorldViewProjectionMatrix;
} transform;

void main() {
    texCoord = inTexCoord;
    // 演示中几何体不做旋转，物体空间法线可直接当世界法线用
    normal = normalize(inNormal);
    albedo = inColor.rgb;
    gl_Position = transform.g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
}
