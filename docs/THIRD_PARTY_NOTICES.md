# Third-party notices
- **RootEncoder** 2.8.1 (com.github.pedroSG94.RootEncoder:library) — Copyright pedroSG94 — Apache License 2.0 — https://github.com/pedroSG94/RootEncoder
  Transitive: Kotlin stdlib/coroutines, Ktor network, AndroidX annotation (all Apache-2.0).

Full Apache-2.0 text: https://www.apache.org/licenses/LICENSE-2.0.txt
- **Signalsmith Stretch** 1.4.0 (a670068d9aeb64913331d5cc29337b19a457a7df) — Copyright Signalsmith Audio — MIT — app/src/main/cpp/third_party/signalsmith-stretch/LICENSE.txt
- **Signalsmith Linear** 0.6.4 (de55e6a50ffcf6f8f43f649692d94691c7025151) — Copyright 2025 Signalsmith Audio — MIT — app/src/main/cpp/third_party/signalsmith-linear/LICENSE.txt
- **ONNX Runtime Android** 1.28.0 (com.microsoft.onnxruntime:onnxruntime-android) — Copyright Microsoft Corporation — MIT — https://github.com/microsoft/onnxruntime (Maven Central; pinned in app/build.gradle.kts)
- **MI-GAN 512 Places2 ONNX pipeline** (`migan_pipeline_v2.onnx`, 28,079,181 bytes) — Copyright 2024 Picsart AI Research (PAIR) — MIT (code LICENSE and LICENSE-WEIGHTS are both MIT) — "MI-GAN: A Simple Baseline for Image Inpainting on Mobile Devices", ICCV 2023
  - Source: https://huggingface.co/andraniksargsyan/migan (the file the official README links; author = MI-GAN author), pinned to commit `406830d0fa60666da0071c342ad2fbc8f30c5c64`
  - URL: https://huggingface.co/andraniksargsyan/migan/resolve/406830d0fa60666da0071c342ad2fbc8f30c5c64/migan_pipeline_v2.onnx
  - SHA-256: `6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b`
  - NOT bundled in the APK: downloaded on first use into the app files dir and verified against this hash (see Models.SMALL in ModelDownloader.kt).
- **Stable Diffusion 1.5 Inpainting** (Large option, download only, nothing shipped or pinned yet) — CreativeML Open RAIL-M (use restrictions apply) — see PLAN_V3 "Spike findings". A file must be vetted and its URL/SHA-256 recorded here before `Models.LARGE` is pinned.
- **Coach XP Flight scene** (`app/src/main/assets/universe/coach/*.mjs`: level-map-scene, flight-scroll, flight-score, space-rocks, level-map-domain) — same owner (MYR5 Coach, D:/Repos/coach-app @ 16618a6) — AGPL-3.0, vendored byte-identical; hashes in `assets/universe/coach/PROVENANCE.md`.
- **Kenney Space Shooter Remastered meteors** (`assets/universe/pod/worlds/kenney-meteor-*.png`) — Kenney — CC0 (license text beside them).
