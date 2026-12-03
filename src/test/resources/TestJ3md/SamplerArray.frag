#version 450

layout(location = 0) in vec2 texCoord1;
layout(location = 0) out vec4 outFragColor;

// 关键行：采样器数组。反射应得到 descriptorCount = 4；
// 元素 0 来自材质参数 Tex，其余 3 个由后端填白色占位纹理。
layout(set = 1, binding = 0) uniform sampler2D Tex[4];

void main() {
    vec2 uv = fract(texCoord1 * 4.0);
    vec4 sum = texture(Tex[0], uv)
             + texture(Tex[1], uv)
             + texture(Tex[2], uv)
             + texture(Tex[3], uv);
    vec4 avg = sum * 0.25;
    // 让四个数组元素都真正被采样，避免被编译器优化掉
    outFragColor = vec4(avg.rgb, 1.0);
}
