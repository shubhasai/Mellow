package com.olyxit.mellow

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

actual fun currentPlatformName(): String = "Android"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        AndroidServices.init(applicationContext)
        AndroidServices.attach(this)
        AndroidHealthConnect.register(this)
        AndroidPhotoPicker.register(this)
        AndroidPermissions.register(this)
        setContent {
            App()
        }
    }
}
