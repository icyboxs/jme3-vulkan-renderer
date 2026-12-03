#import "Common/ShaderLib/GLSLCompat.glsllib"

in vec3 inPosition;
out vec3 vColor;

uniform mat4 g_WorldViewProjectionMatrix;

void main() {
    vColor = vec3(0.2, 0.8, 1.0);
    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
}
