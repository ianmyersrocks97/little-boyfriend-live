// Depth mesh fragment: colour from the source at the vertex source UV, alpha = DepthCodec code of the virtual-camera depth.
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uSrc;
varying vec2 vUv;
varying float vValid;
varying float vZ;

// DepthCodec.encode twin (0 = invalid)
float lbfEncode(float z) {
  if (z < 0.25 || z > 8.0) return 0.0;
  float t = (1.0 / z - 0.125) / (4.0 - 0.125);
  return clamp(1.0 + floor(t * 253.0 + 0.5), 1.0, 254.0) / 255.0;
}

void main() {
  if (vValid < 0.999) discard;     // any triangle touching an invalid vertex or depth edge is rejected: holes stay holes
  gl_FragColor = vec4(texture2D(uSrc, vUv).rgb, lbfEncode(vZ));
}
