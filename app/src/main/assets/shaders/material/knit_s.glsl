#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#endif
// Knitted wool, surface variant (Phase 4). Same stockinette V stitches, yarn colours, twisted ply and fuzzy rim as knit.glsl, laid on the surface
// (triplanar, gravity-aligned) with a rounded-yarn height field (legs stand proud, gaps recessed) for a restrained normal relief. Screen-space fallback
// where depth is missing. Driver = surface_main.glsl.
uniform sampler2D uSrc;
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
const vec2 SCELL = vec2(28.0, 32.0);
const float SREL = 0.30;
const float R = 0.27;
const vec2 aL = vec2(-0.30, 0.44), bL = vec2(-0.03, -0.44), aR = vec2(0.30, 0.44), bR = vec2(0.03, -0.44);
float kh(vec2 f) {   // yarn height in cell widths
  vec2 u = vec2(f.x - 0.5, (f.y - 0.5) * SCELL.y / SCELL.x);
  float dL = sdSeg(u, aL, bL), dR = sdSeg(u, aR, bR);
  return 0.16 * max(sqrt(clamp(1.0 - (dL / R) * (dL / R), 0.0, 1.0)), sqrt(clamp(1.0 - (dR / R) * (dR / R), 0.0, 1.0)));
}
vec3 look(vec2 p, vec2 cuv, vec2 q, float aa, out vec2 dh) {
  vec2 c = floor(p);
  vec2 f = p - c;
  vec3 s = 0.28 * texture2D(uSrc, cuv).rgb + 0.18 * (texture2D(uSrc, cuv + vec2(q.x, q.y)).rgb + texture2D(uSrc, cuv + vec2(-q.x, q.y)).rgb
         + texture2D(uSrc, cuv + vec2(q.x, -q.y)).rgb + texture2D(uSrc, cuv + vec2(-q.x, -q.y)).rgb);
  vec2 h = hash22(c + vec2(8.3, 1.9));
  vec3 yarn = saturate3(s, 1.2);
  yarn = mix(yarn, vec3(softQuant(yarn.r, 8.0, 0.2), softQuant(yarn.g, 8.0, 0.2), softQuant(yarn.b, 8.0, 0.2)), 0.5);
  yarn *= 0.94 + 0.12 * h.x;
  float fd = 1.0 - smoothstep(0.2, 0.45, aa);          // ply stripes / fibre noise fade when a stitch is a few px
  vec2 u = vec2(f.x - 0.5, (f.y - 0.5) * SCELL.y / SCELL.x);
  float fz = 1.0 + 0.10 * fd * snoise(p * vec2(5.0, 4.0));
  float dL = sdSeg(u, aL, bL), dR = sdSeg(u, aR, bR);
  float mL = 1.0 - smoothstep(R * fz - aa, R * fz + aa, dL);
  float mR = 1.0 - smoothstep(R * fz - aa, R * fz + aa, dR);
  vec2 dirL = normalize(bL - aL), dirR = normalize(bR - aR);
  float alL = dot(u - aL, dirL), alR = dot(u - aR, dirR);
  float acL = dot(u - aL, vec2(-dirL.y, dirL.x)), acR = dot(u - aR, vec2(-dirR.y, dirR.x));
  float cylL = sqrt(clamp(1.0 - (dL / R) * (dL / R), 0.0, 1.0)), cylR = sqrt(clamp(1.0 - (dR / R) * (dR / R), 0.0, 1.0));
  float shL = (0.50 + 0.66 * cylL) * (1.0 + 0.16 * acL / R) * (1.0 - fd * 0.10 + fd * 0.10 * sin(alL * 62.0 - acL * 14.0));
  float shR = (0.50 + 0.66 * cylR) * (1.0 + 0.16 * acR / R) * (1.0 - fd * 0.10 + fd * 0.10 * sin(alR * 62.0 - acR * 14.0));
  vec3 col = yarn * 0.38;
  col = mix(col, yarn * shL, mL);
  col = mix(col, yarn * shR * 1.04, mR);
  col *= 1.0 + 0.05 * fd * snoise(p * vec2(11.0, 9.0) + c * 3.0);
  float e = 0.03, h0 = kh(f);
  dh = fd * vec2(kh(f + vec2(e, 0.0)) - h0, kh(f + vec2(0.0, e)) - h0) / e;
  return col;
}
