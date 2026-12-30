package dev.gomorron.arttool.camera

import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.CameraUnavailableException
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.InitializationException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dev.gomorron.arttool.model.CameraSettings
import dev.gomorron.arttool.model.Similarity
import dev.gomorron.arttool.model.SteadyMode
import dev.gomorron.arttool.steady.GrayFrame
import dev.gomorron.arttool.steady.PaperTracker
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CameraTrouble(val title: String, val help: String) {
    NO_CAMERA("No rear camera found", "Tracing needs a camera on the back of the device. You can still prepare pictures and save them here."),
    IN_USE("Another app is using the camera", "Close the other camera app or end the video call, then try again."),
    DISABLED("The camera is switched off", "A privacy switch or a work policy is blocking it. Turn camera access on in quick settings, then try again."),
    FAILED("The camera did not start", "Try again. If it keeps happening, restarting the phone usually helps."),
}

sealed interface CameraStatus {
    data object Starting : CameraStatus
    data object Live : CameraStatus
    data class Problem(val trouble: CameraTrouble) : CameraStatus
}

/** Owns the live rear camera: preview, zoom, light, exposure and the two steadying modes. */
class CameraRig(context: Context) {
    private val context = context.applicationContext
    private val main = ContextCompat.getMainExecutor(context)
    private var worker: ExecutorService? = null
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var bound: List<UseCase> = emptyList()

    var status by mutableStateOf<CameraStatus>(CameraStatus.Starting)
        private set
    /** Where the paper has gone since the guide was locked, in view pixels. */
    var drift by mutableStateOf(Similarity.IDENTITY)
        private set
    var tracking by mutableStateOf<PaperTracker.State?>(null)
        private set
    var maxZoom by mutableFloatStateOf(1f)
        private set
    var minZoom by mutableFloatStateOf(1f)
        private set
    var hasTorch by mutableStateOf(false)
        private set
    var hasExposure by mutableStateOf(false)
        private set
    var canStabilize by mutableStateOf(false)
        private set

    @Volatile var viewWidth = 0f
    @Volatile var viewHeight = 0f
    @Volatile private var following = false
    @Volatile private var generation = 0
    private val tracker = PaperTracker()

    suspend fun bind(owner: LifecycleOwner, view: PreviewView, steady: SteadyMode) {
        status = CameraStatus.Starting
        try {
            val p = ProcessCameraProvider.awaitInstance(context)
            provider = p
            val back = CameraSelector.DEFAULT_BACK_CAMERA
            if (!p.hasCamera(back)) {
                status = CameraStatus.Problem(CameraTrouble.NO_CAMERA)
                return
            }
            canStabilize = Preview.getPreviewCapabilities(p.getCameraInfo(back)).isStabilizationSupported
            // Preview and analysis share one shape, so tracker coordinates map straight onto the view.
            val shape = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            val preview = Preview.Builder().setResolutionSelector(shape.build()).apply {
                view.display?.let { setTargetRotation(it.rotation) }
                if (steady == SteadyMode.STABILIZE && canStabilize) setPreviewStabilizationEnabled(true)
            }.build()
            val cases = mutableListOf<UseCase>(preview)
            if (steady == SteadyMode.FOLLOW) cases += analysis(view)

            p.unbind(*bound.toTypedArray())
            preview.surfaceProvider = view.surfaceProvider
            val cam = p.bindToLifecycle(owner, back, *cases.toTypedArray())
            bound = cases
            camera = cam
            hasTorch = cam.cameraInfo.hasFlashUnit()
            hasExposure = cam.cameraInfo.exposureState.isExposureCompensationSupported
            cam.cameraInfo.zoomState.value?.let {
                minZoom = it.minZoomRatio
                maxZoom = min(it.maxZoomRatio, 10f)
            }
            view.previewStreamState.removeObservers(owner)
            view.previewStreamState.observe(owner) { refresh(it, cam) }
            cam.cameraInfo.cameraState.removeObservers(owner)
            cam.cameraInfo.cameraState.observe(owner) { refresh(view.previewStreamState.value, cam) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Camera did not start", e)
            status = CameraStatus.Problem(
                when ((e as? CameraUnavailableException ?: e.cause as? CameraUnavailableException)?.reason) {
                    CameraUnavailableException.CAMERA_IN_USE, CameraUnavailableException.CAMERA_MAX_IN_USE -> CameraTrouble.IN_USE
                    CameraUnavailableException.CAMERA_DISABLED -> CameraTrouble.DISABLED
                    else -> if (e is InitializationException && !hasBackCamera()) CameraTrouble.NO_CAMERA else CameraTrouble.FAILED
                },
            )
        }
    }

    private fun hasBackCamera() = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA)

