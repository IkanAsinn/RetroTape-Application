#include common.glsl
// Upscale like a media player of the time: between nearest and bilinear.
void main() {
    vec2 p = vUv * uSrc - 0.5;
    vec2 i = floor(p), f = p - i;
    f = clamp((f - 0.5) * 1.7 + 0.5, 0.0, 1.0);
    o = vec4(texture(uTex, (i + f + 0.5) / uSrc).rgb, 1.0);
}
