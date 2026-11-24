"""Plan §4 acceptance on the host build of the exact app DSP config. Writes results.json + prints a table."""
import json, subprocess, sys, numpy as np
from scipy.signal import stft
SR = 48000
def run(x, ratio, tag):
    x.astype(np.float32).tofile(f"in_{tag}.f32")
    r = subprocess.run(["./harness.exe", f"in_{tag}.f32", f"out_{tag}.f32", str(ratio)], capture_output=True, text=True, check=True)
    meta = json.loads(r.stdout); y = np.fromfile(f"out_{tag}.f32", np.float32)
    meta["rt_load"] = meta["dsp_s"] / (len(x) / SR); return y, meta
def peak(y, n=32768):
    seg = y[-n:] * np.hanning(n); m = np.abs(np.fft.rfft(seg)); k = int(np.argmax(m[1:-1])) + 1
    a, b, c = m[k-1], m[k], m[k+1]; return (k + 0.5*(a-c)/(a-2*b+c)) * SR / n
res = {"tones": [], "alias": [], "sweep": {}, "latency": {}}
t = np.arange(int(SR*3)) / SR; tone = 0.3*np.sin(2*np.pi*100*t)
ok_all = True
for q in range(13):
    oc = 3 + q*0.25; ratio = 2**oc
    y, meta = run(tone, ratio, f"t{q}"); got = peak(y); want = 100*ratio; err = (got-want)/want*100
    ok = abs(err) <= 2; ok_all &= ok
    res["tones"].append(dict(octaves=oc, want=float(want), got=round(float(got),2), err_pct=round(float(err),3), ok=bool(ok), rt_load=round(meta["rt_load"],4)))
# alias: inputs whose transposed frequency is above Nyquist must vanish (not fold into audible band)
for oc, fin in [(3, 3500), (4, 2000), (5, 1000), (6, 500)]:
    x = 0.3*np.sin(2*np.pi*fin*t); y, _ = run(x, 2**oc, f"a{oc}")
    rel = 10*np.log10(np.mean(y[SR:]**2)/np.mean(x[SR:]**2) + 1e-20); ok = rel < -30; ok_all &= ok
    res["alias"].append(dict(octaves=oc, input_hz=fin, would_be_hz=fin*2**oc, out_rel_db=round(float(rel),1), ok=bool(ok)))
# swept tone 30 Hz -> 3 kHz (log) at +4 oct: in valid region peak must track 16x input; above cutoff, no strong peaks
dur = 6; ts = np.arange(SR*dur)/SR; f0, f1 = 30, 3000
ph = 2*np.pi*f0*dur/np.log(f1/f0)*(np.exp(ts/dur*np.log(f1/f0))-1); sw = 0.3*np.sin(ph)
y, _ = run(sw, 16, "sw"); lat = 0
f, tt, Z = stft(y, SR, nperseg=4096, noverlap=3072); M = np.abs(Z)
track_err, alias_db = [], []
for j, tj in enumerate(tt):
    te = tj - 3072/SR - 2048/SR  # remove DSP latency and half the 4096 analysis window
    fi = f0*np.exp(te/dur*np.log(f1/f0))
    col = M[:, j]
    if tj < 0.3 or tj > dur-0.3: continue
    if fi*16 < 20000: track_err.append(abs(f[np.argmax(col)] - fi*16)/(fi*16)*100)
    elif fi*16 > 26000: alias_db.append((20*np.log10(col.max()/ (M.max()) + 1e-12), float(f[np.argmax(col)]), float(fi)))
res["sweep"] = dict(track_median_err_pct=round(float(np.median(track_err)),2), track_p90_err_pct=round(float(np.percentile(track_err,90)),2),
                    above_nyquist_max_rel_db=round(max(a[0] for a in alias_db),1) if alias_db else None, worst=max(alias_db) if alias_db else None)
# Pass = no significant alias in the sweep. Pitch accuracy is judged by the fixed tones (sweep tracking is
# limited by 11.7 Hz STFT bins + latency alignment, so it is reported for information only).
ok_all &= (res["sweep"]["above_nyquist_max_rel_db"] or -99) < -30
# latency: ratio 1, noise -> best lag over 0..8000 samples vs reported (dry-path compensation uses reported)
rng = np.random.default_rng(1); nz = (0.2*rng.standard_normal(SR*3)).astype(np.float32)
y, meta = run(nz, 1.0, "lat"); a = nz[SR:2*SR]
lag = int(np.argmax([np.dot(y[SR+L:2*SR+L], a) for L in range(8000)]))
res["latency"] = dict(reported_samples=meta["latency"], reported_ms=round(meta["latency"]/SR*1000,1), measured_samples=lag, measured_ms=round(lag/SR*1000,1))
ok_all &= abs(lag - meta["latency"]) <= 2 and meta["latency"]/SR <= 0.080  # anti-alias LPF adds ~1 sample
res["pass"] = bool(ok_all)
json.dump(res, open("results.json","w"), indent=1, default=float)
for r in res["tones"]: print(f"+{r['octaves']:.2f} oct  want {r['want']:7.1f}  got {r['got']:8.2f}  err {r['err_pct']:+.3f}%  {'OK' if r['ok'] else 'FAIL'}  load {r['rt_load']*100:.1f}%")
for r in res["alias"]: print(f"alias +{r['octaves']} oct  {r['input_hz']} Hz -> {r['would_be_hz']} Hz  out {r['out_rel_db']} dB  {'OK' if r['ok'] else 'FAIL'}")
print("sweep", res["sweep"]); print("latency", res["latency"]); print("PASS" if ok_all else "FAIL")
