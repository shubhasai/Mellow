package com.olyxit.mellow.ui.target

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.components.FieldShape
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SecondaryButton
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/** Calm empty state when the target or entry no longer exists. */
@Composable
internal fun TargetGone(title: String = "This one is gone", subtitle: String = "It may have been deleted or undone.") {
    val nav = LocalNavigator.current
    SceneSheetScaffold(Scene.HOME, showMilo = false) {
        SheetHeader(title = title, subtitle = subtitle)
        SecondaryButton("Go back", onClick = { nav.pop() })
    }
}

/** The field-like row that starts adding something: "Add a part…". */
@Composable
internal fun TargetAddRow(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(FieldShape)
            .background(MellowColors.Well)
            .quietClickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted), modifier = Modifier.weight(1f))
        Icon(MellowIcons.Plus, null, tint = MellowColors.Sage, modifier = Modifier.size(20.dp))
    }
}

/** A grid of rounded pills, three to a row, like the sets in the mocks. */
@Composable
internal fun TargetPillGrid(labels: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        labels.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, onClick) ->
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(FieldShape)
                            .background(MellowColors.Well)
                            .quietClickable(onClick = onClick)
                            .padding(horizontal = 4.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, style = MellowTheme.type.link.copy(color = MellowColors.Ink), textAlign = TextAlign.Center, maxLines = 1)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** The big amount input: currency before the number, any other unit after it. */
@Composable
internal fun LogEntryNumberField(value: String, onValueChange: (String) -> Unit, unit: String, allowNegative: Boolean, modifier: Modifier = Modifier) {
    val style = MellowTheme.type.display
    val currency = TargetCopy.isCurrency(unit)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .clip(FieldShape)
            .background(MellowColors.Well)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (currency) Text(unit, style = style.copy(color = MellowColors.Muted))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("0", style = style.copy(color = MellowColors.Muted))
            BasicTextField(
                value = value,
                onValueChange = { raw ->
                    val cleaned = raw.filterIndexed { i, ch -> ch.isDigit() || ch == '.' || ch == ',' || (allowNegative && ch == '-' && i == 0) }
                    onValueChange(cleaned)
                },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(MellowColors.Sage),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (!currency && unit.isNotBlank()) Text(unit, style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted))
    }
}
