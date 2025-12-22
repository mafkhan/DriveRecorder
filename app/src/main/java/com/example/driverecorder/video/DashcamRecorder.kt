package com.example.driverecorder.video

import android.content.Context
import android.net.Uri
import com.example.driverecorder.gl.DashcamRenderer

/**
 * Orchestrates:
 *  - MediaStore output creation
 *  - MediaCodec encoder lifecycle
 *  - Connecting encoder surface to OpenGL renderer
 *
 * This class GUARANTEES:
 *  - Only ONE recording at a time
 *  - Exactly ONE output file per recording
 */
class DashcamRecorder(
    private val context: Context,
    private val renderer: DashcamRenderer
) {

    private var encoder: GlVideoEncoder? = null
    private var outputPfd: android.os.ParcelFileDescriptor? = null
    private var outputUri: Uri? = null

    /**
     * Starts recording.
     * If already recording, this is a NO-OP and returns existing Uri.
     */
    fun start(width: Int, height: Int): Uri {
        // 🛑 HARD GUARD: prevent double-start
        if (encoder != null) {
            return requireNotNull(outputUri) {
                "Recording already started but outputUri is null"
            }
        }

        // 1️⃣ Create MediaStore output
        val out = MediaStoreVideoOutput.create(context)
        outputPfd = out.pfd
        outputUri = out.uri

        // 2️⃣ Create encoder
        val enc = GlVideoEncoder(
            width = width,
            height = height,
            outputFd = out.pfd.fileDescriptor
        )
        encoder = enc

        // 3️⃣ Connect encoder surface to renderer
        renderer.startRecording(
            inputSurface = enc.inputSurface,
            width = width,
            height = height
        )

        return out.uri
    }

    /**
     * Stops recording safely.
     * Idempotent: safe to call multiple times.
     */
    fun stop() {
        val enc = encoder ?: return   // not recording

        // 1️⃣ Stop feeding frames into encoder surface
        renderer.stopRecording()

        // 2️⃣ Drain remaining frames (EOS)
        enc.drainEncoder(endOfStream = true)

        // 3️⃣ Release encoder + muxer
        enc.release()

        // 4️⃣ Cleanup file descriptor
        try {
            outputPfd?.close()
        } catch (_: Exception) {}

        encoder = null
        outputPfd = null
        outputUri = null
    }

    /**
     * Must be called periodically WHILE recording
     * to pull encoded frames from MediaCodec.
     */
    fun drain() {
        encoder?.drainEncoder(endOfStream = false)
    }

    /**
     * Recording state.
     */
    fun isRecording(): Boolean = encoder != null
}
