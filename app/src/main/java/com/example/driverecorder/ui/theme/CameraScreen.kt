package com.example.driverecorder.ui

import android.content.Context
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.driverecorder.location.LocationTracker
import com.example.driverecorder.video.VideoRecorder
import kotlinx.coroutines.flow.collectLatest

@Composable
fun CameraScreen(
    context: Context,
    videoRecorder: VideoRecorder
) {
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    val locationTracker = remember { LocationTracker(context) }

    var isRecording by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(0f) }
    var distance by remember { mutableStateOf(0f) }

    LaunchedEffect(Unit) {
        videoRecorder.startCamera(previewView)
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            locationTracker.reset()
            locationTracker.start()
        } else {
            locationTracker.stop()
        }
    }

    LaunchedEffect(Unit) {
        locationTracker.speedKmh.collectLatest { speed = it }
    }

    LaunchedEffect(Unit) {
        locationTracker.distanceKm.collectLatest { distance = it }
    }

    Box(modifier = Modifier.fillMaxSize()) {

        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // Overlay
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp)
                .background(Color.Black.copy(alpha = 0.5f))
                .padding(12.dp)
        ) {
            Text(
                text = "Speed: ${"%.1f".format(speed)} km/h",
                color = Color.White,
                fontSize = 18.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Distance: ${"%.2f".format(distance)} km",
                color = Color.White,
                fontSize = 18.sp
            )
        }

        Button(
            onClick = {
                if (isRecording) {
                    videoRecorder.stopRecording()
                } else {
                    videoRecorder.startRecording()
                }
                isRecording = !isRecording
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(24.dp)
        ) {
            Text(if (isRecording) "Stop" else "Record")
        }
    }
}
