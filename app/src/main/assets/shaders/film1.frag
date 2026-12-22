#include common.glsl
// Super 8 reversal stock: gate weave, halation, warm curve.
void main() {
    vec2 px = 1.0 / uSrc;
    vec2 weave = vec2(noise1(uTime * 2.1, 1.0) - 0.5, noise1(uTime * 2.7, 2.0) - 0.5) * 0.006
               + (vec2(rnd(uFrame, 1.0), rnd(uFrame, 2.0)) - 0.5) * vec2(0.0016, 0.0030) * (1.0 + 2.0 * uWear);
    // glitch: the claw misses the perforation
    float slip = uGlitch * (noise1(uTime * 5.0, 8.0) - 0.5) * 0.5;
    if (uGlitch > 0.4 && rnd(uFrame, 44.0) < 0.35) slip += (rnd(uFrame, 45.0) - 0.5) * 0.7;
    vec2 uv = (vUv - 0.5) * 0.982 + 0.5 + weave + vec2(0.0, slip);
    float frameLine = abs(fract(uv.y) - 0.5);
    uv.y = fract(uv.y);
    vec3 c = vec3(0.0), hal = vec3(0.0);
    for (int i = 0; i < 12; i++) {
        float a = float(i) * 2.39996, r = sqrt((float(i) + 0.5) / 12.0);
        vec2 d = vec2(cos(a), sin(a)) * r;
        c += texture(uTex, uv + d * px * 1.25 * (1.0 - 0.6 * uSharp)).rgb;
        hal += max(texture(uTex, uv + d * px * 16.0).rgb - 0.62, 0.0);
    }
    c /= 12.0; hal /= 12.0;
    c += vec3(1.0, 0.32, 0.08) * hal.r * 0.85;
    c *= vec3(1.05, 0.97, 0.84);
    c = max(c - 0.015, 0.0);
    c = min(c, 0.7) + (1.0 - exp(-max(c - 0.7, 0.0) * 2.4)) * 0.30;     // shoulder
    c = c * c * (3.0 - 2.0 * c) * 0.55 + c * 0.44;                      // S-curve
    float Y = dot(c, vec3(0.3, 0.59, 0.11));
    c = mix(vec3(Y), c, 1.10);
    c = mix(c, c * vec3(0.88, 1.03, 1.04), (1.0 - smoothstep(0.0, 0.35, Y)) * 0.6);
    c += vec3(0.030, 0.016, 0.012);
    if (slip != 0.0) c *= smoothstep(0.5, 0.485, frameLine);
    o = vec4(clamp(adjust(c), 0.0, 1.0), 1.0);
}
