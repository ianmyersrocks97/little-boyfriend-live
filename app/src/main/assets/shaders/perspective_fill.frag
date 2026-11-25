// Tiny-hole fill (one bounded 3x3 pass) + debug view. A hole pixel is filled only when >= 5 of its 8 neighbours are valid
// (alpha code > 0); colour = neighbour mean, depth = the farthest (lowest code) neighbour. Larger holes stay alpha 0
// (invalid) but take the ORIGINAL camera pixel underneath (uSrc) so the image never shows black seams.
// uDebug: 0 normal, 1 validity mask only, 2 coverage overlay on the image.
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uSrc;
uniform vec2 uTexel;
uniform float uDebug;
varying vec2 v;
void main() {
  vec4 c = texture2D(uTex, v);
  if (c.a < 0.002) {
    vec3 sum = vec3(0.0);
    float n = 0.0;
    float lo = 1.0;
    for (int j = -1; j <= 1; j++) {
      for (int i = -1; i <= 1; i++) {
        if (i == 0 && j == 0) continue;
        vec4 s = texture2D(uTex, v + vec2(float(i), float(j)) * uTexel);
        if (s.a > 0.002) { sum += s.rgb; n += 1.0; lo = min(lo, s.a); }
      }
    }
    c = n >= 5.0 ? vec4(sum / n, lo) : vec4(texture2D(uSrc, v).rgb, 0.0);
  }
  if (uDebug > 0.5) {
    vec3 m = c.a > 0.002 ? vec3(0.1, 0.8, 0.2) : vec3(0.9, 0.1, 0.1);
    c.rgb = uDebug < 1.5 ? m : mix(c.rgb, m, 0.5);
  }
  gl_FragColor = c;
}
