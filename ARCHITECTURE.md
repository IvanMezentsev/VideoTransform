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
coroutine. The default network source is http://127.0.0.1:5050/video_feed/S2.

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
No native Mat queue is used; readers release frames in finally/use blocks. The MJPEG
reader receives compressed JPEGs independently of processing. In all mode it buffers
up to 16 MiB (64 KiB accounting units), plus the current frame; if full it applies
backpressure and never intentionally discards frames. In realtime mode only the latest
pending frame is retained; dropped server and client frames are counted in skipped_frames.
The cumulative server yaw keeps orientation synchronized across skips. Cancelled network
reads cancel the OkHttp Call and close its response.
The 30-second read timeout detects a stalled server. A blocked native local extraction
cannot be interrupted mid-call; cancellation is checked before delivering its result.

MJPEG parsing uses the boundary advertised in Content-Type, image/jpeg part headers,
optional Content-Length, and a bounded delimiter scanner for Python streams without
lengths. Frames are limited to 16 MiB, lines to 8 KiB and headers to 16 KiB.
Malformed/truncated parts are reported rather than silently discarded.
Server v8 multipart parts retain server frame ID and simulator timestamp, stream ID,
dataset ID, v/w, cumulative yaw and skipped-frame count. IDs must increase, timestamps
must increase, all mode must be complete, and realtime may skip frames. Legacy MJPEG
without server headers still uses monotonic arrival timestamps and local frame IDs.

Bundled S1–S6 videos and their baseline, affine, perspective and dynamic variants
are stored in assets with matching metadata. Assets are copied cancellably to a unique
cache file, including compressed assets; the file is deleted after the reader closes.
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

In the dashboard, automatic geometry uses ORB/RANSAC matching against the known map.
The frame-to-map homography is decomposed into a unit-scale orthographic camera at the
observed image centre, plus a residual correction. VISUAL preserves the observed heading;
IDEAL_GROUND_TRUTH explicitly uses per-frame simulator theta as an ideal sensor and is
not a blind localization experiment. INTEGRATED_ANGULAR_VELOCITY uses known initial theta
and exact synchronized simulator w, integrating each end-of-interval sample from t=0;
it does not use per-frame GT theta as input. Neither mode uses the GT distortion matrix
or label in the estimator. Exact w is idealized sensor telemetry, so results do not establish
real-world robustness. CSV records mode, availability, reference and wrapped error vs GT.

For automatic correction with a heading reference, localization evaluates the corrected
image's center and axis; its orientation is therefore not independent of the supplied
heading. Translation remains ambiguous because no independent position is supplied.
Corner deviations above 4 px select affine or perspective; otherwise identity is used.
The threshold is uncalibrated. Failed matches and sources without a map use identity
and report UNAVAILABLE. Manual mode uses the configured test matrices. Map matching
runs even if pose evaluation is disabled and adds overhead.

S1–S6 load synchronized v and w from their JSON even when localization is disabled.
Linear motion = clamp(abs(v)/(1 m/s), 0, 1); angular motion =
clamp(abs(w)/(0.8 rad/s), 0, 1). These fixed dataset-wide references are initial
experiment parameters; clipping and thresholds require calibration and are not physical
sensor limits. Motion = max(available normalized v, normalized w, frame-change metric);
pressure = max(process load, motion). Unknown telemetry is null, never fabricated
as measured zero. Own video and legacy MJPEG use frame change and load until synchronized
telemetry is explicitly supplied. Server v8 provides v/w in every part. Per-frame GT theta is used only when the explicitly
labelled ideal-heading mode is selected; GT x/y are never selector inputs.

Interpolation: pressure >= 0.90 Nearest, >= 0.70 Bilinear, >= 0.40 Bicubic, else
Lanczos4. Recovery has 0.05 hysteresis; a configurable cap defaults to Bilinear.
Thresholds are research heuristics and do not establish improved accuracy or guarantee FPS.

