// Phase 5 probe union: validity of live OR cache at candidate-probe resolution (alpha > 0 = valid).
precision mediump float;
uniform sampler2D uA;
uniform sampler2D uB;
varying vec2 v;
void main() { gl_FragColor = vec4(0.0, 0.0, 0.0, max(texture2D(uA, v).a, texture2D(uB, v).a)); }
