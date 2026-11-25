#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Watercolor (extra look): pastel wash from the strongly flattened base, wobbly wet edges (webgl-noise simplex warps the
// sample position, static in screen space), pigment pooling darker at contours, paper granulation. No ink line.
uniform sampler2D uPass3;
uniform sampler2D uTex0;   // paper_tooth
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec2 ru = uRef / uSize;
  vec2 p = vUv * uSize / uRef;                 // ref-px space, resolution independent
  vec2 w = vec2(snoise(p * 0.018), snoise(p * 0.018 + 17.3)) * 2.0 * ru;
  vec3 b = texture2D(uPass3, vUv + w).rgb;
  float l = luma(b);
  vec3 c = saturate3(relight(b, 0.18 + l * 0.8), 0.82);
  c = mix(c, vec3(1.0), 0.08);                 // wash: pigment never reaches full strength
  float e = smoothstep(0.04, 0.22, length(sobelLuma(uPass3, vUv + w, ru * 2.0)));
  c *= 1.0 - 0.18 * e;                         // pooled pigment at the wet edge
  float t = texture2D(uTex0, vUv * uSize / (512.0 * uRef * 0.9)).r - 0.5;
  c *= 1.0 + t * 0.22 * (1.0 - 0.5 * l);       // granulation shows more in the pigment
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
