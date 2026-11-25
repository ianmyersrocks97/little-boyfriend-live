# 0.11.0 emulator check (2026-11-24, round 2 library w/materials-lab @ 93218dd)

APK 0.11.0 debug, 138/138 JVM tests. Emulator MYR5_Pixel_API35, -gpu host, virtualscene camera, pink dollhouse.
Each look set via the app's saved prefs (materialId) + relaunch, 20 s, counters from logcat tag LBF (matcount.txt):

| look | material runs/s = poses/s | output/s | shader disabled |
|---|---|---|---|
| stained_glass | 3.9 | 5.5 | no |
| cross_stitch | 2.9 | 4.3 | no |
| knit | 3.0 | 3.8 | no |
| toy_bricks | 3.1 | 4.8 | no |
| wax_crayon | 1.8 | 2.1 | no |
| clay | 2.1 | 2.6 | no |
| felt | 2.9 | 3.7 | no |
| printed_comic | 2.8 | 3.6 | no |
| gouache | 3.2 | 5.0 | no |
| crosshatch_ink | 2.9 | 3.9 | no |
| watercolor | 2.8 | 3.5 | no |
| control: original | 0 (bypass), poses 2.1 | 3.2 | n/a |
| control: anime_cel | 2.6 | 3.9 | no |

Proves: every new/promoted look compiles and runs on Android GLES, material work equals accepted poses (never per output frame), Original stays an exact bypass.
Does NOT prove speed: the host was loaded (another lane's video render + low commit memory), Original itself only reached 2.1 poses/s vs 8.0 earlier today.
Not captured: screenshots (screen capture and taps returned black / did not land on this emulator boot; earlier boot worked). Visual evidence = harness sheets in w/materials-lab docs/material_worlds/contact/.
Candidates (kuwahara_oil, mosaic_tiles, linocut) are now hidden in the debuggable public build unless launched with `--ez lab true`.