AdaptiveProcessingPipeline serializes frames, stores settings in StateFlow, and retains
the last successful decision for hysteresis. Call reset() when changing source sessions.
Configuration changes apply on the next frame and reset decision history.
The dashboard's automatic/manual controls configure the active session on the next frame.
Frame change is measured on 64x36 grayscale thumbnails; CPU is taken from the preceding
resource sample. Dashboard load also includes an exponentially smoothed callback-work
pressure against a 33.33 ms target, including evaluation/preview/logging but excluding
reception. Raw/normalized speeds, their source and the actual selection inputs, geometry,
mode, cap, resulting pressure and reason code are recorded in each CSV row. The selected
speed comes from simulator telemetry, not the previous manual UI slider. Settings can
change live; each row records its own decision.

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

Network uses the selected scenario URL on 127.0.0.1:5050. When the server runs on the
computer, connect the Android device and run `adb reverse tcp:5050 tcp:5050` on that
computer; 127.0.0.1 otherwise refers to the device itself.
The dashboard source choices are Мережа and Вбудовані відео. The initial source is
bundled S2 baseline (assets/s2_baseline_video.mp4). S1–S6 select the scenario;
baseline, affine, perspective and dynamic select the corresponding video and
synchronized JSON from dataset_metadata.json. The selected variant is recorded in
the experiment protocol. The dashboard does not offer custom video selection.
In network mode S1–S6 and the variant select the server v8 endpoint. Users can choose
all (ordered complete playback) or realtime (server may skip frames). Per-frame logs
include dataset_id, stream_id, mode, skipped_frames and cumulative_yaw_rad.
The new dataset has 180 frames per video. Existing 300-frame results are not directly
comparable. The automatic geometric estimator uses the bundled map, initial pose and the selected
orientation source; ideal-heading mode explicitly consumes per-frame GT theta. It never
uses the simulated distortion label or matrices. CSV logs the evaluation-only distortion
label, observation availability and residuals. It also records correction_rmse_px,
the RMS displacement between the applied and simulator correction matrices at a 5x5
image grid; reference points mapped outside the original image are omitted and
correction_samples records the remaining count. This diagnostic includes unobservable
absolute translation/rotation and is not a pose error. It is computed after selection;
the simulator correction matrix is never an estimator input. Results need calibration and
comparison across complete scenarios before any accuracy or real-time claims.
The UI shows the selected built-in asset and reports read/decode failures.
The data module retains LocalFile and Document support for programmatic consumers.
The save button creates a CSV snapshot and matching JSON protocol in private storage.
The export button uses Android's document picker to save both files in a ZIP archive;
no broad storage permission is needed. The dashboard offers the latest saved snapshot.
Bundled S1–S6 include simulator pose Ground Truth, dataset metadata, a world map and
landmarks; no independent reference image sequence is bundled.

The dashboard affine matrix combines centered rotation (-180..180 degrees), uniform
scale (0.25..3), then X/Y translation (-1..1 of frame width/height; positive right/down).
The perspective matrix is independently constructed as identity with an x perspective
term: [1,0,0; 0,1,0; perspective/width,0,1]. These matrices are used in manual
mode only. Automatic mode uses the independently estimated residual matrix. Output
dimensions stay fixed, so transformed edges can be clipped and uncovered pixels are
black. Geometry parameters are included in the exported protocol. Releasing a geometry
slider commits it and starts a new session; algorithm controls can change live.
A source, scenario, geometry or comparison change starts a fresh experiment file.

Quality comparison defaults to OFF. Two mutually exclusive modes are available.
Lanczos4 compares the output with the same input warped with Lanczos4 and identical
geometry; it measures interpolation differences, not independent ground truth.
Baseline compares with the corresponding undistorted scenario video for bundled and
network sources. The server validates paired source-frame metadata and serves baseline
MP4 with dataset, scenario, variant, frame count and SHA-256 headers. The client checks
these headers and the downloaded checksum, stores the file only for the active session,
and removes it after the experiment. For network realtime, the reference decoder advances
to each delivered frame ID and checks elapsed simulation time. Network input contains an
additional JPEG compression step compared with baseline MP4. For bundled videos, GT
records are checked for matching source hashes and timestamps; this verifies pairing
metadata, not the actual encoded MP4 contents. Reference frames are borrowed one at a
time and do not enter the selector. Full-frame metrics include borders and are affected by
orientation correction, lost pixels, compression and interpolation. The selected
reference is recorded in the protocol; comparison off leaves quality fields empty.

