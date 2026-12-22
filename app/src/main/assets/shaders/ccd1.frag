#include common.glsl
// Early-2000s CCD compact: punchy, cyan-ish shadows, clipped highlights, vertical smear, chroma noise.
void main() {
    vec2 px = 1.0 / uSrc;
    vec2 uv = vUv;
    vec3 c = texture(uTex, uv).rgb;
    // lateral fringe grows to the corners
    vec2 r = (uv - 0.5) * dot(uv - 0.5, uv - 0.5) * 0.010;
    c.r = texture(uTex, uv + r).r; c.b = texture(uTex, uv - r * 1.6).b;
    vec3 bl = vec3(0.0);
    bl += texture(uTex, uv + vec2(1.4, 0.0) * px).rgb + texture(uTex, uv - vec2(1.4, 0.0) * px).rgb;
    bl += texture(uTex, uv + vec2(0.0, 1.4) * px).rgb + texture(uTex, uv - vec2(0.0, 1.4) * px).rgb;
    c += clamp((c - bl * 0.25) * (0.95 + uSharp), -0.16, 0.16);
    // CCD smear: overexposed wells leak along the whole column
    float s = 0.0;
    for (int i = 0; i < 28; i++) {
        float y = (float(i) + 0.5) / 28.0;
        vec3 q = texture(uTex, vec2(uv.x, y)).rgb;
        float b = min(q.r, min(q.g, q.b));
        s += smoothstep(0.90 - 0.45 * uGlitch, 1.0, b);
    }
    c += vec3(0.80, 0.70, 1.0) * s / 28.0 * (0.30 + 0.5 * uWear + 1.6 * uGlitch);
    float Y = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(Y), c, 1.24);
    c = pow(max(c, 0.0), vec3(1.0, 0.97, 0.94));
    c = mix(c, c * c * (3.0 - 2.0 * c), 0.62);
    c = c * 1.06 + vec3(-0.006, 0.004, 0.018) * (1.0 - Y);
    float dark = mix(1.3, 0.25, smoothstep(0.0, 0.7, Y));
    vec2 g = floor(uv * uSrc);
    vec3 n = vec3(rnd(g.x, g.y, uFrame), rnd(g.x, g.y, uFrame + 31.0), rnd(g.x, g.y, uFrame + 67.0)) - 0.5;
    vec2 g2 = uv * uSrc / 3.0;
    vec2 cn = vec2(noise2(g2, uFrame + 5.0), noise2(g2, uFrame + 9.0)) - 0.5;
    c += (n * 0.05 + vec3(cn.x, -0.3 * (cn.x + cn.y), cn.y) * 0.09) * dark * (0.6 + 1.6 * uWear);
    // glitch: rows read out late
    if (uGlitch > 0.01) {
        float row = floor(uv.y * 40.0);
        if (rnd(row, floor(uFrame / 2.0)) < uGlitch * 0.35) c = c.gbr * vec3(1.1, 0.8, 1.2);
    }
    o = vec4(clamp(adjust(c), 0.0, 1.0), 1.0);
}
