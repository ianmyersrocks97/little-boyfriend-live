// Shared by the app (JNI) and tools/voice-harness, so host tests exercise the exact phone DSP.
#pragma once
#include <cmath>
#include <vector>
#include "signalsmith-stretch/signalsmith-stretch.h"

namespace minivoice {

// RBJ low-pass biquad (direct form I).
struct Biquad {
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, x1 = 0, x2 = 0, y1 = 0, y2 = 0;
    void lowpass(float fc, float sr, float q) {
        float w = 2.0f * float(M_PI) * fc / sr, c = std::cos(w), al = std::sin(w) / (2 * q), a0 = 1 + al;
        b0 = (1 - c) / 2 / a0; b1 = (1 - c) / a0; b2 = b0; a1 = -2 * c / a0; a2 = (1 - al) / a0;
    }
    inline float tick(float x) {
        float y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
        x2 = x1; x1 = x; y2 = y1; y1 = y; return y;
    }
};

// Mono, equal in/out sample counts. Anti-alias: content above ~sr/2/ratio would land above Nyquist
// after transposition, so an 8th-order Butterworth (4 biquads) at 0.42*sr/ratio removes it BEFORE the
// transposer (4th order left -21 dB residue on fast sweeps; see tools/voice-harness).
class MiniVoice {
public:
    void configure(float sampleRate, int block, int interval, int maxFrames) {
        sr = sampleRate;
        s.configure(1, block, interval);
        tmp.resize(maxFrames); out.resize(maxFrames);
        setRatio(1.0f);
    }
    void setRatio(float r) {
        s.setTransposeFactor(r);
        float fc = std::fmin(0.42f * sr / r, 0.45f * sr);
        static const float q[4] = {0.50979558f, 0.60134489f, 0.89997622f, 2.56291545f};
        for (int k = 0; k < 4; ++k) lp[k].lowpass(fc, sr, q[k]);
    }
    int latency() const { return s.inputLatency() + s.outputLatency(); }
    int capacity() const { return int(tmp.size()); }
    // in/outp may alias. n must be <= capacity().
    void process(const float *in, float *outp, int n) {
        for (int i = 0; i < n; ++i) tmp[i] = lp[3].tick(lp[2].tick(lp[1].tick(lp[0].tick(in[i]))));
        float *ins[1] = {tmp.data()};
        float *outs[1] = {out.data()};
        s.process(ins, n, outs, n);
        for (int i = 0; i < n; ++i) outp[i] = out[i];
    }
private:
    float sr = 48000;
    signalsmith::stretch::SignalsmithStretch<float> s;
    Biquad lp[4];
    std::vector<float> tmp, out;
};

} // namespace minivoice
