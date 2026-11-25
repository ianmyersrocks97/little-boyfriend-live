// Phase 5 composite: write cache-filled pixels over the live result; everything else is left untouched (discard).
// uDebug: 0 normal, 1 validity (green), 2 coverage view (cache = blue tint; live green / holes red come from the fill pass).
precision mediump float;
uniform sampler2D uCache;
uniform float uDebug;
varying vec2 v;
void main() {
  vec4 c = texture2D(uCache, v);
  if (c.a < 0.002) discard;
  if (uDebug > 0.5) c.rgb = uDebug < 1.5 ? vec3(0.1, 0.8, 0.2) : mix(c.rgb, vec3(0.1, 0.4, 0.95), 0.5);
  gl_FragColor = c;
}
