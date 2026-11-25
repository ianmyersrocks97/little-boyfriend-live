// Phase 5 keyframe capture: downscale the held frame (RGB + depth code in alpha) into a small keyframe texture.
// RGB = one linear tap; the depth code is point-sampled at the source texel centre (never a blend of two codes).
precision mediump float;
uniform sampler2D uSrc;
uniform vec2 uSize;      // source size, px
varying vec2 v;
void main() {
  vec2 c = (floor(clamp(v * uSize, vec2(0.0), uSize - 1.0)) + 0.5) / uSize;
  gl_FragColor = vec4(texture2D(uSrc, v).rgb, texture2D(uSrc, c).a);
}
