#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Pencil final: XDoG-lite contour lines + nested hatch tones (spite/cross-hatching tiles) on off-white paper.
uniform sampler2D uPass0;
uniform sampler2D uTex0;   // hatch_a: R,G,B = tone levels 0,1,2 (light -> mid)
uniform sampler2D uTex1;   // hatch_b: R,G,B = tone levels 3,4,5 (dark)
uniform sampler2D uTex2;   // paper_tooth
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec3 p = texture2D(uPass0, vUv).rgb;
  // contour: XDoG-lite on blurred luma (paper=1, ink=0)
  float line = xdogRel(p.r, p.g, 12.0, 0.95, 8.0);
  // tone: widen contrast a bit then drive nested hatch levels (6 levels -> 5 blends)
  float tone = clamp(pow(max(p.g, 0.0), 0.72) * 1.1, 0.0, 1.0);   // lift darks so shirts/hair stay mid-hatch, not black
  vec2 px = vUv * uSize / (256.0 * 2.4 * uRef);              // tile of 256 spans ~460 ref-px, lines ~1.8 px
  vec3 ha = texture2D(uTex0, px).rgb;
  vec3 hb = texture2D(uTex1, px).rgb;
  float t = 0.7 + tone * 4.3;     // 0 = darkest .. 5 = lightest; never reach solid black from tone alone
  // piecewise select by t (all blends are already continuous)
  float lv = t < 1.0 ? mix(hb.b, hb.g, t) : t < 2.0 ? mix(hb.g, hb.r, t - 1.0) : t < 3.0 ? mix(hb.r, ha.b, t - 2.0)
           : t < 4.0 ? mix(ha.b, ha.g, t - 3.0) : mix(ha.g, ha.r, t - 4.0);
  lv = mix(lv, 1.0, smoothstep(4.2, 5.0, t));
  float paper = 0.935 + (texture2D(uTex2, vUv * uSize / (512.0 * 1.2 * uRef)).r - 0.5) * 0.07;
  float graphite = 0.20;                       // neutral dark grey, not pure black
  float ink = min(line, mix(1.0, lv, 0.9));    // lines and hatch both darken, never lighten
  float v = mix(graphite, 1.0, ink) * paper;
  gl_FragColor = vec4(vec3(v) * vec3(1.0, 0.995, 0.985), 1.0);
}
