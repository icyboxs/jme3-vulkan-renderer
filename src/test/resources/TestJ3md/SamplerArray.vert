#version 450

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec2 inTexCoord;

layout(location = 0) out vec2 texCoord1;

layout(set = 0, binding = 0) uniform TransformData {
    mat4 g_WorldViewProjectionMatrix;
} transform;

void main() {
    texCoord1 = inTexCoord;
    gl_Position = transform.g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
}
