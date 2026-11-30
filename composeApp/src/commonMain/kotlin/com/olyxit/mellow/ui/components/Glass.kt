package com.olyxit.mellow.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

val PillShape: Shape = CircleShape
val CardShape: Shape = RoundedCornerShape(24.dp)
val FieldShape: Shape = RoundedCornerShape(16.dp)
val SheetShape: Shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
val PanelShape: Shape = RoundedCornerShape(32.dp)

/**
 * The frosted-glass surface from the mocks: a translucent fill with a light border.
 * This is the one place glass is defined, so a real backdrop blur can be added here later.
 */
fun Modifier.glass(shape: Shape, fill: Color = MellowColors.Glass): Modifier =
    clip(shape).background(fill).border(1.dp, MellowColors.GlassBorder, shape)

/** Clickable without the Material ripple, which looks wrong on glass. */
@Composable
fun Modifier.quietClickable(enabled: Boolean = true, role: Role? = null, onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        role = role,
        onClick = onClick
    )

/** Small glass pill with a label, e.g. "Sunday morning". */
@Composable
fun GlassPill(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Text(
        text = text,
        style = MellowTheme.type.label.copy(color = MellowColors.Ink),
        modifier = modifier
            .glass(PillShape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/** Round 44 dp glass button holding one icon: back, menu, close. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MellowColors.InkSoft,
    fill: Color = MellowColors.Glass
) {
    Box(
        modifier = modifier.size(44.dp).glass(CircleShape, fill).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(20.dp))
    }
}

enum class CircleStyle {
    /** White well with a sage glyph: something to do. */
    Open,
    /** Solid sage with a white glyph: done. */
    Done,
    /** No fill, muted glyph: just a chevron. */
    Plain
}

/** The 40 dp round action at the end of a row or card: tick, plus, chevron, or a short text like "+1". */
@Composable
fun CircleAction(
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    text: String? = null,
    style: CircleStyle = CircleStyle.Open,
    size: Dp = 40.dp,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null
) {
    val fill = when (style) {
        CircleStyle.Open -> MellowColors.Well
        CircleStyle.Done -> MellowColors.Sage
        CircleStyle.Plain -> Color.Transparent
    }
    val tint = when (style) {
        CircleStyle.Open -> MellowColors.Sage
        CircleStyle.Done -> Color.White
        CircleStyle.Plain -> MellowColors.Muted
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(20.dp))
        if (text != null) Text(text, style = MellowTheme.type.bodyLarge.copy(color = tint, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
    }
}

/** Full-width sage pill, 52 dp (at most [WideMetrics.ButtonMaxWidth] on wide windows). One per screen at most. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Row(
        modifier = modifier
            .wideMaxWidth(WideMetrics.ButtonMaxWidth)
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(PillShape)
            .background(MellowColors.Sage)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MellowTheme.type.button.copy(color = Color.White))
    }
}

/** Full-width quiet pill: the second choice next to a [PrimaryButton]. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier = modifier
            .wideMaxWidth(WideMetrics.ButtonMaxWidth)
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(PillShape)
            .background(MellowColors.Well)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = MellowTheme.type.button)
    }
}

/** Small sage pill with an optional icon, e.g. "+ New". */
@Composable
fun SmallPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, filled: Boolean = true) {
    val content = if (filled) Color.White else MellowColors.Sage
    Row(
        modifier = modifier
            .clip(PillShape)
            .background(if (filled) MellowColors.Sage else MellowColors.Well)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (icon != null) 10.dp else 14.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) Icon(icon, null, tint = content, modifier = Modifier.size(18.dp))
        Text(text, style = MellowTheme.type.link.copy(color = content))
    }
}

/** A text link, as in the row of links at the bottom of a sheet. */
@Composable
fun TextLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = MellowColors.Label) {
    Text(
        text,
        style = MellowTheme.type.link.copy(color = color),
        modifier = modifier.clip(PillShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 12.dp)
    )
}

