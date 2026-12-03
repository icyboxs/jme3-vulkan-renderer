#import "Common/ShaderLib/GLSLCompat.glsllib"

layout(triangles) in;
layout(triangle_strip, max_vertices = 3) out;

in vec3 vColorTese[];
out vec3 vColorGeom;

void main() {
    for (int i = 0; i < 3; i++) {
        vColorGeom = vColorTese[i];
        gl_Position = gl_in[i].gl_Position;
        EmitVertex();
    }
    EndPrimitive();
}
