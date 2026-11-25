// Phase 5 agreement pass (twin of Agreement.classify in PerspectiveCache.kt: keep the constants in sync).
// For every keyframe pixel: reproject its surface point into the CURRENT camera and compare with the current depth there.
//   |d| <= max(0.05 m, 5% z, 1.5 code steps)  -> agree: confirmation +1 (mask.r, 85/255 per step)
//   current FARTHER than the keyframe surface -> the current view sees through it: the surface is gone -> dead (mask.g = 1)
//   current NEARER -> the keyframe point is only occluded (static occlusion, exactly what a disocclusion fill needs): keep, no evidence
//   outside the view / invalid current depth -> keep.
// Output: r = confirmations, g = dead, b = compared this pass, a = free-space violation this pass (b/a feed the stats reduction only).
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uKey;      // keyframe: RGB + depth code
uniform sampler2D uMaskIn;
uniform sampler2D uCur;      // current held frame: depth code in alpha
uniform vec2 uKeySize;
uniform vec2 uCurSize;
uniform vec4 uKs;            // keyframe intrinsics, keyframe px
uniform vec4 uKc;            // current intrinsics, current px
uniform mat4 uKeyToCur;
uniform float uReject;       // 1 = apply free-space invalidation (0 only for the harness control run)
uniform float uInc;          // confirmation increment (85/255)
varying vec2 v;

float lbfDepth(float a) {
  float c = floor(a * 255.0 + 0.5);
  if (c < 0.5 || c > 254.5) return -1.0;
  float inv = 0.125 + (c - 1.0) / 253.0 * (4.0 - 0.125);
  return 1.0 / inv;
}

void main() {
  vec4 m = texture2D(uMaskIn, v);
  vec4 keep = vec4(m.r, m.g, 0.0, 0.0);
  vec2 p = floor(clamp(v * uKeySize, vec2(0.0), uKeySize - 1.0)) + 0.5;
  float z = lbfDepth(texture2D(uKey, p / uKeySize).a);
  if (z < 0.0 || m.g > 0.5) { gl_FragColor = keep; return; }
  vec3 pc = vec3((p.x - uKs.z) * z / uKs.x, (p.y - uKs.w) * z / uKs.y, -z);
  vec3 q = (uKeyToCur * vec4(pc, 1.0)).xyz;
  float zc = -q.z;
  if (zc < 0.1) { gl_FragColor = keep; return; }
  vec2 pix = vec2(uKc.x * q.x / zc + uKc.z, uKc.y * q.y / zc + uKc.w);
  if (pix.x < 0.0 || pix.y < 0.0 || pix.x >= uCurSize.x || pix.y >= uCurSize.y) { gl_FragColor = keep; return; }
  float zn = lbfDepth(texture2D(uCur, (floor(pix) + 0.5) / uCurSize).a);
  if (zn < 0.0) { gl_FragColor = keep; return; }
  float tol = max(max(0.05, 0.05 * zc), 0.023 * zc * zc);
  float d = zn - zc;
  if (d > tol) { gl_FragColor = vec4(m.r, uReject > 0.5 ? 1.0 : m.g, 1.0, 1.0); return; }
  if (d < -tol) { gl_FragColor = keep; return; }
  gl_FragColor = vec4(min(1.0, m.r + uInc), m.g, 1.0, 0.0);
}
