varying vec2 vUv;
uniform sampler2D uSrc;
uniform sampler2D uPass0;
void main(){
  vec3 c = mix(texture2D(uSrc, vUv).rgb, texture2D(uPass0, vUv).rgb, 0.5);
  gl_FragColor = vec4(floor(c * 4.0 + 0.5) / 4.0, 1.0);
}
