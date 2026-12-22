#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uTex;    // input of this pass
uniform sampler2D uPrev;   // history: previous input (tape/DV) or previous output (3GP/CCTV)
uniform vec2 uSrc;         // size of uTex
uniform vec2 uOut;         // size of the render target
uniform float uTime;       // seconds
uniform float uFrame;      // frame counter, wraps at 4096
uniform float uGlitch;     // 0..1, finger / shake
uniform float uWear;       // 0..1, "how bad is the tape"
uniform float uTracking;   // 0..1, tracking error
uniform vec4 uAdj;         // brightness, contrast, saturation, tint
uniform float uSharp;      // -1..1
uniform int uFilter;       // 0 none, 1 b&w, 2 sepia, 3 night, 4 warm, 5 cool
uniform vec4 uParam;       // style parameters

uint pcg(uint v) {
    uint s = v * 747796405u + 2891336453u;
    uint w = ((s >> ((s >> 28u) + 4u)) ^ s) * 277803737u;
    return (w >> 22u) ^ w;
}
float rnd(float a) { return float(pcg(uint(int(a) + 65536)) >> 8u) / 16777216.0; }
float rnd(float a, float b) {
    return float(pcg(pcg(uint(int(a) + 65536)) + uint(int(b) + 65536)) >> 8u) / 16777216.0;
}
float rnd(float a, float b, float c) {
    return float(pcg(pcg(pcg(uint(int(a) + 65536)) + uint(int(b) + 65536)) + uint(int(c) + 65536)) >> 8u) / 16777216.0;
}
float noise1(float x, float seed) {
    float i = floor(x), f = fract(x);
    f = f * f * (3.0 - 2.0 * f);
    return mix(rnd(i, seed), rnd(i + 1.0, seed), f);
}
float noise2(vec2 p, float seed) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(rnd(i.x, i.y, seed), rnd(i.x + 1.0, i.y, seed), f.x),
               mix(rnd(i.x, i.y + 1.0, seed), rnd(i.x + 1.0, i.y + 1.0, seed), f.x), f.y);
}
vec3 toYiq(vec3 c) {
    return vec3(dot(c, vec3(0.299, 0.587, 0.114)),
                dot(c, vec3(0.596, -0.274, -0.322)),
                dot(c, vec3(0.211, -0.523, 0.312)));
}
vec3 toRgb(vec3 c) {
    return vec3(c.x + 0.956 * c.y + 0.621 * c.z,
                c.x - 0.272 * c.y - 0.647 * c.z,
                c.x - 1.106 * c.y + 1.703 * c.z);
}
vec3 adjust(vec3 c) {
    c = (c - 0.5) * (1.0 + uAdj.y * 0.6) + 0.5 + uAdj.x * 0.3;
    vec3 y = toYiq(c);
    y.yz *= 1.0 + uAdj.z;
    float a = uAdj.w * 0.6;
    y.yz = mat2(cos(a), sin(a), -sin(a), cos(a)) * y.yz;
    if (uFilter == 1) y.yz = vec2(0.0);
    else if (uFilter == 2) y.yz = vec2(0.10, -0.015) * smoothstep(0.0, 0.5, y.x);
    c = toRgb(y);
    if (uFilter == 3) c = vec3(0.12, 1.0, 0.30) * pow(max(y.x, 0.0), 0.75) * 1.05;
    else if (uFilter == 4) c *= vec3(1.10, 1.0, 0.82);
    else if (uFilter == 5) c *= vec3(0.86, 1.0, 1.14);
    return c;
}
