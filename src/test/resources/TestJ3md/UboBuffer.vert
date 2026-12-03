#version 450

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec2 inTexCoord;

layout(location = 0) out vec2 vTexCoord;

layout(set = 0, binding = 0) uniform Engine {
    mat4 g_WorldViewProjectionMatrix;
} engine;

void main() {
    vTexCoord = inTexCoord;
    gl_Position = engine.g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
}
