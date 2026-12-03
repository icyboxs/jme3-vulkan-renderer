#import "Common/ShaderLib/GLSLCompat.glsllib"

in vec3 vColorGeom;

void main() {
    gl_FragColor = vec4(vColorGeom, 1.0);
}
