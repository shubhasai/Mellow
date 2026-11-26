package com.olyxit.mellow

import androidx.compose.ui.window.ComposeUIViewController

actual fun currentPlatformName(): String = "iOS"

fun MainViewController() = ComposeUIViewController { App() }
