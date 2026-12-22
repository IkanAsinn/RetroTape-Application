#include common.glsl
// MiniDV: interlaced, over-sharpened, 4:1:1 chroma, crisp but thin highlights.
vec3 src(vec2 uv, float line) {
    return mod(line, 2.0) > 0.5 ? mix(texture(uTex, uv).rgb, texture(uPrev, uv).rgb, 0.9) : texture(uTex, uv).rgb;
}
void main() {
    vec2 px = 1.0 / uSrc;
    vec2 uv = vUv;
    float line = floor((1.0 - vUv.y) * uSrc.y);
    // glitch / wear: concealed macroblocks repeat data from elsewhere
    vec2 mb = floor(uv * uSrc / vec2(32.0, 16.0));
    float bad = rnd(mb.x, mb.y, floor(uFrame / 3.0));
    float strip = step(0.60, noise1(mb.y * 0.7, floor(uFrame / 4.0)));
    float p = uGlitch * (0.25 + 0.6 * strip) + uWear * uWear * 0.012;
    bool hit = bad < p;
    if (hit) uv = (mb + fract(uv * uSrc / vec2(32.0, 16.0)) * vec2(1.0, 1.0)
                 + vec2(floor(rnd(mb.y, uFrame) * 7.0) - 3.0, 0.0)) * vec2(32.0, 16.0) * px;
    float y = toYiq(src(uv, line)).x;
    float h = 0.0;
    h += toYiq(src(uv + vec2(1.5 * px.x, 0.0), line)).x + toYiq(src(uv - vec2(1.5 * px.x, 0.0), line)).x;
    h += toYiq(texture(uTex, uv + vec2(0.0, 1.5 * px.y)).rgb).x + toYiq(texture(uTex, uv - vec2(0.0, 1.5 * px.y)).rgb).x;
    float Y = y + clamp((y - h * 0.25) * (0.75 + uSharp), -0.13, 0.13);
    float cx = (floor(uv.x * uSrc.x / 4.0) + 0.5) * 4.0 * px.x;
    vec2 C = 0.5 * (toYiq(texture(uTex, vec2(mix(cx, uv.x, 0.4), uv.y)).rgb).yz
                  + toYiq(texture(uTex, vec2(cx + 3.0 * px.x, uv.y)).rgb).yz);
    if (hit) { Y = floor(Y * 9.0 + 0.5) / 9.0; C *= 1.5; }
    float n = rnd(floor(vUv.x * uSrc.x), line, uFrame) - 0.5;
    Y += n * (0.022 + 0.06 * uWear) * (1.2 - Y);
    Y = Y * 1.09 - 0.02;
    Y = Y < 0.80 ? Y : min(1.0, 0.80 + (Y - 0.80) * 1.15);
    vec3 c = toRgb(vec3(Y, C * 1.10));
    c *= vec3(0.985, 1.0, 1.035);
    o = vec4(clamp(adjust(c), 0.0, 1.0), 1.0);
}
