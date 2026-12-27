/*
 * Aura AI — Camera2 frame source. Produces throttled still frames in memory only.
 * No video is recorded or written to disk.
 */
package com.aura.ai.vision

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.math.abs

data class CameraFrame(
    val jpeg: ByteArray,
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
    val thumb: ByteArray,
    val takenAt: Long,
)

class CameraController(private val context: Context) {
    interface Listener {
        fun onFrame(frame: CameraFrame)
        fun onError(message: String)
    }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var listener: Listener? = null
    private var sensorRotation = 90
    @Volatile private var running = false
    private var lastFrameAt = 0L
    private var frameCount = 0

    val isRunning: Boolean get() = running

    fun start(listener: Listener): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            listener.onError("Allow the camera permission in Aura settings first.")
            return false
        }
        val manager = context.getSystemService(CameraManager::class.java)
        if (manager == null) {
            listener.onError("This phone has no camera service.")
            return false
        }
        val id = chooseCamera(manager)
        if (id == null) {
            listener.onError("I couldn't find a usable camera on this phone.")
            return false
        }
        this.listener = listener
        running = true
        val t = HandlerThread("aura-camera").apply { start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    if (!running) {
                        cam.close()
                        return
                    }
                    camera = cam
                    openSession(manager, cam, h, listener)
                }

                override fun onDisconnected(cam: CameraDevice) {
                    cam.close()
                    stop()
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    cam.close()
                    stop()
                    listener.onError("The camera stopped with error $error. It may be in use by another app.")
                }
            }, h)
        } catch (e: SecurityException) {
            running = false
            listener.onError("The phone blocked camera access in the background. Open Aura on screen and try again.")
            return false
        } catch (e: Exception) {
            running = false
            listener.onError("The camera could not open: ${e.message ?: "unknown error"}")
            return false
        }
        return true
    }

    private fun chooseCamera(manager: CameraManager): String? {
        return try {
            val ids = manager.cameraIdList
            if (ids.isEmpty()) return null
            ids.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.first()
        } catch (e: Exception) {
            null
        }
    }

    private fun pickSize(manager: CameraManager, id: String): Pair<Int, Int> {
        return try {
            val map = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            if (sizes.isEmpty()) return 1280 to 720
            val usable = sizes.filter { it.width <= 1920 && it.height <= 1920 && it.width >= 320 }
            val best = usable.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) }
                ?: sizes.minByOrNull { it.width * it.height }
                ?: return 1280 to 720
            best.width to best.height
        } catch (e: Exception) {
            1280 to 720
        }
    }

    private fun openSession(manager: CameraManager, cam: CameraDevice, h: Handler, listener: Listener) {
        try {
            sensorRotation = manager.getCameraCharacteristics(cam.id)
                .get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val (w, hgt) = pickSize(manager, cam.id)
            val imageReader = ImageReader.newInstance(w, hgt, ImageFormat.YUV_420_888, 2)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ r ->
                val image = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (!VisionMath.frameDue(now, lastFrameAt, MIN_GAP_MS)) return@setOnImageAvailableListener
                    lastFrameAt = now
                    val frame = convert(image, w, hgt)
                    if (frame != null) {
                        frameCount++
                        listener.onFrame(frame)
                    }
                } catch (e: Exception) {
                    Log.w("AuraCamera", "Frame failed: ${e.message}")
                } finally {
                    image.close()
                }
            }, h)
            @Suppress("DEPRECATION")
            cam.createCaptureSession(
                listOf(imageReader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (!running) {
                            s.close()
                            return
                        }
                        session = s
                        try {
                            val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            request.addTarget(imageReader.surface)
                            request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            val af = manager.getCameraCharacteristics(cam.id)
                                .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                            if (af != null && af.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
                                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            s.setRepeatingRequest(request.build(), null, h)
                        } catch (e: Exception) {
                            listener.onError("The camera could not start capturing.")
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        listener.onError("The camera could not start a capture session.")
                    }
                },
                h,
            )
        } catch (e: Exception) {
            listener.onError("The camera could not be configured: ${e.message ?: "unknown error"}")
        }
    }

    private fun convert(image: android.media.Image, w: Int, h: Int): CameraFrame? {
        val nv21 = toNv21(image, w, h) ?: return null
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, out)
        var bitmap = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size()) ?: return null
        if (sensorRotation != 0) {
            val matrix = Matrix().apply { postRotate(sensorRotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            bitmap = rotated
        }
        val jpegOut = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, jpegOut)
        val thumb = thumbnail(bitmap)
        return CameraFrame(jpegOut.toByteArray(), bitmap, bitmap.width, bitmap.height, thumb, System.currentTimeMillis())
    }

    private fun thumbnail(bitmap: Bitmap): ByteArray {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 24, true)
        val pixels = IntArray(32 * 24)
        small.getPixels(pixels, 0, 32, 0, 0, 32, 24)
        if (small !== bitmap) small.recycle()
        val out = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = ((0.299 * r + 0.587 * g + 0.114 * b).toInt()).coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun toNv21(image: android.media.Image, w: Int, h: Int): ByteArray? {
        return try {
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val ySize = w * h
            val nv21 = ByteArray(ySize * 3 / 2)
            val yBuf = yPlane.buffer
            for (row in 0 until h) {
                yBuf.position(row * yPlane.rowStride)
                yBuf.get(nv21, row * w, w)
            }
            val vBuf = vPlane.buffer
            val uBuf = uPlane.buffer
            var offset = ySize
            val halfH = h / 2
            val halfW = w / 2
            for (row in 0 until halfH) {
                for (col in 0 until halfW) {
                    val v = vBuf.get(row * vPlane.rowStride + col * vPlane.pixelStride)
                    val u = uBuf.get(row * uPlane.rowStride + col * uPlane.pixelStride)
                    if (offset + 1 < nv21.size) {
                        nv21[offset++] = v
                        nv21[offset++] = u
                    }
                }
            }
            nv21
        } catch (e: Exception) {
            null
        }
    }

    fun stop() {
        running = false
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        runCatching { reader?.close() }
        reader = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
        listener = null
        lastFrameAt = 0L
    }

    companion object {
        const val MIN_GAP_MS = 850L
        val frameCountUnused: Int get() = 0
    }
}
