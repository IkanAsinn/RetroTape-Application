#include common.glsl
// Analogue tape, pass 2: playback. uParam: x noise, y dropouts, z colour tone (0 VHS .. 1 Hi8), w overscan
void main() {
    float lines = 480.0;
    float line = floor((1.0 - vUv.y) * lines);
    vec2 uv = vUv;
    float top = 1.0 - vUv.y;

    // flagging at the top, head switching at the bottom
    uv.x += exp(-top * 28.0) * (0.004 + 0.02 * uWear) * (0.7 + 0.6 * noise1(uTime * 6.0, 2.0));
    float hsH = 0.012 + 0.012 * uWear;
    float hs = smoothstep(1.0 - hsH, 1.0, top) * step(0.001, uParam.y);
    uv.x -= hs * (0.05 + 0.06 * rnd(line, uFrame)) ;

    // tracking band(s): crawl up the picture
    float te = clamp(uTracking + uGlitch * 0.55, 0.0, 1.0);
    float c = fract(0.86 - uTime * (0.012 + 0.10 * te));
    float bandW = 0.02 + 0.13 * te;
    float d = abs(top - c);
    float band = te > 0.01 ? smoothstep(bandW, 0.0, min(d, 1.0 - d)) : 0.0;
    uv.x += band * (noise1(line * 0.5, uFrame) - 0.5) * 0.10 * te;

    vec3 col = texture(uTex, uv).rgb;
    vec3 y = toYiq(col);

    // luma grain: stretched horizontally, stronger in the shadows
    vec2 g = vec2(vUv.x * 300.0, line);
    float n = noise2(g, uFrame) * 0.65 + noise2(g * vec2(2.3, 1.0) + 40.0, uFrame + 5.0) * 0.35 - 0.5;
    y.x += n * uParam.x * (0.10 + 0.20 * uWear) * mix(1.35, 0.55, smoothstep(0.1, 0.9, y.x));

    // dropouts: bright comets with a tail
    float amount = uParam.y * (0.0025 + 0.022 * uWear * uWear + 0.09 * uGlitch) + band * 0.30 * te + hs * 0.55;
    for (int k = 0; k < 2; k++) {
        float kk = float(k) * 131.0;
        if (rnd(line, uFrame, kk) < amount) {
            float x0 = rnd(line, uFrame, kk + 1.0) * 1.2 - 0.2;
            float len = mix(0.02, 0.22, pow(rnd(line, uFrame, kk + 2.0), 3.0));
            float t = (vUv.x - x0) / len;
            if (t > 0.0 && t < 1.0) {
                float s = (1.0 - t) * (0.55 + 0.45 * rnd(floor(vUv.x * 320.0), line, uFrame));
                y.x = mix(y.x, 1.0, s * 0.9);
                y.yz *= 1.0 - s;
            }
        }
    }
    y.yz *= 1.0 - 0.85 * band * te;
    y.x += band * te * (rnd(floor(vUv.x * 220.0), line, uFrame) - 0.4) * 0.55;
    if (hs > 0.0) { y.x = mix(y.x, 0.25 + rnd(floor(vUv.x * 200.0), line, uFrame) * 0.6, hs * 0.5); y.yz *= 0.4; }

    // tube-era transfer: raised blacks, compressed whites
    y.x = clamp(y.x, 0.0, 1.15);
    y.x = 0.045 + 0.93 * (y.x < 0.72 ? y.x : 0.72 + (1.0 - exp(-(y.x - 0.72) * 2.6)) * 0.36);
    vec3 tone = mix(vec3(0.004, -0.004, 0.016), vec3(-0.010, 0.0, 0.006), uParam.z);
    y.yz = y.yz * mix(1.12, 1.18, uParam.z) + tone.yz * (1.0 - y.x);
    col = toRgb(y);
    if (uFilter == 0) col *= mix(vec3(1.02, 0.985, 1.0), vec3(0.985, 1.0, 1.035), uParam.z);

    // faint line structure
    col *= 0.965 + 0.035 * cos((1.0 - vUv.y) * lines * 6.28318);

    // overscan: ragged black edge with a colour fringe
    if (uParam.w > 0.0) {
        float j = (rnd(line, uFrame + 3.0) - 0.5) * (0.0012 + 0.004 * uWear) + exp(-top * 28.0) * -0.004;
        float l = vUv.x - uParam.w - j, r = (1.0 - uParam.w * 0.8) - vUv.x + j;
        col = mix(vec3(0.02, 0.018, 0.024), col, smoothstep(-0.001, 0.0015, l) * smoothstep(-0.001, 0.0015, r));
        col += vec3(0.05, 0.10, 0.22) * exp(-abs(l) * 420.0) + vec3(0.20, 0.07, 0.03) * exp(-abs(r) * 420.0);
    }
    o = vec4(clamp(col, 0.0, 1.0), 1.0);
}
