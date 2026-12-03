#version 450

// G-buffer pass：两个颜色附件（albedo、法线），深度由 FBO 的深度附件提供。
layout(location = 0) in vec2 texCoord;
layout(location = 1) in vec3 normal;
layout(location = 2) in vec3 albedo;

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormal;

void main() {
    // 简单的棋盘格，避免所有像素完全相同
    vec2 cell = floor(texCoord * 8.0);
    float check = mod(cell.x + cell.y, 2.0);
    vec3 tinted = albedo * (0.75 + 0.25 * check);

    outAlbedo = vec4(tinted, 1.0);
    outNormal = vec4(normalize(normal) * 0.5 + 0.5, 1.0);
}
