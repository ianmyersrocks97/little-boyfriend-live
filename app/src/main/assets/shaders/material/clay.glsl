#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Claymation: strongly flattened matte colour, soft-knee highlight compression, curvature-ish shading from the
// smoothed luma (cavity + light-direction cue, +-6%), low clay micro texture, sparse fingerprints on flat areas only. No ink.
uniform sampler2D uPass3;
uniform sampler2D uTex0;   // clay_micro
uniform sampler2D uTex1;   // fingerprints
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec2 ru = uRef / uSize;
  vec3 b = texture2D(uPass3, vUv).rgb;
  float l = luma(b);
  // soft knee: highlights above 0.6 are squeezed (no plastic gloss)
  float k = 0.6;
  float lc = l < k ? l : k + (1.0 - k) * 0.85 * tanh1((l - k) / (1.0 - k));
  vec3 c = saturate3(relight(b, lc * 0.97 + 0.015), 1.06);
  // curvature cue: cavity = luma minus the mean of a ring 11 ref-px out; light from upper-left
  float ring = 0.0;
  ring += luma(texture2D(uPass3, vUv + ru * vec2(11.0, 0.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(-11.0, 0.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(0.0, 11.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(0.0, -11.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(8.0, 8.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(-8.0, -8.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(8.0, -8.0)).rgb);
  ring += luma(texture2D(uPass3, vUv + ru * vec2(-8.0, 8.0)).rgb);
  float cav = clamp((l - ring / 8.0) * 0.9, -0.06, 0.06);
  float dirl = luma(texture2D(uPass3, vUv + ru * vec2(-5.0, 5.0)).rgb) - luma(texture2D(uPass3, vUv + ru * vec2(5.0, -5.0)).rgb);
  c *= 1.0 + cav + clamp(dirl * 0.25, -0.05, 0.05);
  // edge/detail mask: texture and fingerprints must not cross contours
  float e = smoothstep(0.06, 0.28, length(sobelLuma(uPass3, vUv, ru * 1.5)));
  float micro = texture2D(uTex0, vUv * uSize / (512.0 * uRef * 0.9)).r - 0.5;
  c *= 1.0 + micro * 0.09 * (1.0 - 0.6 * e);
  float fp = texture2D(uTex1, vUv * uSize / (512.0 * uRef * 2.8) + vec2(0.13, 0.41)).r - 0.5;
  c *= 1.0 + fp * 0.30 * (1.0 - e) * smoothstep(0.12, 0.35, l) * (1.0 - smoothstep(0.75, 0.95, l));
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
