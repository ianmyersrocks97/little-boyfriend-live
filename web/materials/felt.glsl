#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;   // screen-space tile/grid coordinates need fp32 (mediump = fp16 on most phones)
#endif
// Wool Felt: 6 soft tonal bands (chroma kept), edge-selective fuzz (3 taps displaced by the fibre atlas),
// fibre tone modulation + soft fibre shadow at two scales; fibre strength drops on fine detail (eyes, teeth). No ink.
uniform sampler2D uPass1;
uniform sampler2D uTex0;   // felt_fiber
uniform vec2 uSize;
uniform float uRef;
varying vec2 vUv;
void main() {
  vec2 ru = uRef / uSize;
  vec2 fp = vUv * uSize / (512.0 * uRef * 1.5);
  float e = smoothstep(0.10, 0.36, length(sobelLuma(uPass1, vUv, ru * 1.5)));
  float fine = smoothstep(0.35, 0.8, length(sobelLuma(uPass1, vUv, ru * 0.8)));
  // fuzz: displace by the (static) fibre texture, only near boundaries
  vec2 n1 = vec2(texture2D(uTex0, fp).r, texture2D(uTex0, fp + vec2(0.37, 0.71)).r) - 0.5;
  vec2 n2 = vec2(texture2D(uTex0, fp * 1.7 + 0.2).r, texture2D(uTex0, fp * 1.7 + vec2(0.55, 0.13)).r) - 0.5;
  float amp = 5.0 * (0.25 + e);
  vec3 b = (texture2D(uPass1, vUv).rgb + texture2D(uPass1, vUv + n1 * ru * amp * 2.2).rgb + texture2D(uPass1, vUv + n2 * ru * amp * 2.2).rgb) / 3.0;
  float l = luma(b);
  float lq = mix(l, softQuant(l, 5.0, 0.28), 0.9);
  vec3 c = saturate3(relight(b, lq * 0.92 + 0.06), 0.92);
  float f1 = texture2D(uTex0, fp, 1.0).r - 0.5;
  float f2 = texture2D(uTex0, fp * 2.3 + vec2(0.31, 0.62), 1.0).r - 0.5;
  float f = f1 * 0.7 + f2 * 0.5;
  float amt = 0.30 * (1.0 - 0.7 * fine);
  c *= 1.0 + f * amt + min(f, 0.0) * 0.12;
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
