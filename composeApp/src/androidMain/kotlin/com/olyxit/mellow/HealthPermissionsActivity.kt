package com.olyxit.mellow

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/**
 * What Health Connect shows when someone taps "Read privacy policy" or asks why Mellow wants
 * access: what is read, what it is used for, and where it stays.
 */
class HealthPermissionsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MellowTheme {
                HealthPermissionsScreen(onDone = { finish() })
            }
        }
    }
}

@Composable
private fun HealthPermissionsScreen(onDone: () -> Unit) {
    val type = MellowTheme.type
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MellowColors.Cream)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Column(modifier = Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Health Connect", style = type.label)
            Text("What Mellow reads", style = type.headline)
            Text(
                "Mellow only reads. It never writes to Health Connect or changes anything there.",
                style = type.bodyLarge
            )
            Section(
                "What it reads",
                "Steps, active calories, sleep and weight, from the last few weeks. Nothing else."
            )
            Section(
                "What it is for",
                "To fill in the tasks you connect to Health Connect, hour by hour for steps and calories, and once a day for sleep and weight, " +
                    "so you do not have to type them in."
            )
            Section(
                "Where it stays",
                "Readings stay on this device. They are only sent to your Mellow account if you turn on " +
                    "“Share health readings across devices” in Mellow’s Settings, and you can turn that off again at any time."
            )
            Section(
                "Changing your mind",
                "You can allow or remove any of these in Health Connect → App permissions → Mellow. " +
                    "Tasks already filled in keep what was read."
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MellowColors.Sage)
            ) {
                Text("Done", style = type.button.copy(color = androidx.compose.ui.graphics.Color.White))
            }
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MellowTheme.type.rowTitle)
        Text(body, style = MellowTheme.type.body.copy(color = MellowColors.InkSoft))
    }
}
