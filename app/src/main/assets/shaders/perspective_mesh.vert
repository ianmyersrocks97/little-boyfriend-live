// Depth mesh vertex stage. Depth = 8-bit inverse-depth code in the ALPHA of uSrc (DepthCodec). GLSL ES 1.00, vertex texture fetch.
attribute vec2 aGrid;      // grid coord 0..1 (t = 0 bottom, like GL texture coords)
uniform sampler2D uSrc;
uniform vec2 uSize;        // source texture size, px
uniform vec4 uK;           // fx, fy, cx, cy in source pixels (bottom-left origin)
uniform vec2 uStep;        // one grid step in uv
uniform mat4 uM;           // source camera -> virtual camera (OpenGL camera space, column-major)
uniform float uZoom;       // >= 1: centre crop of the virtual view (hides the frame-edge strip a lifted view can never fill); unset = 1
varying vec2 vUv;
varying float vValid;
varying float vZ;

float lbfDepth(float a) {
  float c = floor(a * 255.0 + 0.5);
  if (c < 0.5 || c > 254.5) return -1.0;
  float inv = 0.125 + (c - 1.0) / 253.0 * (4.0 - 0.125);
  return 1.0 / inv;
}

// texel centre of the pixel under uv: exact code, never a bilinear blend of two codes
vec2 snap(vec2 uv) { return floor(clamp(uv * uSize, vec2(0.0), uSize - 1.0)) + 0.5; }
float depthAt(vec2 uv) { return lbfDepth(texture2D(uSrc, snap(uv) / uSize).a); }

void main() {
  vec2 p = snap(aGrid);                 // source pixel centre of this vertex
  vec2 uv = p / uSize;
  float z = lbfDepth(texture2D(uSrc, uv).a);
  float ok = z > 0.0 ? 1.0 : 0.0;
  // any of the 8 grid neighbours (covers either triangle diagonal) with a depth step > max(0.08 m, 8% of the nearer depth, 1.5 code steps)
  for (int j = -1; j <= 1; j++) {
    for (int i = -1; i <= 1; i++) {
      if (i == 0 && j == 0) continue;
      float zn = depthAt(aGrid + vec2(float(i), float(j)) * uStep);
      // + 1.5 code steps of the 8-bit inverse depth (step ~= 0.0153 z^2) so quantisation terraces past ~4 m are not edges
      if (z > 0.0 && zn > 0.0 && abs(z - zn) > max(max(0.08, 0.08 * min(z, zn)), 0.023 * max(z, zn) * max(z, zn))) ok = 0.0;
    }
  }
  float zz = z > 0.0 ? z : 1.0;
  vec3 pc = vec3((p.x - uK.z) * zz / uK.x, (p.y - uK.w) * zz / uK.y, -zz);   // X=(u-cx)z/fx, Y=(v-cy)z/fy, camera point (X,Y,-z)
  vec3 pv = (uM * vec4(pc, 1.0)).xyz;
  float zv = -pv.z;
  if (zv < 0.1) { ok = 0.0; zv = 1.0; pv = vec3(0.0, 0.0, -1.0); }
  float zm = max(uZoom, 1.0);
  vec2 q = vec2(uK.x * zm * pv.x / zv + uK.z, uK.y * zm * pv.y / zv + uK.w) / uSize * 2.0 - 1.0;   // SAME intrinsics, only the crop zoom (1.0 at lift 0)
  float zn = clamp((zv - 0.1) / 9.9 * 2.0 - 1.0, -1.0, 1.0);
  gl_Position = vec4(q * zv, zn * zv, zv);   // w = zv: perspective-correct varyings, linear depth for the depth test
  vUv = uv;
  vValid = ok;
  vZ = zv;
}
