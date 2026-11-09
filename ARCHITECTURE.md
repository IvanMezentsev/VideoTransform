# VideoTransform

Kotlin / Compose application for research into adaptive video geometry.
minSdk 28; existing namespace and applicationId: com.example.videotransform.
Research packages live in com.example.app. These are logical boundaries within :app,
not separate Gradle modules.

- data: FrameSource contract for future HTTP MJPEG and asset decoders; OkHttp client.
- model: frame ID, source timestamp in microseconds, optional synchronized ground truth.
- processing: OpenCV initialization and suspend affine/perspective transformations.
  Nearest, Bilinear, Bicubic and Lanczos4 are supported; run on Dispatchers.Default.
- evaluation: contracts and nullable results for PSNR, SSIM, MSE, AMBE, NCC, CPU/RAM/FPS.
- ui: Compose shell, initialization status, persisted S1–S6 selection.

Application initializes OpenCVLoader.initDebug() before the activity starts.
Failure is logged and processing checks readiness. Official org.opencv:opencv AAR
contains native libraries; no separate OpenCV Manager or local SDK is needed.

## Next research steps

Implement MJPEG multipart parsing and asset decoding on Dispatchers.IO.
Close network responses on cancellation and bound memory use.
HTTP cleartext is blocked by Android defaults: configure only the specific laboratory
host through a network security configuration when its address is known.
HTTPS sources need no exception.

VideoFrame owns its Mat; consumers close each frame. Do not buffer Mats without
a disposal policy. The processor returns a new Mat owned by its caller.
Reference and transformed frames must share frameId/timeline provenance.
GroundTruth.homography maps source pixels to reference pixels.

Define S1–S6 datasets and transformations before implementing adaptive selection.
Define metric color space, pixel range, alignment, SSIM window, NCC behavior for
constant images, CPU sampling interval and FPS counting convention.
Decoders, adaptive method selection, metric algorithms and live resource sampling
are intentionally extension points, not implemented measurements.

## Validation

Run .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest.
On a device, launch and confirm OpenCV readiness in the screen and OpenCV logs.
