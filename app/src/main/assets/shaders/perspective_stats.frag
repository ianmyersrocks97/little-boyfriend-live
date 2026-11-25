// Phase 5 stats reduction: one output pixel = one 1/8 x 1/8 cell of a keyframe, 4x4 taps.
// r = confirmed share, g = compared-this-pass share, b = free-space-violation share, a = alive share (valid depth, not invalidated).
precision mediump float;
uniform sampler2D uKey;
uniform sampler2D uMask;
uniform vec2 uKeySize;
uniform float uConf;     // mask.r threshold that counts as confirmed
varying vec2 v;
void main() {
  float conf = 0.0; float cmp = 0.0; float vio = 0.0; float alive = 0.0;
  for (int j = 0; j < 4; j++) {
    for (int i = 0; i < 4; i++) {
      vec2 uv = v + (vec2(float(i), float(j)) - 1.5) * (0.25 / 8.0);
      vec2 s = (floor(clamp(uv * uKeySize, vec2(0.0), uKeySize - 1.0)) + 0.5) / uKeySize;
      float a = texture2D(uKey, s).a;
      vec4 m = texture2D(uMask, s);
      float ok = (a > 0.5 / 255.0 && a < 254.5 / 255.0 && m.g < 0.5) ? 1.0 : 0.0;
      alive += ok;
      if (m.r >= uConf) conf += ok;
      cmp += m.b; vio += m.a;
    }
  }
  gl_FragColor = vec4(conf, cmp, vio, alive) / 16.0;
}
