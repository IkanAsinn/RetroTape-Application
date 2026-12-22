#include common.glsl
// Mono security camera: wide lens, tube lag, automatic gain, line noise.
void main() {
    vec2 px = 1.0 / uSrc;
    vec2 q = vUv - 0.5;
    float r2 = dot(q, q);
    vec2 uv = 0.5 + q * (0.86 + 0.26 * r2);
    float line = floor((1.0 - vUv.y) * uSrc.y);
    float roll = uGlitch * fract(uTime * 0.9);
    uv.y = mix(uv.y, fract(uv.y + roll), step(0.02, uGlitch));
    uv.x += (noise1(line * 0.05 + uTime * 14.0, 4.0) - 0.5) * (0.002 + 0.006 * uWear + 0.16 * uGlitch);
    float y = 0.0, w = 0.0, wide = 0.0;
    for (int i = -4; i <= 4; i++) {
        float f = float(i), a = exp(-0.5 * f * f / 2.0);
        float s = toYiq(texture(uTex, uv + vec2(f * px.x, 0.0)).rgb).x;
        y += s * a; w += a; wide += s / 9.0;
    }
    y /= w;
    y += (y - wide) * (0.9 + uSharp);
    y = pow(max(y, 0.0), 0.82) * 1.12;
    y += (rnd(floor(vUv.x * uSrc.x * 0.6), line, uFrame) - 0.5) * (0.10 + 0.18 * uWear) * (1.2 - y);
    y += 0.05 * smoothstep(0.16, 0.0, abs(fract(vUv.y + uTime * 0.11) - 0.5));     // hum bar
    y = y < 0.78 ? y : 0.78 + (1.0 - exp(-(y - 0.78) * 4.0)) * 0.20;
    vec3 c = adjust(vec3(y) * vec3(0.90, 1.0, 0.95) + vec3(0.02, 0.028, 0.03));
    c = mix(c, texture(uPrev, vUv).rgb, uFrame > 1.0 ? 0.26 : 0.0);               // tube lag
    c *= 1.0 - 0.9 * r2;
    o = vec4(clamp(c, 0.0, 1.0), 1.0);
}
