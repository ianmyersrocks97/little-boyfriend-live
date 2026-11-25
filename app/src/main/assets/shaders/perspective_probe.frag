// Tiny readback reducer. uMode 0: depth code (alpha) at the texel centre under the cell centre (pivot estimate).
// uMode 1: validity, alpha = 1 when >= half of a 3x3 tap pattern inside the cell has depth (alpha > 0), else 0.
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uSize;      // sampled texture size, px
uniform vec2 uCell;      // one probe cell in uv
uniform float uMode;
varying vec2 v;
float codeAt(vec2 uv) { return texture2D(uTex, (floor(clamp(uv * uSize, vec2(0.0), uSize - 1.0)) + 0.5) / uSize).a; }
void main() {
  if (uMode < 0.5) { gl_FragColor = vec4(0.0, 0.0, 0.0, codeAt(v)); return; }
  float n = 0.0;
  for (int j = -1; j <= 1; j++) {
    for (int i = -1; i <= 1; i++) {
      if (codeAt(v + vec2(float(i), float(j)) * uCell * 0.33) > 0.002) n += 1.0;
    }
  }
  gl_FragColor = vec4(0.0, 0.0, 0.0, n >= 4.5 ? 1.0 : 0.0);
}
