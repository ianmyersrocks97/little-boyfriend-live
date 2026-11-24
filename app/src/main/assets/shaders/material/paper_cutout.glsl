#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Paper Cutout: 5 broad flat bands, a 1.5 / 3 ref-px offset shadow cast by lighter bands onto darker neighbours
// (up-left light), subtle paper tooth, no outline. A visual overlap cue only, not segmentation.
uniform sampler2D uPass1;
uniform sampler2D uTex0;   // paper_tooth
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
float band(vec2 uv) { return softQuant(luma(texture2D(uPass1, uv).rgb) * 0.96 + 0.02, 5.0, 0.10); }
void main() {
  vec2 ru = uRef / uSize;
  vec3 b = texture2D(uPass1, vUv).rgb;
  float lq = band(vUv);
  vec3 c = saturate3(relight(b, lq * 0.9 + 0.07), 1.12);
  vec2 L = vec2(-1.0, 1.0);          // light travels from upper-left; paper above shades what lies down-right of it
  float s1 = clamp((band(vUv + L * ru * 1.5) - lq) * 5.0, 0.0, 1.0);
  float s2 = clamp((band(vUv + L * ru * 3.0) - lq) * 5.0, 0.0, 1.0);
  float sh = max(s1, 0.55 * s2);
  c *= 1.0 - 0.30 * sh;
  float t = texture2D(uTex0, vUv * uSize / (512.0 * uRef * 0.9)).r - 0.5;
  c *= 1.0 + t * 0.20;
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
