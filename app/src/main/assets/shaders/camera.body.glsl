precision highp float;
in vec2 vUv;
out vec4 o;
uniform SAMPLER uCam;
uniform sampler2D uOld;       // last frame of the previous lens
uniform mat4 uSt;             // SurfaceTexture transform
uniform mat2 uRot;            // display -> natural orientation
uniform vec2 uFit;            // aspect-fill crop
uniform float uZoom;          // digital zoom on top of the lens
uniform vec2 uMirror;
uniform vec2 uStep;           // one output pixel, in uv
uniform float uDissolve;      // 1 = only new lens
uniform float uOldScale;      // zoom progress since uOld was taken
uniform vec2 uShift;          // residual parallax, decays to 0
uniform vec3 uGain;           // residual colour difference, decays to 1
vec3 cam(vec2 uv) {
    vec2 c = (uv - 0.5) * uMirror * uFit / uZoom;
    c = clamp(uRot * c + 0.5, 0.001, 0.999);
    return texture(uCam, (uSt * vec4(c, 0.0, 1.0)).xy).rgb;
}
void main() {
    vec2 uv = vUv + uShift;
    // 3x3 box: the sensor stream is several times larger than the target
    vec3 c = vec3(0.0);
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
        c += cam(uv + vec2(float(i), float(j)) * uStep * 0.333);
    c = c / 9.0 * uGain;
    if (uDissolve < 1.0) {
        vec2 q = (vUv - 0.5) / uOldScale + 0.5;
        c = mix(texture(uOld, clamp(q, 0.001, 0.999)).rgb, c, uDissolve);
    }
    o = vec4(c, 1.0);
}
