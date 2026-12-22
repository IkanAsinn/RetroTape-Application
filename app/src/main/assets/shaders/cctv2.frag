#include common.glsl
void main() {
    vec3 c = texture(uTex, vUv).rgb;
    float l = 0.5 + 0.5 * cos(vUv.y * uSrc.y * 0.5 * 6.28318);
    c *= 0.84 + 0.22 * l;
    c += (rnd(floor(vUv.x * uOut.x * 0.5), floor(vUv.y * uSrc.y), uFrame) - 0.5) * 0.035;
    o = vec4(clamp(c, 0.0, 1.0), 1.0);
}
