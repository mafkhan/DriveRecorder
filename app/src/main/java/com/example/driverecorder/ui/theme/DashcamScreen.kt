package com.example.driverecorder.ui

import android.content.Context
import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.driverecorder.camera.Camera2Controller
import com.example.driverecorder.gl.DashcamRenderer
import com.example.driverecorder.location.LocationTracker
import com.example.driverecorder.video.DashcamRecorder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private fun TextureView.doOnReady(action: () -> Unit) {
    if (width > 0 && height > 0) {
        action()
    } else {
        viewTreeObserver.addOnGlobalLayoutListener(
            object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (width > 0 && height > 0) {
                        viewTreeObserver.removeOnGlobalLayoutListener(this)
                        action()
                    }
                }
            }
        )
    }
}




@Composable
fun DashcamScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    camera2Controller: Camera2Controller,
    renderer: DashcamRenderer,
    modifier: Modifier = Modifier
) {
    // ---------- REMEMBER ----------
    val textureView = remember { TextureView(context) }
    val recorder = remember { DashcamRecorder(context, renderer) }
    val locationTracker = remember { LocationTracker(context) }

    var isRecording by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(0f) }
    var distance by remember { mutableStateOf(0f) }

    // ---------- LIFECYCLE ----------
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    textureView.doOnReady {

                        // ✅ 1. START RENDERER (creates EGL + SurfaceTexture)
                        renderer.start(textureView)
// Landscape: most back cameras need a 90° correction
                        renderer.setPreviewTransform(rotationDegrees = 90, mirrorHorizontally = true)

                        // ✅ 2. When GL is ready, THEN start camera
                        renderer.setOnGlReady {

                            // Bind camera (opens device & creates session)
                            camera2Controller.bind(renderer)

                            // Use REAL camera preview size
                            val size = camera2Controller.getPreviewSize()

                            // Set SurfaceTexture buffer size BEFORE frames arrive
                            renderer.setCameraBufferSize(size.width, size.height)
                        }
                    }
                }



                Lifecycle.Event.ON_STOP -> {
                    if (isRecording) {
                        locationTracker.stop()
                        recorder.stop()
                        isRecording = false
                    }
                    camera2Controller.unbind()
                    renderer.stop()
                }

                else -> Unit   // ✅ REQUIRED for exhaustiveness
            }

        }

        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (isRecording) {
                locationTracker.stop()
                recorder.stop()
            }
            camera2Controller.unbind()
            renderer.stop()
        }
    }

    // ---------- GPS COLLECTION (VALID PLACE) ----------
    LaunchedEffect(Unit) {
        locationTracker.speedKmh.collectLatest {
            speed = it
            renderer.updateOverlayText(speed, distance)
        }
    }

    LaunchedEffect(Unit) {
        locationTracker.distanceKm.collectLatest {
            distance = it
            renderer.updateOverlayText(speed, distance)
        }
    }

    // ---------- ENCODER DRAIN LOOP ----------
    LaunchedEffect(isRecording) {
        while (isRecording) {
            recorder.drain()
            delay(50)
        }
    }

    // ---------- UI ----------
    Box(modifier = modifier) {

        AndroidView(
            factory = { textureView },
            modifier = Modifier.fillMaxSize()
        )

        Button(
            onClick = {
                if (!isRecording) {
                    locationTracker.reset()
                    locationTracker.start()

                    val w = 1920
                    val h = 1080
                    recorder.start(w, h)

                    isRecording = true
                } else {
                    locationTracker.stop()
                    recorder.stop()
                    isRecording = false
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(24.dp)
        ) {
            Text(if (isRecording) "Stop" else "Record")
        }
    }
}
