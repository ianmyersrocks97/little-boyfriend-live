#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#endif
// Corrugated cardboard (Phase 4 textile pack). Smooth flute ribs along the surface's vertical axis (gravity-aligned: ribs follow the surface), kraft-paper
// tone relit by the source (35 percent of its hue kept) so silhouettes and detail stay readable, soft valley shading and a stretched paper grain.
// DUAL shader: surface (triplanar) when depth is live, screen space otherwise.
uniform sampler2D uSrc;
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
const vec2 SCELL = vec2(20.0, 20.0);   // one flute
const float SREL = 0.55;
vec3 look(vec2 p, vec2 cuv, vec2 q, float aa, out vec2 dh) {
  float fd = 1.0 - smoothstep(0.2, 0.45, aa);
  vec3 s = 0.4 * texture2D(uSrc, vUv).rgb + 0.15 * (texture2D(uSrc, vUv + vec2(q.x, 0.0)).rgb + texture2D(uSrc, vUv - vec2(q.x, 0.0)).rgb
         + texture2D(uSrc, vUv + vec2(0.0, q.y)).rgb + texture2D(uSrc, vUv - vec2(0.0, q.y)).rgb);
  float rib = 0.5 - 0.5 * cos(6.28318 * p.x);
  vec3 kraft = mix(vec3(0.74, 0.56, 0.36), saturate3(s, 1.0), 0.35);
  vec3 col = relight(kraft, 0.10 + 0.88 * pow(clamp(luma(s), 0.0, 1.0), 0.8));
  col *= mix(1.0, 0.86 + 0.14 * rib, fd);                                  // valleys a touch darker
  float grain = snoise(vec2(p.x * 7.0, p.y * 1.3)) * 0.04 + (hash21(floor(p * vec2(9.0, 14.0))) - 0.5) * 0.03;
  col *= 1.0 + fd * grain;
  dh = fd * vec2(0.5 * sin(6.28318 * p.x), 0.0);                            // height = 0.16 * rib
  return col;
}
