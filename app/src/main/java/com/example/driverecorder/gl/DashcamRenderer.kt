package com.example.driverecorder.gl

import android.graphics.*
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference

class DashcamRenderer {

    private var extraRotationDeg: Float = 0f
    private var mirrorX: Boolean = false

    private val extraTexMatrix = FloatArray(16)
    private val finalTexMatrix = FloatArray(16)

    fun setPreviewTransform(rotationDegrees: Int, mirrorHorizontally: Boolean) {
        handler.post {
            extraRotationDeg = rotationDegrees.toFloat()
            mirrorX = mirrorHorizontally
        }
    }
    // Callbacks
    private var onGlReady: (() -> Unit)? = null
    private var onCameraSurfaceReady: (() -> Unit)? = null

    fun setOnGlReady(callback: () -> Unit) { onGlReady = callback }
    fun setOnCameraSurfaceReady(callback: () -> Unit) { onCameraSurfaceReady = callback }

    // Sizes
    private var viewW = 1
    private var viewH = 1
    private var encoderW = 0
    private var encoderH = 0

    // Camera surface (Camera2 writes into this)
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null

    fun getCameraSurface(): Surface =
        requireNotNull(cameraSurface) { "Camera surface not ready. Renderer not started?" }

    // Recording surfaces
    private var encoderEglSurface: android.opengl.EGLSurface? = null
    private var encoderSurface: Surface? = null
    @Volatile private var recordingEnabled: Boolean = false

    @Volatile private var cameraFrameReceived = false

    // Thread
    private val thread = HandlerThread("DashcamGL").apply { start() }
    private val handler = Handler(thread.looper)

    // EGL
    private var egl: EglCore? = null
    private var previewEglSurface: android.opengl.EGLSurface? = null

    // GL programs/textures
    private var oesProgram = 0
    private var rgbaProgram = 0
    private var oesTexId = 0
    private var overlayTexId = 0

    private val stMatrix = FloatArray(16)

    // Fullscreen quad buffers
    private val vertexBuf: FloatBuffer
    private val texBuf: FloatBuffer

    // Overlay bitmap updates
    private val overlayBitmapRef = AtomicReference<Bitmap?>(null)
    private var overlayW = 0
    private var overlayH = 0

    // Frame sync
    private val frameAvailable = Object()
    private var framePending = false

    init {
        val V = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f,  1f,
            1f,  1f
        )
        val T = floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )
        vertexBuf = ByteBuffer.allocateDirect(V.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(V); position(0) }

        texBuf = ByteBuffer.allocateDirect(T.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(T); position(0) }
    }

    /**
     * Call BEFORE starting Camera2 repeating request.
     * Ensures camera delivers frames into our SurfaceTexture.
     */
    fun setCameraBufferSize(width: Int, height: Int) {
        handler.post {
            cameraSurfaceTexture?.setDefaultBufferSize(width, height)
        }
    }

    fun start(previewTextureView: TextureView) {
        handler.post {
            val surfaceTexture = previewTextureView.surfaceTexture ?: return@post

            viewW = previewTextureView.width.coerceAtLeast(1)
            viewH = previewTextureView.height.coerceAtLeast(1)

            val previewSurface = Surface(surfaceTexture)

            // Create EGL + preview surface
            egl = EglCore().also { core ->
                previewEglSurface = core.createWindowSurface(previewSurface)
                core.makeCurrent(previewEglSurface!!)

                setupGl()
                setupCameraSurfaceTexture() // creates cameraSurfaceTexture + cameraSurface

                // GL is ready now
                onGlReady?.invoke()
            }
        }
    }

    fun stop() {
        handler.post {
            // Stop recording output
            recordingEnabled = false
            encoderEglSurface?.let { egl?.releaseSurface(it) }
            encoderEglSurface = null
            encoderSurface?.release()
            encoderSurface = null
            encoderW = 0
            encoderH = 0

            // Camera inputs
            cameraSurfaceTexture?.setOnFrameAvailableListener(null)
            cameraSurfaceTexture?.release()
            cameraSurfaceTexture = null

            cameraSurface?.release()
            cameraSurface = null

            cameraFrameReceived = false
            framePending = false

            // EGL + GL
            previewEglSurface?.let { egl?.releaseSurface(it) }
            previewEglSurface = null

            egl?.release()
            egl = null

            if (oesProgram != 0) GLES20.glDeleteProgram(oesProgram)
            if (rgbaProgram != 0) GLES20.glDeleteProgram(rgbaProgram)
            oesProgram = 0
            rgbaProgram = 0
        }

        // ✅ DO NOT quit the thread here — we want the renderer reusable.
        // thread.quitSafely()  <-- removed on purpose
    }

    fun startRecording(inputSurface: Surface, width: Int, height: Int) {
        handler.post {
            val core = egl ?: return@post

            encoderSurface = inputSurface
            encoderEglSurface = core.createWindowSurface(inputSurface)
            encoderW = width
            encoderH = height
            recordingEnabled = true
        }
    }

    fun stopRecording() {
        handler.post {
            recordingEnabled = false
            encoderEglSurface?.let { egl?.releaseSurface(it) }
            encoderEglSurface = null
            encoderSurface?.release()
            encoderSurface = null
            encoderW = 0
            encoderH = 0
        }
    }

    fun updateOverlayText(speedKmh: Float, distanceKm: Float) {
        overlayBitmapRef.set(buildOverlayBitmap(speedKmh, distanceKm))
    }

    fun startRenderLoop() {
        handler.post { renderLoop() }
    }

    private fun renderLoop() {
        // Wait until we actually have camera frames
        if (!cameraFrameReceived) {
            handler.postDelayed({ renderLoop() }, 16)
            return
        }

        synchronized(frameAvailable) {
            if (!framePending) {
                try { frameAvailable.wait(33) } catch (_: InterruptedException) {}
            }
            framePending = false
        }

        val core = egl ?: return
        val previewSurface = previewEglSurface ?: return
        val st = cameraSurfaceTexture ?: return

        // Update camera texture ONCE per frame
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)

