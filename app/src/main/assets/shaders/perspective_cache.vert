// Phase 5 keyframe mesh vertex stage: the depth mesh of perspective_mesh.vert, but from a KEYFRAME texture (own intrinsics, own pose)
// into the CURRENT virtual camera. A vertex is usable only when its pixel is alive and confirmed (mask), and a triangle touching an
// unusable vertex or a depth step is rejected (holes stay holes). uM = keyframe camera -> virtual camera.
attribute vec2 aGrid;
uniform sampler2D uKey;     // RGB + depth code (alpha)
uniform sampler2D uMask;    // r = confirmations, g = dead
uniform vec2 uKeySize;
uniform vec4 uKs;           // keyframe intrinsics, keyframe px
uniform vec4 uKp;           // projection intrinsics, OUTPUT px (same as the live mesh: no zoom pumping)
uniform vec2 uOut;          // output size, px
uniform vec2 uStep;
uniform mat4 uM;
uniform float uZoom;        // same crop zoom as the live mesh (unset = 1)
uniform float uBias;        // metres added to the depth-test depth: earlier (better) keyframes win ties
uniform float uConf;        // mask.r needed to draw
varying vec2 vUv;
varying float vValid;
varying float vZ;

float lbfDepth(float a) {
  float c = floor(a * 255.0 + 0.5);
  if (c < 0.5 || c > 254.5) return -1.0;
  float inv = 0.125 + (c - 1.0) / 253.0 * (4.0 - 0.125);
  return 1.0 / inv;
}
vec2 snap(vec2 uv) { return floor(clamp(uv * uKeySize, vec2(0.0), uKeySize - 1.0)) + 0.5; }
float depthAt(vec2 uv) {
  vec2 t = snap(uv) / uKeySize;
  vec4 m = texture2D(uMask, t);
  if (m.g > 0.5 || m.r < uConf) return -1.0;
  return lbfDepth(texture2D(uKey, t).a);
}

void main() {
  vec2 p = snap(aGrid);
  vec2 uv = p / uKeySize;
  float z = depthAt(aGrid);
  float ok = z > 0.0 ? 1.0 : 0.0;
  for (int j = -1; j <= 1; j++) {
    for (int i = -1; i <= 1; i++) {
      if (i == 0 && j == 0) continue;
      float zq = depthAt(aGrid + vec2(float(i), float(j)) * uStep);
      if (z > 0.0 && zq > 0.0 && abs(z - zq) > max(max(0.08, 0.08 * min(z, zq)), 0.023 * max(z, zq) * max(z, zq))) ok = 0.0;
    }
  }
  float zz = z > 0.0 ? z : 1.0;
  vec3 pc = vec3((p.x - uKs.z) * zz / uKs.x, (p.y - uKs.w) * zz / uKs.y, -zz);
  vec3 pv = (uM * vec4(pc, 1.0)).xyz;
  float zv = -pv.z;
  if (zv < 0.1) { ok = 0.0; zv = 1.0; pv = vec3(0.0, 0.0, -1.0); }
  float zm = max(uZoom, 1.0);
  vec2 q = vec2(uKp.x * zm * pv.x / zv + uKp.z, uKp.y * zm * pv.y / zv + uKp.w) / uOut * 2.0 - 1.0;
  float zd = clamp((zv + uBias - 0.1) / 9.9 * 2.0 - 1.0, -1.0, 1.0);
  gl_Position = vec4(q * zv, zd * zv, zv);
  vUv = uv;
  vValid = ok;
  vZ = zv;
}
