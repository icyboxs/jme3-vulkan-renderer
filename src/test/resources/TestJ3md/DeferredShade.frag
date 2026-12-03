#version 450

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 outFragColor;

// set 1 的采样器由材质参数按名字绑定（与 SamplerArray demo 相同的约定）
layout(set = 1, binding = 0) uniform sampler2D AlbedoBuffer;
layout(set = 1, binding = 1) uniform sampler2D NormalBuffer;
layout(set = 1, binding = 2) uniform sampler2D DepthBuffer;

const vec3 LIGHT_DIR = normalize(vec3(-0.45, -0.8, -0.55));
const vec3 LIGHT_COLOR = vec3(1.15, 1.1, 1.0);
const vec3 AMBIENT = vec3(0.18, 0.2, 0.26);
const vec3 SKY = vec3(0.05, 0.07, 0.12);

void main() {
    vec3 albedo = texture(AlbedoBuffer, texCoord).rgb;
    vec3 normal = normalize(texture(NormalBuffer, texCoord).rgb * 2.0 - 1.0);
    float depth = texture(DepthBuffer, texCoord).r;

    // 方向光不需要重建世界坐标：只用 G-buffer 法线即可
    float ndl = max(dot(normal, -LIGHT_DIR), 0.0);
    vec3 lit = albedo * (AMBIENT + LIGHT_COLOR * ndl);

    // 用深度做一点距离衰减，顺便证明深度纹理真的被采样到
    float fog = clamp(depth * 1.5, 0.0, 1.0);
    vec3 color = mix(lit, SKY, fog * 0.35);

    outFragColor = vec4(color, 1.0);
}
