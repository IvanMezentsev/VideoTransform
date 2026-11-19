# VideoTransform

Kotlin / Compose research application, minSdk 28.
Namespace/applicationId: com.example.videotransform.
Research packages in com.example.app are logical boundaries within :app.

- data: cancellable MJPEG and local video readers, VideoSourceRepository.
- model: frame IDs, microsecond timestamps, optional ground truth homography.
- processing: OpenCV initialization, affine/perspective and four interpolation modes.
- evaluation: grayscale quality metrics, process resource monitoring and per-frame CSV logging.
- ui: Compose dashboard, lifecycle-owned ViewModel and complete reception/processing/evaluation sessions.

## Data reception

Create one VideoSourceRepository(applicationContext) and collect from a lifecycle-owned
coroutine. The default network source is http://192.168.0.104:5050/video_feed/S2.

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
paths. Six scenario demo videos are bundled in assets. Assets are copied cancellably to a unique cache
file, including compressed assets; the file is deleted after the reader closes.
MediaExtractor/MediaCodec decode sequentially, with actual output presentation timestamps.
No per-frame seeking or Bitmap intermediate is used. Flexible YUV420 output is copied
with row/pixel strides and crop offsets into reusable NV21 storage, then converted to
a reusable BGR Mat. Video rotation metadata is applied. Even YUV420 crop coordinates
and dimensions are required. Codec, Image, output buffers and Mats are released on
EOF, source changes and callback failures. realtime=true paces to the first decoded
PTS; false processes every frame as quickly as backpressure allows. Frames are never
silently skipped. Unsupported codecs/output layouts fail explicitly in the dashboard.

Cleartext HTTP is allowed for 10.0.2.2, 127.0.0.1 and 192.168.0.104 through
res/xml/network_security_config.xml. Network access depends on a reachable host.
MJPEG delimiter matching scans buffered Okio chunks, including split delimiters;
encoded JPEG Mat storage is reused. Java imdecode still returns an owned output Mat
per JPEG, which is explicitly released after its callback.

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
Recovery has 0.05 hysteresis. automaticMaxInterpolation defaults to Bilinear;
the dashboard can enable all four automatic methods. Manual mode remains unrestricted. These are initial research heuristics, not calibrated
optimal thresholds. Required perspective is preserved under load.
Only caller-supplied candidate matrices can be selected; unavailable manual or
required perspective matrices fail explicitly. If only one valid geometry is supplied,
automatic selection uses it.

AdaptiveProcessingPipeline serializes frames, stores settings in StateFlow, and retains
the last successful decision for hysteresis. Call reset() when changing source sessions.
Configuration changes apply on the next frame and reset decision history.
The dashboard's automatic/manual controls configure the active session on the next frame.
Frame change is measured on 64x36 grayscale thumbnails; CPU is taken from the preceding
resource sample. Dashboard load also includes an exponentially smoothed callback-work
pressure against a 33.33 ms target, including evaluation/preview/logging but excluding
reception. This avoids treating low aggregate CPU utilization as spare frame budget.
Robot speed is a normalized user input, explicitly labeled as such.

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

By default ProcessedFrame owns output and closes it. For a serialized hot path,
process(outputBuffer=...) and transformMeasured(destinationBuffer=...) reuse caller-owned
storage. Such ProcessedFrame.close() never releases the supplied buffer; caller releases
it at session end. Do not alias input/output or retain a borrowed result across frames.
Matrices, reference/output Mats, thumbnail and preview scratch Mats are session-local
and reused at stable dimensions. They are released on success, failure and cancellation.
Neither pipeline nor processor releases input frames or caller-owned matrices.

## Evaluation, monitoring and experiment export

ImageQualityMetrics.evaluate(reference, processed) runs on Dispatchers.IO.
Inputs are borrowed, aligned, same dimensions/type and CV_8U grayscale/BGR/BGRA.
No implicit resize or geometric alignment is performed. BGR/BGRA are converted to
8-bit grayscale with OpenCV; alpha is ignored. Every metric uses these luminance
values and the full image, including geometric black borders.

