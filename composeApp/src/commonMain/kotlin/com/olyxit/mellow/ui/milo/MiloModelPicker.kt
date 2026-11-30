package com.olyxit.mellow.ui.milo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.currentPlatform
import com.olyxit.mellow.isOnline
import com.olyxit.mellow.shared.ai.HybridRouter
import com.olyxit.mellow.shared.ai.InferenceMode
import com.olyxit.mellow.shared.ai.ModelChoice
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/** Short name for the header pill and the settings row. */
fun ModelChoice.label(): String = when (this) {
    ModelChoice.AUTO -> "Auto"
    ModelChoice.ON_DEVICE -> "This device"
    ModelChoice.CLOUD -> "Cloud"
}

/** What Auto would do right now: "this device" or "this device first, the cloud if needed". */
fun autoModelSummary(app: AppState): String {
    val mode = HybridRouter.decide(false, app.consent, isOnline(), currentPlatform(), app.milo.config, ModelChoice.AUTO).mode
    return if (mode == InferenceMode.PREFER_ON_DEVICE) "this device first, the cloud if it needs to" else "this device"
}

/** One honest sentence about the current choice, including what leaves the device. */
fun modelChoiceExplanation(app: AppState): String = when (app.modelChoice) {
    ModelChoice.AUTO -> "Auto picks for you. Right now: ${autoModelSummary(app)}."
    ModelChoice.ON_DEVICE -> "Milo answers on this device only. Nothing is sent anywhere, and bigger plans may be simpler."
    ModelChoice.CLOUD -> when {
        app.consent == CloudConsent.NEVER -> "Cloud is switched off in Milo's settings, so this can't be used until you allow it there."
        !isOnline() -> "You're offline, so the cloud model can't answer right now."
        else -> "Milo answers with the cloud model. Your message and the parts of your plans it needs are sent to Google's Gemini."
    }
}

/** Auto / This device / Cloud, with a line saying what the choice means. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MiloModelPicker(app: AppState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ModelChoice.entries.forEach { choice ->
                ChoiceChip(choice.label(), selected = app.modelChoice == choice, onClick = { app.modelChoice = choice })
            }
        }
        Text(modelChoiceExplanation(app), style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted))
    }
}
