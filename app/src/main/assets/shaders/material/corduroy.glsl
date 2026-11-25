#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#endif
// Corduroy (Phase 4 textile pack). Wales (ridges) run along the surface's vertical axis (gravity-aligned): upright on walls, away from the camera on a floor,
// so they follow surface orientation. Soft round crests, softened grooves, short pile nap. Colour = source (area-averaged across the wale, saturated a touch).
// DUAL shader: surface (triplanar) when depth is live, screen space otherwise.
uniform sampler2D uSrc;
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
const vec2 SCELL = vec2(22.0, 22.0);   // one wale
const float SREL = 0.50;
float ch(float x) { return 0.20 * pow(max(sin(3.14159 * fract(x)), 0.0), 0.7); }   // crest height in wale widths
vec3 look(vec2 p, vec2 cuv, vec2 q, float aa, out vec2 dh) {
  float fd = 1.0 - smoothstep(0.2, 0.45, aa);
  vec2 qq = vec2(q.x * 2.2, 0.0);                      // average across the wale in screen space, smooth along it
  vec3 s = 0.4 * texture2D(uSrc, vUv).rgb + 0.3 * (texture2D(uSrc, vUv + qq).rgb + texture2D(uSrc, vUv - qq).rgb);
  s = saturate3(s, 1.12);
  float crest = pow(max(sin(3.14159 * fract(p.x)), 0.0), 0.7);
  float nap = hash21(vec2(floor(p.x), floor(p.y * 5.0)));
  vec3 col = s * mix(0.84, mix(0.55, 1.07, smoothstep(0.03, 0.65, crest)), fd);
  col *= 1.0 + fd * 0.07 * (nap - 0.5) + fd * 0.04 * snoise(vec2(p.x * 3.0, p.y * 0.7));   // nap and pile streaks along the wale
  float e = 0.02;
  dh = fd * vec2((ch(p.x + e) - ch(p.x)) / e, 0.0);
  return col;
}
