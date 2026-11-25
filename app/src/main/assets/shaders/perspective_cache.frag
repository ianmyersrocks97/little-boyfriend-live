// Phase 5 keyframe mesh fragment: colour from the keyframe, alpha = DepthCodec code of the virtual-camera depth.
// With uUseLive the fragment is dropped wherever the live result (fill pass output) already has a valid pixel: the cache only
// fills pixels the live mesh could not, and never draws over, in front of or through a live surface.
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uKey;
uniform sampler2D uLive;
uniform vec2 uOut;
uniform float uUseLive;
varying vec2 vUv;
varying float vValid;
varying float vZ;

float lbfEncode(float z) {
  if (z < 0.25 || z > 8.0) return 0.0;
  float t = (1.0 / z - 0.125) / (4.0 - 0.125);
  return clamp(1.0 + floor(t * 253.0 + 0.5), 1.0, 254.0) / 255.0;
}

void main() {
  if (vValid < 0.999) discard;
  if (uUseLive > 0.5 && texture2D(uLive, gl_FragCoord.xy / uOut).a > 0.002) discard;
  gl_FragColor = vec4(texture2D(uKey, vUv).rgb, lbfEncode(vZ));
}
