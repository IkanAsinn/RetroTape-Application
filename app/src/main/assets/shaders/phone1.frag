#include common.glsl
// 3GP / H.263 at QCIF. A real (truncated) 8x8 DCT with coarse quantisation, 16x16 chroma
// macroblocks and skipped blocks that simply keep the previous frame.
const float PI = 3.14159265;
vec3 cam(vec2 p) {                       // cheap CMOS sensor: soft, milky, a bit green
    vec3 c = texture(uTex, (p + 0.5) / uSrc).rgb;
    c = pow(c, vec3(0.88));
    c = mix(vec3(dot(c, vec3(0.3, 0.6, 0.1))), c, 0.82);
    return c * vec3(0.98, 1.02, 0.93) * 0.93 + vec3(0.050, 0.055, 0.060);
}
void main() {
    vec2 P = floor(vUv * uSrc);
    vec2 B = floor(P / 8.0) * 8.0, M = floor(P / 16.0) * 16.0;
    float key = mod(uFrame, 45.0);
    vec2 shift = vec2(0.0);
    float bad = rnd(M.x, M.y, floor(uFrame / 2.0));
    bool broken = bad < uGlitch * 0.55 + max(uWear - 0.5, 0.0) * 0.02;
    if (broken) shift = floor((vec2(rnd(M.x, uFrame, M.y), rnd(M.y, uFrame, M.x)) - 0.5) * 5.0) * 8.0;

    float cf[15];
    for (int i = 0; i < 15; i++) cf[i] = 0.0;
    vec2 lp = (P - B + 0.5) * PI / 8.0;
    vec2 chroma = vec2(0.0), cx = vec2(0.0), cy = vec2(0.0);
    float diff = 0.0;
    for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) {
        vec2 q = vec2(float(i), float(j));
        float y = toYiq(cam(B + q + shift)).x - 0.5;
        vec2 a = (q + 0.5) * PI / 8.0;
        float u1 = cos(a.x), u2 = cos(2.0 * a.x), u3 = cos(3.0 * a.x), u4 = cos(4.0 * a.x);
        float v1 = cos(a.y), v2 = cos(2.0 * a.y), v3 = cos(3.0 * a.y), v4 = cos(4.0 * a.y);
        cf[0] += y; cf[1] += y * u1; cf[2] += y * v1; cf[3] += y * u1 * v1; cf[4] += y * u2;
        cf[5] += y * v2; cf[6] += y * u3; cf[7] += y * v3; cf[8] += y * u2 * v1; cf[9] += y * u1 * v2;
        cf[10] += y * u2 * v2; cf[11] += y * u4; cf[12] += y * v4; cf[13] += y * u3 * v1; cf[14] += y * u1 * v3;
        vec2 cc = toYiq(cam(M + q * 2.0 + 0.5 + shift)).yz;
        chroma += cc; cx += cc * u1; cy += cc * v1;
        diff += abs(toYiq(texture(uPrev, (M + q * 2.0 + 0.5) / uSrc).rgb).x - y - 0.5) * step(4.0, float(i + j));
    }
    float Q = (0.012 + 0.050 * uWear) * (1.0 - 0.45 * uSharp) * (key < 1.0 ? 1.5 : 1.0);
    #define QZ(v, s) (floor((v) / (s) + 0.5) * (s))
    cf[0] = QZ(cf[0] / 64.0, 0.016);
    for (int i = 1; i < 15; i++) {
        bool mixed = i == 3 || i == 8 || i == 9 || i == 10 || i > 12;
        cf[i] = QZ(cf[i] / (mixed ? 16.0 : 32.0), Q * (i < 3 ? 0.8 : (i < 6 ? 1.1 : (i < 10 ? 1.4 : 1.8))));
    }
    float u1 = cos(lp.x), u2 = cos(2.0 * lp.x), u3 = cos(3.0 * lp.x), u4 = cos(4.0 * lp.x);
    float v1 = cos(lp.y), v2 = cos(2.0 * lp.y), v3 = cos(3.0 * lp.y), v4 = cos(4.0 * lp.y);
    float Y = cf[0] + cf[1] * u1 + cf[2] * v1 + cf[3] * u1 * v1 + cf[4] * u2 + cf[5] * v2
            + cf[6] * u3 + cf[7] * v3 + cf[8] * u2 * v1 + cf[9] * u1 * v2
            + cf[10] * u2 * v2 + cf[11] * u4 + cf[12] * v4 + cf[13] * u3 * v1 + cf[14] * u1 * v3 + 0.5;
    vec2 mp = (P - M + 0.5) * PI / 16.0;
    vec2 C = QZ(chroma / 64.0, 0.010) + QZ(cx / 32.0, 0.018) * cos(mp.x) + QZ(cy / 32.0, 0.018) * cos(mp.y);
    vec3 c = adjust(toRgb(vec3(Y, C * 1.1)));
    if (broken) c = mix(c, c.brg, 0.35);
    // P-frame "skip": block did not change enough to be worth the bits
    if (key >= 1.0 && uFrame > 1.0 && diff / 48.0 < 0.010 && !broken) c = texture(uPrev, vUv).rgb;
    c = floor(c * vec3(63.0) + 0.5) / 63.0;
    o = vec4(clamp(c, 0.0, 1.0), 1.0);
}
