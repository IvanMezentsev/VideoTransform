# VideoTransform

Kotlin / Compose research application, minSdk 28.
Namespace/applicationId: com.example.videotransform.
Research packages in com.example.app are logical boundaries within :app.

- data: cancellable MJPEG and local video readers, VideoSourceRepository.
- model: frame IDs, microsecond timestamps, optional ground truth homography.
- processing: OpenCV initialization, affine/perspective and four interpolation modes.
- evaluation: quality and system resource metric contracts.
- ui: Compose shell with S1–S6 selection. Reception is ready for wiring into a ViewModel;
  the existing screen does not start streaming automatically.

## Data reception

Create one VideoSourceRepository(applicationContext) and collect from a lifecycle-owned
coroutine. The default source is http://10.0.2.2:5050/video_feed/S2.

```kotlin
val repository = VideoSourceRepository(applicationContext)
// In a lifecycle-owned coroutine:
repository.collectFrames { frame ->
    // Runs on IO. BGR pixels and metadata are borrowed until this callback returns.
    // Await processing here. Clone frame.pixels if retaining it beyond this callback.
}
// From scenario/source controls while collection is active:
repository.selectScenario(ExperimentScenario.S3)
repository.select(VideoSource.Asset("s1_video.mp4"))
repository.select(VideoSource.LocalFile(File(filesDir, "s2_video.mp4").absolutePath))
repository.stop()
```

select() cancels and joins the old reader before starting the next. Selecting the same
source retries it. Exactly one collector is supported; stop() releases the current
reader but leaves collection waiting for another selection. Cancel its job to dispose.
Observe repository.status for Reading, Completed and Failed states.
EOF does not automatically loop or reconnect. Source errors allow another selection;
callback errors propagate to the collector.

All network IO, JPEG decoding, local extraction and callbacks run on Dispatchers.IO.
No raw Mat queue is used: callbacks apply backpressure, and readers release frames in
finally/use blocks. Cancelled network reads cancel the OkHttp Call and close its response.
The 30-second read timeout detects a stalled server. A blocked native local extraction
cannot be interrupted mid-call; cancellation is checked before delivering its result.

MJPEG parsing uses the boundary advertised in Content-Type, image/jpeg part headers,
optional Content-Length, and a bounded delimiter scanner for Python streams without
lengths. Frames are limited to 16 MiB, lines to 8 KiB and headers to 16 KiB.
Malformed/truncated parts are reported rather than silently discarded.
Network timestamps are monotonic arrival times relative to opening the stream,
not server capture timestamps. IDs restart at zero for each source session.

Put MP4s in app/src/main/assets/s1_video.mp4, etc., or supply app-readable absolute
paths. No sample videos are bundled. Assets are copied cancellably to a unique cache
file, including compressed assets; the file is deleted after the reader closes.
MediaMetadataRetriever enumerates frames by index when frame-count metadata exists
(API 28+). Those timestamps are estimated from duration/count and are not exact
variable-frame-rate presentation timestamps. Otherwise it samples by time using
capture FPS or 30 FPS; nearby frames may repeat. For exact VFR timing use MediaExtractor
and MediaCodec in a later implementation. realtime defaults to true, pacing to the
estimated timeline; false decodes as quickly as backpressure permits.
Supported formats depend on device codecs; undecodable frames fail explicitly.

Cleartext HTTP is allowed only for emulator host 10.0.2.2 through
res/xml/network_security_config.xml. A physical device needs its own reachable host
and corresponding configuration.

## Processing and ownership

Application initializes OpenCVLoader.initDebug() before the activity starts.
Readers check readiness before allocating Mats. Network/local output uses CV_8UC3 BGR.
Frames returned by readers are borrowed; processor output Mats are owned by callers
and must be released. GroundTruth.homography maps source pixels to reference pixels.

## Adaptive selection and geometric processing

AdaptiveSelector accepts SelectionSettings and normalized SelectionInputs:
robotSpeed, frameChange and systemLoad in [0,1]. These must come from measured
telemetry/metrics; the selector does not sample hardware or estimate optical motion.
Manual mode honors the chosen transform and interpolation.
Automatic mode uses max(speed, frameChange) for motion and max(load, motion*0.8)
for pressure. Perspective enters at motion >= 0.60 and remains until motion < 0.45.
Interpolation: pressure >= 0.90 Nearest, >= 0.70 Bilinear, >= 0.40 Bicubic, else Lanczos4.
Recovery has 0.05 hysteresis. These are initial research heuristics, not calibrated
optimal thresholds. Required perspective is preserved under load.
Only caller-supplied candidate matrices can be selected; unavailable manual or
required perspective matrices fail explicitly. If only one valid geometry is supplied,
automatic selection uses it.

AdaptiveProcessingPipeline serializes frames, stores settings in StateFlow, and retains
the last successful decision for hysteresis. Call reset() when changing source sessions.
Configuration changes apply on the next frame and reset decision history.
The screen's automatic/manual controls configure the activity's pipeline instance.
Reception and live preview are still separate; automatic inputs are not fabricated.

GeometricProcessor accepts caller-owned 2x3 affine or 3x3 perspective matrices
(CV_32F/CV_64F) and an output size. All native validation and warping runs on
Dispatchers.IO. It checks dimensions, finite coefficients, image depth and nonsingular
matrices. Output pixels outside the source are filled with zero. Native exceptions
and coroutine cancellation propagate; undelivered output is released, including
cancellation while returning from IO. Native warp calls cannot be interrupted mid-call.

Example inside repository.collectFrames, with matrices held alive by the caller:

```kotlin
pipeline.process(
    source = frame.pixels,
    affineMatrix = affine,
    homography = homography,
    outputSize = frame.pixels.size(),
    inputs = measuredInputs
).use { result ->
    // result.pixels is borrowed here; result.decision records the selected method.
    // Await downstream use here or clone pixels before retaining them.
}
```

ProcessedFrame owns its output and closes it. Neither pipeline nor processor releases
the input frame or caller's candidate matrices.

Define S1–S6 datasets separately. Metric algorithms and live resource sampling remain
extension points. Define alignment, color space, intensity range, SSIM window and
sampling intervals before implementing evaluation.

## Validation

Run .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest.
Unit tests cover multipart parsing, size limits, truncation, switching cancellation,
stop and recovery after source failure.
On an emulator, start the Python server on port 5050 and collect S2, then switch
to a bundled asset. Server and MP4 fixtures are required for this runtime check.