MSE = mean((reference-processed)^2); PSNR = 10*log10(255^2/MSE), with +Infinity for
zero MSE. AMBE = abs(mean(reference)-mean(processed)).
SSIM is the simplified GLOBAL population-statistic variant with C1=(0.01*255)^2
and C2=(0.03*255)^2. It is not local 11x11 Gaussian MSSIM and should be named
ssim_global when comparing experiments. NCC is mean-centered Pearson correlation,
with null for either zero-variance image. A mutex protects a reusable evaluator workspace;
meanStdDev and a dot product avoid full-image centered copies while keeping CV_64F
arithmetic and full-resolution formulas. Identical input aliases share statistics.
For standalone usage call ImageQualityMetrics.release() in a NonCancellable finally.
EvaluationRecorder.close() releases its evaluator workspace and closes its logger;
each recorder/evaluator/logger trio belongs to one session. Inputs are never released.

GeometricProcessor.transformMeasured measures System.nanoTime immediately around
the native warp only, excluding validation, queueing, metrics, monitoring and logging.
AdaptiveProcessingPipeline propagates this duration through ProcessedFrame.processingTimeMs.

PerformanceMonitor runs on Dispatchers.IO and must be started before the frame loop.
recordFrame(duration) counts a completed geometric transform once.
FPS uses completions in the rolling interval (now-1s, now], with a warm-up of 250ms.
Its wall time includes reception, evaluation and logging overhead between completions;
it is not 1000/processing_time_ms.
CPU uses process-wide elapsed CPU milliseconds divided by wall time and available
processor count. The value is normalized to 0–100% of that capacity, updated no more
often than every 250ms (null before the first complete interval). It includes other
app threads and evaluation overhead and is not algorithm-only CPU utilization.
RAM is Debug.MemoryInfo.totalPss*1024 bytes, including native memory; java_heap_bytes
is Runtime.totalMemory-freeMemory, which excludes native OpenCV allocations.
PSS sampling is cached for one second; CPU retains its 250 ms interval, while FPS
and Java heap are updated per record. Tests inject clocks and memory samplers.

ExperimentLogger writes UTF-8 CSV to a new file, typically under
File(context.filesDir, "experiments"). It refuses to overwrite existing experiments.
A mutex serializes rows. The default flushEachRow=true preserves standalone immediate
visibility. Dashboard sessions set false to retain a buffered writer, flush at least
once per second, before snapshots and at EOF/stop/cancellation. Logger.close() runs
in a NonCancellable finally. Abrupt process death can lose the last buffered rows. Missing values are empty;
perfect-match PSNR is the literal Infinity. The CSV uses semicolons between fields
and commas as decimal separators, independent of device locale, for Ukrainian/European
spreadsheet defaults. For pandas use read_csv(path, sep=';', decimal=','). Existing
exports use the former comma-separated, decimal-dot format and are not rewritten.
Columns carry units and variant names. Exceptions from disk writes propagate.
Files can be retrieved through Android Studio Device Explorer; no storage permission
is needed for app-private files. One logger file corresponds to one source session,
because frame IDs may restart when switching sources.

EvaluationRecorder connects processed frames, quality, monitoring and logging.
Call start() before collection. record() takes borrowed frames and returns an
ExperimentRecord. With no reference, quality remains null. With a reference, IDs
must match metadata.groundTruth.referenceFrameId, or metadata.frameId if absent.
Caller must additionally guarantee matching source session, timeline and target
geometry; an unwarped original is not an aligned reference for a transformed image.

```kotlin
val logger = ExperimentLogger(File(context.filesDir, "experiments"))
val recorder = EvaluationRecorder(logger)
recorder.start()
try {
    // Within repository.collectFrames:
    pipeline.process(frame.pixels, affine, homography, targetSize, measuredInputs).use { result ->
        val record = recorder.record(frame.metadata, scenario, result, alignedReferenceFrame)
        // Publish record to UI state; it contains no native Mats.
    }
} finally {
    withContext(NonCancellable) { recorder.close() }
}
```

## Dashboard integration

MainActivity owns DashboardViewModel through ViewModelProvider and observes StateFlow
with collectAsStateWithLifecycle. Start/stop is explicit. Going to the background
cancels reception and closes native resources; returning starts a fresh session if
running was requested. ViewModel retains control settings across activity recreation.

DashboardSession connects VideoSourceRepository -> AdaptiveProcessingPipeline ->
EvaluationRecorder -> bounded bitmap preview. Network/local reads, geometric work,
reference rendering, logging and bitmap conversion run off the main thread.
StateFlow holds the latest published frame only. Preview bitmaps are at most 960 pixels
on their longest side, without changing full-resolution processing or metrics.
Published bitmaps are immutable by convention and left to GC when no longer rendered;
unpublished bitmaps are recycled. Native frame Mats are never passed into Compose.

