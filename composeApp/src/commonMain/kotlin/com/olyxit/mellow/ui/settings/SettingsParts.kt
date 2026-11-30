package com.olyxit.mellow.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PillShape
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/**
 * One settings row: a title, a muted line under it, an optional [note] (the result of the last
 * action, in sage) and something at the end. With [onClick] and no [trailing] it shows a chevron.
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    note: String? = null,
    enabled: Boolean = true,
    /** The title's colour; [MellowColors.Error] for a row that destroys something. */
    color: Color = MellowColors.Ink,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .then(if (onClick != null) Modifier.quietClickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MellowTheme.type.rowTitle.copy(color = color))
            if (subtitle != null) Text(subtitle, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
            if (note != null) Text(note, style = MellowTheme.type.bodySmall.copy(color = MellowColors.SageDeep))
        }
        when {
            trailing != null -> trailing()
            onClick != null -> Icon(MellowIcons.ChevronRight, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp))
        }
    }
}

/** A short muted word at the end of a row, e.g. "Working…". */
@Composable
fun RowStatus(text: String) {
    Text(text, style = MellowTheme.type.label.copy(color = MellowColors.Muted))
}

/** The sage on/off switch. */
@Composable
fun SageSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val thumbOffset by animateDpAsState(if (checked) 22.dp else 2.dp)
    val track by animateColorAsState(if (checked) MellowColors.Sage else MellowColors.Hairline)
    Box(
        modifier = modifier
            .size(width = 48.dp, height = 28.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(PillShape)
            .background(track)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onValueChange = onCheckedChange
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.offset(x = thumbOffset).size(24.dp).clip(CircleShape).background(Color.White))
    }
}

/** One choice of several: title, one explaining sentence, and a round marker at the end. */
@Composable
fun ChoiceRow(title: String, description: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onSelect
            )
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MellowTheme.type.rowTitle)
            Text(description, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
        RadioMark(selected)
    }
}

@Composable
private fun RadioMark(selected: Boolean) {
    val ring by animateDpAsState(if (selected) 7.dp else 1.5.dp)
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(ring, if (selected) MellowColors.Sage else MellowColors.Muted, CircleShape)
    )
}