    private fun refresh(stream: PreviewView.StreamState?, cam: Camera) {
        if (cam !== camera) return
        val error = cam.cameraInfo.cameraState.value?.error
        status = when {
            error != null -> CameraStatus.Problem(
                when (error.code) {
                    CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> CameraTrouble.IN_USE
                    CameraState.ERROR_CAMERA_DISABLED, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> CameraTrouble.DISABLED
                    else -> CameraTrouble.FAILED
                },
            )
            stream == PreviewView.StreamState.STREAMING -> CameraStatus.Live
            else -> CameraStatus.Starting
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun apply(s: CameraSettings) {
        val cam = camera ?: return
        val zoom = cam.cameraInfo.zoomState.value
        if (zoom != null) cam.cameraControl.setZoomRatio(s.zoom.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
        if (cam.cameraInfo.hasFlashUnit()) cam.cameraControl.enableTorch(s.torch)
        val ex = cam.cameraInfo.exposureState
        if (ex.isExposureCompensationSupported) {
            val limit = if (s.exposure >= 0) ex.exposureCompensationRange.upper else -ex.exposureCompensationRange.lower
            cam.cameraControl.setExposureCompensationIndex((s.exposure * limit).roundToInt())
        }
        // Holding exposure and white balance stops the picture pulsing when a hand enters the view.
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, s.holdExposure)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, s.holdExposure)
                .build(),
        )
    }

    /** Focuses at a point and stays there, so a moving hand does not make the camera hunt. */
    fun focusAt(view: PreviewView, x: Float, y: Float) {
        val cam = camera ?: return
        val action = FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(x, y), FocusMeteringAction.FLAG_AF)
            .disableAutoCancel().build()
        if (cam.cameraInfo.isFocusMeteringSupported(action)) cam.cameraControl.startFocusAndMetering(action)
    }

    /** Starts following from the paper's current position, or stops and clears the drift. */
    fun follow(on: Boolean) {
        if (on == following) return
        generation++
        following = on
        drift = Similarity.IDENTITY
        tracking = null
    }

    fun release() {
        following = false
        provider?.unbind(*bound.toTypedArray())
        bound = emptyList()
        camera = null
        worker?.shutdown()
        worker = null
    }

    private fun analysis(view: PreviewView): ImageAnalysis {
        val a = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(android.util.Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .apply { view.display?.let { setTargetRotation(it.rotation) } }
            .build()
        val exec = worker ?: Executors.newSingleThreadExecutor().also { worker = it }
        var warmup = 15 // exposure and focus are still settling
        var seen = -1
        a.setAnalyzer(exec) { image ->
            image.use {
                if (warmup > 0) { warmup--; return@use }
                if (!following) return@use
                val g = generation
                if (g != seen) { tracker.reset(); seen = g }
                val f = gray(it)
                val t = tracker.update(f)
                val state = tracker.state
                val w = viewWidth
                val h = viewHeight
                if (w <= 0 || h <= 0) return@use
                val onView = PaperTracker.toView(t, f.width, f.height, w, h)
                main.execute {
                    // A result computed before an unlock must not move the guide afterwards.
                    if (following && g == generation) { drift = onView; tracking = state }
                }
            }
        }
        return a
    }

    companion object {
        private const val TAG = "CameraRig"

        /** Averages the brightness plane down to about 240 pixels across and turns it upright. */
        internal fun gray(image: ImageProxy): GrayFrame {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val k = max(1, min(image.width, image.height) / 240)
            val sw = image.width / k
            val sh = image.height / k
            val turn = image.imageInfo.rotationDegrees
            val w = if (turn % 180 == 0) sw else sh
            val h = if (turn % 180 == 0) sh else sw
            val out = ByteArray(w * h)
            val row = ByteArray(min(plane.rowStride, buffer.capacity()))
            val sums = IntArray(sw)
            for (y in 0 until sh) {
                sums.fill(0)
                for (j in 0 until k) {
                    buffer.position((y * k + j) * plane.rowStride)
                    buffer.get(row, 0, min(row.size, buffer.remaining()))
                    for (x in 0 until sw * k) sums[x / k] += row[x * plane.pixelStride].toInt() and 255
                }
                for (x in 0 until sw) {
                    val v = (sums[x] / (k * k)).toByte()
                    val i = when (turn) {
                        90 -> x * w + (w - 1 - y)
                        180 -> (h - 1 - y) * w + (w - 1 - x)
                        270 -> (h - 1 - x) * w + y
                        else -> y * w + x
                    }
                    out[i] = v
                }
            }
            return GrayFrame(w, h, out)
        }
    }
}