Network uses the selected scenario URL on 192.168.0.104:5050.
The dashboard source choices are Мережа and Файл. File selection opens the Android
OpenDocument picker filtered to video/*. The returned content URI is passed directly
to MediaExtractor.setDataSource(context, uri, null) on Dispatchers.IO; no real
filesystem path is inferred and no broad storage permission is requested.
The app takes a persistable read grant when offered by the provider. Cancelling the
picker preserves the existing selection. The chosen display name is queried on IO.
The initial source is Файл with bundled demo S2 (assets/s2_video.mp4); no phone file
selection is needed to start. In file mode S1–S6 select assets/s1_video.mp4 through
assets/s6_video.mp4 and clear any custom URI. Selecting a phone video overrides the
demo until another scenario is pressed. In network mode S1–S6 select the server URL.
The UI labels the active input as Демо or Власний файл. No extra filename fields or
per-asset buttons are shown. Read/decode failures are shown in the UI.
The data module also retains LocalFile support for programmatic consumers.
No independent reference datasets are bundled.

The dashboard affine matrix combines centered rotation (-180..180 degrees), uniform
scale (0.25..3), then X/Y translation (-1..1 of frame width/height; positive right/down).
The perspective matrix is independently constructed as identity with an x perspective
term: [1,0,0; 0,1,0; perspective/width,0,1]. It never includes affine parameters,
in manual or adaptive mode. Output dimensions stay fixed, so transformed edges can
be clipped and uncovered pixels are black. Geometry parameters are included in the
exported protocol. These are explicit test transformations, not calibration estimates. Releasing
a geometry slider commits it and starts a new session; algorithm mode/interpolation
and robot speed change live without reconnecting the source.
A source, scenario, geometry or comparison change starts a fresh experiment file.

Comparison defaults to OFF to avoid a second expensive warp and quality work in live
playback. Enable the comparison switch for quality experiments. Because independent
Ground Truth is not present, the enabled comparison is explicitly
LANCZOS4_SAME_GEOMETRY_BASELINE_NOT_GROUND_TRUTH: render the same source using the
selected geometry with Lanczos4 and compare interpolation output to it.
This reference and its protocol are labeled in the UI and exported metadata.
Lanczos4 selected against that baseline correctly produces MSE=0 and PSNR=Infinity.
Disabling comparison leaves all quality fields empty. This is not a geometric accuracy
benchmark; independent aligned reference frames can still be supplied to EvaluationRecorder.

Every frame is logged incrementally in an app-cache session CSV, avoiding an unbounded
in-memory history. Save log snapshots all flushed rows under filesDir/experiments
with a unique filename and copies a .protocol.json sidecar containing source,
scenario, geometry and reference definition. Save and append share a mutex; no partial
row is copied. A write/copy error appears in the dashboard.
A stopped/completed session remains saveable. Starting another session discards its
predecessor's temporary cache; saved exports remain. Session caches left by process
death are ordinary evictable Android cache files. Use Device Explorer to retrieve exports.

Telemetry separately shows native warp time, reference/evaluation/logging time,
preview time and total callback work. These values exclude upstream decode/wait time,
so callback time is not inverse FPS. Published bitmaps remain immutable, avoiding
worker/render-thread races; their allocation is intentional. Skip resize for small
previews and convert directly BGR->RGB->Bitmap using reusable scratch buffers.

A low process CPU percentage is normalized across all cores, not evidence of a native
leak. Allocator churn and leaks must be distinguished; static review alone does not
prove GC pauses or sustained memory growth. LocalFrameSourceTest reports device-local
MediaCodec vs retriever decoding times without asserting unstable timing thresholds.
It also checks borrowed storage reuse, PTS ordering, background execution and restart.
S1–S6 dataset protocols and threshold calibration remain research tasks.

## Validation

Run .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest.
Unit tests cover multipart parsing, resource windows, CSV serialization, adaptive selection
and dashboard configuration. Instrumented tests cover native geometry/quality, the full
session-to-preview/CSV path with a controlled source, source errors and dashboard controls.
On an emulator, start the Python server on port 5050 and collect S2, then switch
to a video chosen from phone storage. Server and video fixtures are required for this runtime check.
