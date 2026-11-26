package com.olyxit.mellow

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

expect fun currentPlatformName(): String

private val MellowLightColors = lightColorScheme(
    primary = Color(0xFF5D7A68),
    background = Color(0xFFFAF8F5),
    surface = Color(0xFFFAF8F5),
    onBackground = Color(0xFF262A27),
    onSurface = Color(0xFF262A27)
)

@Composable
fun App() {
    MaterialTheme(colorScheme = MellowLightColors) {
        Scaffold { innerPadding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                DebugHarness()
            }
        }
    }
}
