#include common.glsl
// Analogue tape, pass 1: what the FM luma / colour-under recording does to the signal.
// uParam: x luma softness (px), y chroma softness (px), z edge ringing, w interlace
float lineShift(float line) {
    float s = (rnd(line, uFrame) - 0.5) * (0.35 + 1.6 * uWear)
            + (noise1(line * 0.07 + uTime * 3.0, 3.0) - 0.5) * (0.8 + 3.5 * uWear);
    // glitch: bands tear off sideways, edges stay ragged
    float band = noise1(line * 0.035 - uTime * 7.0, 11.0);
    float tear = smoothstep(0.62 - 0.35 * uGlitch, 0.95 - 0.25 * uGlitch, band);
    s += uGlitch * tear * (noise1(line * 0.22 + uTime * 31.0, 5.0) - 0.45) * 150.0;
    s += uGlitch * (rnd(floor(line / 2.0), uFrame + 9.0) - 0.5) * 9.0 * (0.2 + tear);
    return s;
}
vec3 src(vec2 uv, float line) {
    bool odd = mod(line, 2.0) > 0.5;
    vec3 a = texture(uTex, uv).rgb;
    return (odd && uParam.w > 0.0) ? mix(a, texture(uPrev, uv).rgb, uParam.w) : a;
}
void main() {
    float line = floor((1.0 - vUv.y) * uSrc.y);
    vec2 px = 1.0 / uSrc;
    vec2 uv = vUv;
    uv.x += lineShift(line) * px.x;

    float yn = 0.0, yw = 0.0, wn = 0.0, ww = 0.0;
    float sn = uParam.x, sw = uParam.x * 3.0;
    for (int i = -6; i <= 6; i++) {
        float f = float(i);
        float y = toYiq(src(uv + vec2(f * px.x, 0.0), line)).x;
        float a = exp(-0.5 * f * f / (sn * sn));
        float b = exp(-0.5 * f * f / (sw * sw));
        yn += y * a; wn += a; yw += y * b; ww += b;
    }
    yn /= wn; yw /= ww;
    float Y = yn + (yn - yw) * (uParam.z + uSharp * 0.9);

    // Colour is recorded with a tenth of the bandwidth, arrives late and one line low.
    vec2 C = vec2(0.0); float wc = 0.0;
    float drift = (noise1(line * 0.05 + uTime * 2.0, 21.0) - 0.5) * 6.0 * uWear;
    for (int i = -7; i <= 7; i++) {
        float f = float(i) * uParam.y * 0.33;
        float w = exp(-0.5 * float(i * i) / 9.0);
        vec2 q = uv + vec2((f - uParam.y * 0.45 + drift) * px.x, 1.5 * px.y);
        C += toYiq(texture(uTex, q).rgb).yz * w; wc += w;
    }
    C /= wc;
    // streaky chroma noise + slow phase error per line
    C += (vec2(noise2(vec2(uv.x * 26.0, line * 0.7), uFrame), noise2(vec2(uv.x * 26.0, line * 0.7), uFrame + 77.0)) - 0.5)
         * (0.028 + 0.11 * uWear + 0.10 * uGlitch);
    float ph = (noise1(line * 0.11, uFrame) - 0.5) * (0.25 * uWear + 0.5 * uGlitch);
    C = mat2(cos(ph), sin(ph), -sin(ph), cos(ph)) * C;
    C *= 1.0 - 0.80 * uGlitch;
    if (uv.x < 0.0 || uv.x > 1.0) { Y = 0.03; C *= 0.1; }
    o = vec4(adjust(toRgb(vec3(Y, C))), 1.0);
}
