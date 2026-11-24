// Host harness: runs the app's exact native DSP (app/src/main/cpp/minivoice_core.h) on a float32 file.
// usage: harness in.f32 out.f32 ratio [block] [chunk]   -> JSON {latency, dsp_s}
#include <cstdio>
#include <cstdlib>
#include <vector>
#include <chrono>
#include "minivoice_core.h"
int main(int argc, char** argv) {
  if (argc < 4) return 2;
  FILE* f = fopen(argv[1], "rb"); fseek(f, 0, SEEK_END); long n = ftell(f) / 4; fseek(f, 0, SEEK_SET);
  std::vector<float> in(n), out(n); fread(in.data(), 4, n, f); fclose(f);
  float ratio = (float) atof(argv[3]); int block = argc > 4 ? atoi(argv[4]) : 3072; int chunk = argc > 5 ? atoi(argv[5]) : 1024;
  minivoice::MiniVoice v; v.configure(48000, block, block / 4, chunk); v.setRatio(ratio);
  auto t0 = std::chrono::steady_clock::now();
  for (long i = 0; i + chunk <= n; i += chunk) v.process(&in[i], &out[i], chunk);
  double dt = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
  f = fopen(argv[2], "wb"); fwrite(out.data(), 4, n, f); fclose(f);
  printf("{\"latency\": %d, \"dsp_s\": %f}\n", v.latency(), dt);
}