// Build extra transform around texture center (0.5, 0.5)
        android.opengl.Matrix.setIdentityM(extraTexMatrix, 0)
        android.opengl.Matrix.translateM(extraTexMatrix, 0, 0.5f, 0.5f, 0f)
        android.opengl.Matrix.rotateM(extraTexMatrix, 0, extraRotationDeg, 0f, 0f, 1f)
        if (mirrorX) {
            android.opengl.Matrix.scaleM(extraTexMatrix, 0, -1f, 1f, 1f)
        }
        android.opengl.Matrix.translateM(extraTexMatrix, 0, -0.5f, -0.5f, 0f)

// finalTexMatrix = extra * stMatrix
        android.opengl.Matrix.multiplyMM(finalTexMatrix, 0, extraTexMatrix, 0, stMatrix, 0)


        overlayBitmapRef.getAndSet(null)?.let { bmp ->
            uploadOverlayTexture(bmp)
            bmp.recycle()
        }

        // ---- DRAW PREVIEW ----  ✅ MUST USE viewW/viewH
        core.makeCurrent(previewSurface)
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        drawOesCamera()
        drawOverlayRgba()
        core.swapBuffers(previewSurface)

        // ---- DRAW ENCODER ----  ✅ MUST USE encoderW/encoderH
        if (recordingEnabled) {
            val encSurface = encoderEglSurface
            if (encSurface != null && encoderW > 0 && encoderH > 0) {
                core.makeCurrent(encSurface)
                GLES20.glViewport(0, 0, encoderW, encoderH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                drawOesCamera()
                drawOverlayRgba()
                core.setPresentationTime(encSurface, System.nanoTime())
                core.swapBuffers(encSurface)
            }
        }

        handler.post { renderLoop() }
    }

    private fun setupGl() {
        oesProgram = GlUtil.createProgram(VERTEX_SHADER, FRAG_OES)
        rgbaProgram = GlUtil.createProgram(VERTEX_SHADER, FRAG_RGBA)
        oesTexId = createOesTexture()
        overlayTexId = create2dTexture()
        GlUtil.checkGlError("setupGl")
    }

    private fun setupCameraSurfaceTexture() {
        val st = SurfaceTexture(oesTexId)
        cameraSurfaceTexture = st
        cameraSurface = Surface(st)

        // NOTE: buffer size should be set by caller before camera bind:
        // setCameraBufferSize(1920,1080)

        st.setOnFrameAvailableListener {
            cameraFrameReceived = true
            synchronized(frameAvailable) {
                framePending = true
                frameAvailable.notifyAll()
            }
        }

        onCameraSurfaceReady?.invoke()
    }

    private fun createOesTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    private fun create2dTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            16, 16, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        return tex[0]
    }

    private fun drawOesCamera() {
        GLES20.glUseProgram(oesProgram)

        val aPos = GLES20.glGetAttribLocation(oesProgram, "aPosition")
        val aTex = GLES20.glGetAttribLocation(oesProgram, "aTexCoord")
        val uMat = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix")
        val uTex = GLES20.glGetUniformLocation(oesProgram, "uTexture")

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)

        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)

        GLES20.glUniformMatrix4fv(uMat, 1, false, finalTexMatrix, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTex, 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun drawOverlayRgba() {
        if (overlayW == 0 || overlayH == 0) return

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        GLES20.glUseProgram(rgbaProgram)

        val aPos = GLES20.glGetAttribLocation(rgbaProgram, "aPosition")
        val aTex = GLES20.glGetAttribLocation(rgbaProgram, "aTexCoord")
        val uTex = GLES20.glGetUniformLocation(rgbaProgram, "uTexture")

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)

        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
        GLES20.glUniform1i(uTex, 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun uploadOverlayTexture(bmp: Bitmap) {
        overlayW = bmp.width
        overlayH = bmp.height
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    private fun buildOverlayBitmap(speedKmh: Float, distanceKm: Float): Bitmap {
        val w = viewW.coerceAtLeast(640)
        val h = viewH.coerceAtLeast(360)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(140, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (h * 0.06f).coerceAtLeast(32f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        val pad = (h * 0.03f).coerceAtLeast(16f)
        val line = textPaint.textSize * 1.15f

        val boxLeft = pad
        val boxTop = pad
        val boxRight = (w * 0.45f).coerceAtMost(w - pad)
        val boxBottom = boxTop + pad + line * 2 + pad

        canvas.drawRoundRect(RectF(boxLeft, boxTop, boxRight, boxBottom), 18f, 18f, boxPaint)

        val s = "Speed: ${"%.1f".format(speedKmh)} km/h"
        val d = "Distance: ${"%.2f".format(distanceKm)} km"
        canvas.drawText(s, boxLeft + pad, boxTop + pad + line * 0.9f, textPaint)
        canvas.drawText(d, boxLeft + pad, boxTop + pad + line * 1.9f, textPaint)

        return bmp
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val FRAG_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            void main() {
                vec2 tc = (uTexMatrix * vec4(vTexCoord, 0.0, 1.0)).xy;
                gl_FragColor = texture2D(uTexture, tc);
            }
        """

        private const val FRAG_RGBA = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
