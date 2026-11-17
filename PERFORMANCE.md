# Performance review — 2026-11-17

Device: Motorola moto e(6) plus, Android 9.
Build: debug, bundled S2, native OpenCV. Results are observations, not timing assertions.

## Measurements after changes

LocalFrameSourceTest decoded 24 frames with realtime pacing disabled:
- Sequential MediaCodec + reusable YUV/BGR workspace: 1656.89 ms,
  including asset copy, extractor/codec setup and callback assertions.
- Former MediaMetadataRetriever getFrameAtIndex + Bitmap-to-Mat/BGR path:
  3906.39 ms, decode/conversion only (asset copy and setup excluded).

DashboardPerformanceTest used manual affine Bilinear, unchanged full frame resolution,
40 S2 frames per mode, realtime source pacing. Stage means exclude the first 10 frames:
| Mode | Last rolling FPS | Callback ms | Warp ms | Reference/evaluation/log ms | Preview ms |
|---|---:|---:|---:|---:|---:|
| Comparison OFF | 21 | 28.94 | 12.63 | 5.35 | 2.53 |
| Comparison ON | 6 | 148.13 | 12.15 | 122.37 | 2.28 |
| Repeat: OFF | 18 | 39.96 | 17.35 | 9.69 | 3.21 |
| Repeat: ON | 7 | 157.52 | 12.46 | 131.31 | 2.26 |

In the repeat run, 24-frame decoding took 894.42 ms through MediaCodec (including
asset copy/setup) versus 3958.50 ms decode/conversion-only through the retriever.
The final build and all 18 device tests passed again after explicit recorder cleanup
was added. Variation across runs is expected; these are short device observations.

Callback time excludes decoding and source waits. Stage sums exclude thumbnail,
selection, matrix validation, dispatch and other callback overhead.
These tests include Bitmap creation but recycle the result without attaching a renderer;
they do not establish sustained interactive UI FPS, network throughput or thermal behavior.
No before-change whole-dashboard benchmark was captured. Do not present 21 FPS as an
exact speedup from the user's reported 3–4 FPS under unknown original settings.

The quality/reference stage dominates the measured quality-enabled path. It includes
a second full-size Lanczos4 warp plus exact full-resolution metrics. Comparison remains
available but defaults OFF; unavailable quality fields stay empty rather than stale.
A separate adaptive-quality switch allows Bicubic/Lanczos4; manual choices remain intact.

## Implementation

- Sequential MediaExtractor/MediaCodec replaces per-frame random-access seeking and
  Bitmap intermediates. Uses actual PTS, bounded decoder waits and explicit cleanup.
- Crop/stride-aware YUV conversion reuses byte storage and native Mats.
- Processing supports supplied output buffers; dashboard owns/reuses output, reference,
  geometry, thumbnail and preview scratch storage, releasing them at session end.
- Metrics reuse mutex-protected buffers and mean/stddev/dot reductions. Mathematical
  definitions, grayscale conversion, CV_64F precision and full resolution are preserved.
- MJPEG without Content-Length scans Okio buffer chunks rather than Kotlin byte loops.
  Frame size and malformed/truncated stream checks remain enforced.
- Dashboard CSV keeps a buffered writer. Snapshot and normal/cancelled shutdown flush
  every row; periodic flushing occurs at least once per second while frames arrive.
  Abrupt process death may lose the last buffered rows.
- PSS is sampled once per second instead of per frame.
- Automatic interpolation defaults to a Bilinear cap and uses smoothed callback-time
  pressure against a 33.33 ms target, alongside normalized process CPU and motion.
- Heavy work stays on Dispatchers.IO. Main observes ready frame/telemetry StateFlow.
- Published Bitmap instances remain immutable. Reusing a Bitmap still read by Compose
  would introduce render races; only unpublished bitmaps may be recycled immediately.

Creating/releasing Mats is allocation churn, not itself proof of a leak. Java imdecode
necessarily returns an owned Mat per JPEG in the current API; that Mat is released.
Normalized process CPU is averaged across cores and can be low while a sequential
stage is saturated. No heap profile or GC-pause attribution was captured in this review.

## Verification

Gradle tasks: :app:assembleDebug, :app:testDebugUnitTest, :app:connectedDebugAndroidTest.
Instrumented run: 18 tests, 0 failed, 0 ignored on moto e(6) plus.
Checks include decoder restart/PTS/background execution, stable borrowed output storage,
OpenCV geometry/quality formulas, session export and actual demo playback in Compose.

Re-run device observations:
.\\gradlew.bat :app:connectedDebugAndroidTest --max-workers=1 '-Pkotlin.compiler.execution.strategy=in-process' --console=plain

Logcat tag: VideoTransformBenchmark.
