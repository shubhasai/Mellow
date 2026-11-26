package com.olyxit.mellow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.MellowInfo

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
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = MellowInfo.APP_NAME,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "${MellowInfo.MASCOT_NAME} is ready (Phase 0 scaffold)",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        text = "${MellowInfo.PACKAGE_ID} · ${currentPlatformName()}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }
        }
    }
}
