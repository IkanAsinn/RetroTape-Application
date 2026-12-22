#include common.glsl
// Character generator. Bitmap is premultiplied and stored top-down.
void main() { o = texture(uTex, vec2(vUv.x, 1.0 - vUv.y)); }
