package com.example.driverecorder

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.driverecorder.camera.Camera2Controller
import com.example.driverecorder.gl.DashcamRenderer
import com.example.driverecorder.ui.DashcamScreen

class MainActivity : ComponentActivity() {

    private lateinit var camera2Controller: Camera2Controller
    private lateinit var renderer: DashcamRenderer

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        )

        camera2Controller = Camera2Controller(this)
        renderer = DashcamRenderer()

        setContent {
            Surface(modifier = Modifier.fillMaxSize()) {
                DashcamScreen(
                    context = this,
                    lifecycleOwner = this,
                    camera2Controller = camera2Controller,
                    renderer = renderer,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
