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

Define S1–S6 datasets and adaptive selection separately. Metric algorithms and live
resource sampling remain extension points. Define alignment, color space, intensity
range, SSIM window and sampling intervals before implementing evaluation.

## Validation

Run .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest.
Unit tests cover multipart parsing, size limits, truncation, switching cancellation,
stop and recovery after source failure.
On an emulator, start the Python server on port 5050 and collect S2, then switch
to a bundled asset. Server and MP4 fixtures are required for this runtime check.
