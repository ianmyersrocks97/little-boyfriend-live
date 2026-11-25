#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Printed Comic: vivid simplified colour (4 soft bands), 2.5 ref-px dark ink, orderly 45-degree halftone dots
// (7 ref-px pitch, analytic anti-aliased coverage from darkness) printed in the shadows, light paper tone + tooth.
uniform sampler2D uPass1;
uniform sampler2D uTex0;   // paper_tooth
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec2 ru = uRef / uSize;
  vec3 b = texture2D(uPass1, vUv).rgb;
  float l = luma(b);
  float lq = mix(l, softQuant(l * 0.96 + 0.02, 4.0, 0.2), 0.9);
  vec3 c = saturate3(relight(b, lq * 0.92 + 0.12), 1.35);
  // ink
  float e = smoothstep(0.14, 0.34, length(sobelLuma(uPass1, vUv, ru * 1.4)));
  float e2 = smoothstep(0.14, 0.34, length(sobelLuma(uPass1, vUv, ru * 2.4)));
  float ink = max(e, e2 * 0.85);
  // halftone, pitch P output px, rotated 45 deg, in output pixels so it is stable and scale-correct
  float P = 7.0 * uRef;
  vec2 q = vUv * uSize;
  vec2 r = vec2(q.x + q.y, q.y - q.x) * 0.70710678 / P;
  vec2 d = fract(r) - 0.5;
  float dist = length(d);
  float dark = clamp(1.0 - lq * 1.08, 0.0, 1.0);
  float rad = 0.72 * sqrt(dark);
  float aa = max(0.9 / P, 0.06);
  float cov = 1.0 - smoothstep(rad - aa, rad + aa, dist);
  c = mix(c, c * vec3(0.42, 0.38, 0.50), cov * smoothstep(0.05, 0.3, dark));
  c = mix(c, vec3(0.09, 0.08, 0.13), ink * 0.92);
  float t = texture2D(uTex0, vUv * uSize / (512.0 * uRef * 1.0)).r - 0.5;
  c = c * vec3(0.985, 0.97, 0.93) + 0.012;
  c *= 1.0 + t * 0.12;
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
