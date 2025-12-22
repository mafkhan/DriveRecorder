package com.example.driverecorder.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

class GlVideoEncoder(
    private val width: Int,
    private val height: Int,
    outputFd: java.io.FileDescriptor
) {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false

    private val bufferInfo = MediaCodec.BufferInfo()

    val inputSurface: Surface

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)   // 8 Mbps
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)   // keyframe every 1s
        }

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        inputSurface = requireNotNull(codec).createInputSurface()

        muxer = MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        requireNotNull(codec).start()
    }

    fun drainEncoder(endOfStream: Boolean) {
        val codec = codec ?: return
        val muxer = muxer ?: return

        if (endOfStream) {
            codec.signalEndOfInputStream()
        }

        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)

            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                    // if EOS, keep draining until we hit EOS flag
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxerStarted) throw RuntimeException("Format changed twice")

                    val newFormat = codec.outputFormat
                    trackIndex = muxer.addTrack(newFormat)
                    muxer.start()
                    muxerStarted = true
                }

                outputIndex >= 0 -> {
                    val encodedData: ByteBuffer = requireNotNull(codec.getOutputBuffer(outputIndex))

                    if (bufferInfo.size != 0) {
                        if (!muxerStarted) throw RuntimeException("Muxer not started")

                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)

                        muxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                    }

                    codec.releaseOutputBuffer(outputIndex, false)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        return
                    }
                }
            }
        }
    }

    fun release() {
        try {
            codec?.stop()
        } catch (_: Exception) {}

        try {
            codec?.release()
        } catch (_: Exception) {}

        codec = null

        try {
            if (muxerStarted) muxer?.stop()
        } catch (e: Exception) {
            Log.w("GlVideoEncoder", "Muxer stop failed: ${e.message}")
        }

        try {
            muxer?.release()
        } catch (_: Exception) {}

        muxer = null
    }
}
