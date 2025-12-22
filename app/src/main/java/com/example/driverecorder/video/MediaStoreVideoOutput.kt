package com.example.driverecorder.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Locale

data class MediaStoreOutput(
    val uri: Uri,
    val pfd: ParcelFileDescriptor
)

object MediaStoreVideoOutput {
    fun create(context: Context): MediaStoreOutput {
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "DriveRecorder_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DriveRecorder")
        }

        val resolver = context.contentResolver
        val uri = requireNotNull(
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ) { "Failed to create MediaStore video uri" }

        val pfd = requireNotNull(
            resolver.openFileDescriptor(uri, "w")
        ) { "Failed to open ParcelFileDescriptor for $uri" }

        return MediaStoreOutput(uri, pfd)
    }
}