Every frame is logged incrementally in an app-cache session CSV, avoiding an unbounded
in-memory history. Save log snapshots all flushed rows under filesDir/experiments
with a unique filename and copies a .protocol.json sidecar containing source,
scenario, geometry and reference definition. Save and append share a mutex; no partial
row is copied. A write/copy error appears in the dashboard.
A stopped/completed session remains saveable. Starting another session discards its
predecessor's temporary cache; saved exports remain. Session caches left by process
death are ordinary evictable Android cache files. Export the saved CSV and protocol as
a ZIP through the Android document picker, or use Device Explorer for private copies.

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
## Experimental simulator pose localization

Bundled assets and server v8 datasets have scenario metadata, map and GT. Assets validate
relative decoder PTS with a 5 ms tolerance. Network v8 validates server IDs, absolute
simulation timestamps, ordered frames, map SHA-256, dataset ID and frame dimensions.
All mode requires all frames; realtime records server and client gaps and uses initial
heading plus the server's cumulative yaw, not the latest w alone. GT is fetched before streaming to enable
per-frame evaluation and the explicitly selected ideal-GT heading; it is never supplied
as distortion information to the selector. Own documents and legacy MJPEG have no trusted
GT. The current map estimator supports only full-frame unit-scale camera projection.

MapLocalizer computes ORB descriptors for a 1400x1400 region of the known world map,
initialized from the documented known initial pose and recentered as estimates move. It matches processed-frame
descriptors using Hamming k-NN and ratio filtering, and estimates a frame-to-map homography
using RANSAC. It composes the estimated mapping with the selected source-to-processed
warp to recover the original camera center and +x axis. Physical-size, handedness, spatial
coverage and inlier checks reject some unreliable estimates; they do not prove correctness.
The initial pose from dataset metadata is an explicit prior. The localizer receives no
per-frame GT position; ideal-heading mode feeds GT theta to geometric correction before
localization, and integrated-heading mode feeds exact simulator w through an integrator.
Those orientation results are not independent of the supplied heading. This is local tracking,
not global relocalization, and can fail after prolonged loss or a wrong estimate.

On successful estimates the CSV stores estimated and simulator x/y in world pixels, theta
in radians, position error in pixels/meters, wrapped absolute angle error in degrees,
localization time, match/inlier counts and simulation timestamp/speeds/lighting. A failed
estimate keeps ground truth and status but leaves estimated coordinates and errors empty;
do not average only successful frames without reporting success rate. Images remain compared
only against the optional Lanczos baseline, independently of simulator pose Ground Truth.
The dashboard switch disables localization when performance alone is being measured.

Map indexing and localization run on IO and consume CPU/RAM. The algorithm is a research
baseline, not validated real-world localization; repetitive grid texture, blur and partial
markers can produce rejected or incorrect matches. Test across all six complete scenarios,
multiple geometric/interpolation settings, success rate, errors and latency before making
claims of improved robot position accuracy. Simulator v/w are exact synthetic telemetry
and are disclosed as such; actual robot telemetry has not been integrated.

S1–S6 dataset protocols and threshold calibration remain research tasks.

## Validation

Run .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest.
Unit tests cover multipart parsing, resource windows, CSV serialization, adaptive selection
and dashboard configuration. Instrumented tests cover native geometry/quality, the full
session-to-preview/CSV path with a controlled source, source errors and dashboard controls.
On an emulator, start the Python server on port 5050 and collect S2, then switch
to a video chosen from phone storage. Server and video fixtures are required for this runtime check.
