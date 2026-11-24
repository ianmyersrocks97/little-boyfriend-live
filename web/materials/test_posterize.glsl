varying vec2 vUv;
uniform sampler2D uSrc;
void main() {
  vec3 c = texture2D(uSrc, vUv).rgb;
  gl_FragColor = vec4(floor(c * 4.0 + 0.5) / 4.0, 1.0);
}