/** Centred row of [TextLink]s at the bottom of a sheet ("See the log", "Edit day"). */
@Composable
fun LinkRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** Section name inside a sheet: "Now", "This afternoon". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MellowTheme.type.label, modifier = modifier.padding(top = 10.dp))
}

/** The small label + serif headline + optional muted line at the top of a sheet. */
@Composable
fun SheetHeader(title: String, modifier: Modifier = Modifier, kicker: String? = null, subtitle: String? = null) {
    Column(modifier) {
        if (kicker != null) Text(kicker, style = MellowTheme.type.label)
        Text(title, style = MellowTheme.type.headline, modifier = Modifier.padding(top = 2.dp))
        if (subtitle != null) Text(subtitle, style = MellowTheme.type.body.copy(color = MellowColors.Muted), modifier = Modifier.padding(top = 4.dp))
    }
}

/** A list row: title, muted second line, and something at the end (usually a [CircleAction]). */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleStyle: TextStyle = MellowTheme.type.rowTitle,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.quietClickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MellowTheme.type.body.copy(color = MellowColors.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

/** A floating glass card on the scene (the Next card). [fill] changes the glass, e.g. inside a panel. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, fill: Color = MellowColors.Glass, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glass(CardShape, fill)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 20.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

/** A white inset well inside a sheet: holds a group of rows, a chart, a note. */
@Composable
fun Well(modifier: Modifier = Modifier, shape: Shape = CardShape, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().clip(shape).background(MellowColors.Well).padding(16.dp)) { content() }
}

/** Single-line (or multi-line) text field in a white well, 52 dp. */
@Composable
fun MellowField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    textStyle: TextStyle = MellowTheme.type.button.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
    trailing: (@Composable () -> Unit)? = null
) {
    // On a one-line field the return key reads "Done" and closes the keyboard.
    val focusManager = LocalFocusManager.current
    val plainAction = keyboardOptions.imeAction == ImeAction.Unspecified || keyboardOptions.imeAction == ImeAction.Default
    val options = if (singleLine && plainAction) keyboardOptions.copy(imeAction = ImeAction.Done) else keyboardOptions
    val actions = if (keyboardActions === KeyboardActions.Default) KeyboardActions(onDone = { focusManager.clearFocus() }) else keyboardActions
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = minLines,
        textStyle = textStyle,
        cursorBrush = SolidColor(MellowColors.Sage),
        keyboardOptions = options,
        keyboardActions = actions,
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .clip(FieldShape)
                    .background(MellowColors.Well)
                    .padding(horizontal = 16.dp, vertical = if (singleLine) 0.dp else 14.dp),
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top
            ) {
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = textStyle.copy(color = MellowColors.Muted))
                    inner()
                }
                trailing?.invoke()
            }
        }
    )
}

/** Two- or three-way switch, e.g. Week / Month. */
@Composable
fun <T> SegmentedSwitch(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.clip(PillShape).background(MellowColors.Well).padding(4.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Text(
                label,
                style = MellowTheme.type.link.copy(color = if (on) Color.White else MellowColors.Label),
                modifier = Modifier
                    .clip(PillShape)
                    .background(if (on) MellowColors.Sage else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(value) }
                    .padding(horizontal = 16.dp, vertical = 7.dp)
            )
        }
    }
}

/** A choice chip: selected is sage, unselected is a white well. */
@Composable
fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MellowTheme.type.link.copy(color = if (selected) Color.White else MellowColors.Ink),
        modifier = modifier
            .clip(PillShape)
            .background(if (selected) MellowColors.Sage else MellowColors.Well)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

/** Thin progress bar: sage on a hairline track; amber when [over]. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, over: Boolean = false) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(PillShape).background(MellowColors.Hairline)) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(PillShape)
                .background(if (over) MellowColors.Amber else MellowColors.Sage)
        )
    }
}

/** The grab handle at the top of a sheet. */
@Composable
fun SheetHandle(modifier: Modifier = Modifier) {
    Box(modifier.width(40.dp).height(4.dp).clip(PillShape).background(MellowColors.Handle))
}
