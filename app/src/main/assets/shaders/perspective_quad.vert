attribute vec2 aPos;
varying vec2 v;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); v = aPos * 0.5 + 0.5; }
