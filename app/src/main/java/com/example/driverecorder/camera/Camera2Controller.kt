package com.example.driverecorder.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import androidx.core.content.getSystemService
import com.example.driverecorder.gl.DashcamRenderer

class Camera2Controller(val context: Context) {

    private val cameraManager: CameraManager =
        requireNotNull(context.getSystemService<CameraManager>())

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null

    // This becomes the actual size we ask the camera for
    private var previewSize: Size = Size(1920, 1080)

    fun getPreviewSize(): Size = previewSize

    fun bind(renderer: DashcamRenderer) {
        startBackgroundThread()
        openCameraAndStart(renderer)
    }

    fun unbind() {
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null

        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null

        stopBackgroundThread()
    }

    @SuppressLint("MissingPermission")
    private fun openCameraAndStart(renderer: DashcamRenderer) {
        val cameraId = pickBackCameraId()
        val characteristics = cameraManager.getCameraCharacteristics(cameraId)
        previewSize = choosePreviewSize(characteristics)

        cameraManager.openCamera(
            cameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createSession(renderer)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    cameraDevice = null
                }
            },
            backgroundHandler
        )
    }

    private fun createSession(renderer: DashcamRenderer) {
        val device = cameraDevice ?: return
        val handler = backgroundHandler ?: return

        val cameraSurface: Surface = try {
            renderer.getCameraSurface()
        } catch (e: IllegalArgumentException) {
            return // renderer not ready yet
        }

        // ✅ CRITICAL: set SurfaceTexture buffer size BEFORE creating the session
        renderer.setCameraBufferSize(previewSize.width, previewSize.height)

        val requestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(cameraSurface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }

        device.createCaptureSession(
            listOf(cameraSurface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    session.setRepeatingRequest(requestBuilder.build(), null, handler)

                    // Start GL render loop only after camera is producing frames
                    renderer.startRenderLoop()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    // No-op for now
                }
            },
            handler
        )
    }

    private fun pickBackCameraId(): String {
        for (id in cameraManager.cameraIdList) {
            val chars = cameraManager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return cameraManager.cameraIdList.first()
    }

    /**
     * ✅ IMPORTANT: choose preview size using SurfaceTexture output sizes, NOT Surface::class.java.
     * This matches how Camera2 sizes are defined for SurfaceTexture streams.
     */
    private fun choosePreviewSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1920, 1080)

        val choices = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        if (choices.isEmpty()) return Size(1920, 1080)

        // Prefer 1920x1080 if available
        choices.firstOrNull { it.width == 1920 && it.height == 1080 }?.let { return it }

        // Otherwise pick a common 16:9 option close to 1080p
        choices.firstOrNull { it.width == 1280 && it.height == 720 }?.let { return it }

        // Fallback: largest
        return choices.maxBy { it.width.toLong() * it.height.toLong() }
    }

    private fun startBackgroundThread() {
        if (backgroundThread != null) return
        backgroundThread = HandlerThread("Camera2Thread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
    }
}
