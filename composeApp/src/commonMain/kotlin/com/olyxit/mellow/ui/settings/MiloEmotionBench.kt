package com.olyxit.mellow.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.components.AnimatedMilo
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.LocalMiloEmotion
import com.olyxit.mellow.ui.components.MILO_H
import com.olyxit.mellow.ui.components.MILO_W
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/**
 * Developer tools: Milo wearing each of its fixed emotions. Picking one holds it on Milo in
 * every scene until "By the day" hands the choice back to the rules.
 */
@Composable
fun MiloEmotionBench(app: AppState, modifier: Modifier = Modifier) {
    val showing = LocalMiloEmotion.current
    Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Room above and beside the drawing for the marks an emotion adds (z's, dots).
            AnimatedMilo(showing, Modifier.padding(top = 22.dp, end = 18.dp).size(width = 96.dp, height = 96.dp * (MILO_H / MILO_W)))
            Column {
                BasicText("Milo's emotions", style = MellowTheme.type.rowTitle)
                BasicText(
                    "${showing.name.lowercase().replaceFirstChar { it.uppercase() }} · ${showing.hint}",
                    style = MellowTheme.type.label.copy(color = MellowColors.InkSoft)
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChoiceChip("By the day", selected = app.miloMood == null, onClick = { app.showMood(null) })
            MiloEmotion.entries.forEach { emotion ->
                ChoiceChip(
                    emotion.name.lowercase().replaceFirstChar { it.uppercase() },
                    selected = app.miloMood == emotion,
                    onClick = { app.showMood(emotion, forMs = 0) }
                )
            }
        }
    }
}
