varying vec2 vUv;
uniform sampler2D uSrc;
void main(){ gl_FragColor = vec4(texture2D(uSrc, vUv).rgb, 1.0); }
