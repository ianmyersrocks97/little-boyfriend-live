#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Crosshatch Ink (extra look): same XDoG-lite lines + nested hatch tiles as Pencil, but blue-black ink on warm cream
// paper with a bolder line and a faint colour wash so it reads as pen, not graphite. Uses graphite_blur.glsl as pass 0.
uniform sampler2D uPass0;
uniform sampler2D uTex0;   // hatch_a
uniform sampler2D uTex1;   // hatch_b
uniform sampler2D uTex2;   // paper_tooth
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec3 p = texture2D(uPass0, vUv).rgb;
  float line = xdogRel(p.r, p.g, 14.0, 0.95, 6.0);
  float tone = clamp(pow(max(p.g, 0.0), 0.8) * 1.08, 0.0, 1.0);
  float t = 0.9 + tone * 4.1;
  vec2 px = vUv * uSize / (256.0 * 3.0 * uRef) + vec2(0.21, 0.57);
  vec3 ha = texture2D(uTex0, px).rgb;
  vec3 hb = texture2D(uTex1, px).rgb;
  float lv = t < 1.0 ? mix(hb.b, hb.g, t) : t < 2.0 ? mix(hb.g, hb.r, t - 1.0) : t < 3.0 ? mix(hb.r, ha.b, t - 2.0)
           : t < 4.0 ? mix(ha.b, ha.g, t - 3.0) : mix(ha.g, ha.r, t - 4.0);
  lv = mix(lv, 1.0, smoothstep(4.2, 5.0, t));
  float ink = min(line, lv);
  float tooth = texture2D(uTex2, vUv * uSize / (512.0 * 1.2 * uRef)).r - 0.5;
  vec3 paper = vec3(0.965, 0.935, 0.85) * (1.0 + tooth * 0.07);
  vec3 inkc = vec3(0.10, 0.11, 0.20);
  gl_FragColor = vec4(mix(inkc, paper, ink), 1.0);
}
