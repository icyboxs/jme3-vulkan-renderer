// MRT 测试片元着色器：同时写两个颜色附件。
uniform sampler2D m_Map;

in vec2 vTexCoord;

out vec4 outColor0;
out vec4 outColor1;

void main() {
    vec4 c = texture(m_Map, vTexCoord);
    outColor0 = c;
    // 第二个附件：反色 + 坐标编码，便于肉眼区分
    outColor1 = vec4(1.0 - c.r, vTexCoord.x, vTexCoord.y, 1.0);
}
