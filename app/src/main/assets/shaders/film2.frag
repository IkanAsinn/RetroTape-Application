#include common.glsl
// Super 8, pass 2: projection. Grain, dust, scratches, flicker, light leaks, gate mask.
float seg(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a, ba = b - a;
    return length(pa - ba * clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0));
}
void main() {
    vec3 c = texture(uTex, vUv).rgb;
    float Y = dot(c, vec3(0.3, 0.59, 0.11));
    float asp = uOut.x / uOut.y;
    vec2 p = vec2(vUv.x * asp, vUv.y);
    vec2 g = p * 250.0;
    float seed = uFrame;
    vec3 gr = vec3(noise2(g, seed) + noise2(g * 2.1 + 9.0, seed + 1.0),
                   noise2(g + 31.0, seed + 2.0) + noise2(g * 2.1 + 17.0, seed + 1.0),
                   noise2(g + 71.0, seed + 3.0) + noise2(g * 2.1 + 5.0, seed + 1.0)) - 1.0;
    gr = mix(vec3(dot(gr, vec3(0.333))), gr, 0.45);
    c += gr * (0.10 + 0.12 * uWear) * (0.35 + 1.4 * Y * (1.0 - Y) * 2.0);

    float dirt = 0.25 + 1.5 * uWear + uGlitch;
    for (int i = 0; i < 5; i++) {
        float k = float(i);
        if (rnd(uFrame, k, 1.0) < 0.10 * dirt) {
            vec2 q = vec2(rnd(uFrame, k, 2.0) * asp, rnd(uFrame, k, 3.0));
            float r = 0.0015 + 0.0045 * pow(rnd(uFrame, k, 4.0), 3.0);
            float d = length((p - q) * vec2(1.0, 0.6 + rnd(uFrame, k, 5.0)));
            c = mix(c, vec3(rnd(uFrame, k, 6.0) > 0.4 ? 0.95 : 0.04), smoothstep(r, r * 0.4, d) * 0.85);
        }
    }
    float hf = floor(uFrame / 2.0);
    if (rnd(hf, 50.0) < 0.05 * dirt) {      // hair in the gate
        vec2 a = vec2(rnd(hf, 51.0) * asp, rnd(hf, 52.0));
        vec2 b = a + (vec2(rnd(hf, 53.0), rnd(hf, 54.0)) - 0.5) * 0.12;
        vec2 e = b + (vec2(rnd(hf, 55.0), rnd(hf, 56.0)) - 0.5) * 0.10;
        c *= 1.0 - 0.8 * smoothstep(0.0022, 0.0006, min(seg(p, a, b), seg(p, b, e)));
    }
    for (int i = 0; i < 2; i++) {           // running scratches
        float k = float(i), ep = floor(uTime * 0.7 + k * 0.5);
        if (rnd(ep, k, 60.0) < 0.35 * dirt) {
            float x = rnd(ep, k, 61.0) + (noise1(uTime * 9.0, k + 62.0) - 0.5) * 0.004;
            float l = smoothstep(0.0011, 0.0003, abs(vUv.x - x)) * (0.4 + 0.6 * noise1(vUv.y * 9.0 + uTime * 40.0, k));
            c = mix(c, vec3(0.80, 0.92, 0.66), l * 0.5);
        }
    }
    c *= 0.965 + 0.07 * (rnd(uFrame, 70.0) - 0.5) * (1.0 + uWear) + 0.03 * noise1(uTime * 1.3, 71.0);

    float lk = smoothstep(0.74 - 0.35 * uWear, 1.0, noise1(uTime * 0.35, 80.0)) + uGlitch * 0.8;
    float side = noise1(uTime * 0.21, 81.0) > 0.5 ? vUv.x : 1.0 - vUv.x;
    float edge = exp(-side * (3.2 + 2.5 * noise1(vUv.y * 2.0 + uTime * 0.5, 82.0)));
    c = 1.0 - (1.0 - clamp(c, 0.0, 1.0)) * (1.0 - vec3(1.0, 0.42, 0.10) * edge * lk * 0.85);

    vec2 v = (vUv - 0.5) * vec2(1.0, 0.94);
    c *= 1.0 - smoothstep(0.24, 0.92, length(v) * 1.15) * 0.75;
    // soft rounded film gate
    vec2 q = abs(p - vec2(asp, 1.0) * 0.5) - (vec2(asp, 1.0) * 0.5 - 0.018) + 0.045;
    float gate = length(max(q, 0.0)) - 0.045 + (noise1(atan(p.y - 0.5, p.x - asp * 0.5) * 40.0, 90.0) - 0.5) * 0.0016;
    c *= smoothstep(0.004, -0.004, gate);
    o = vec4(clamp(c, 0.0, 1.0), 1.0);
}
