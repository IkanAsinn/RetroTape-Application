#include common.glsl
void main() { o = vec4(texture(uTex, vUv).rgb, 1.0); }
