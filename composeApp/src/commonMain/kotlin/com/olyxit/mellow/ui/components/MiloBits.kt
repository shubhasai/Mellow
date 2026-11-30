package com.olyxit.mellow.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/** Milo's face: a sage pebble with closed smiling eyes and pink cheeks. */
@Composable
fun MiloFace(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        drawCircle(Color(0xFF7C9A84), radius = 9f * u, center = Offset(12f * u, 13f * u))
        val eyes = Path().apply {
            moveTo(8f * u, 12f * u); quadraticTo(9.5f * u, 10.4f * u, 11f * u, 12f * u)
            moveTo(13f * u, 12f * u); quadraticTo(14.5f * u, 10.4f * u, 16f * u, 12f * u)
        }
        drawPath(eyes, Color(0xFF33473B), style = Stroke(width = 1.3f * u, cap = StrokeCap.Round))
        drawCircle(Color(0xFFE7A9A0), radius = 1.3f * u, center = Offset(7.6f * u, 15f * u))
        drawCircle(Color(0xFFE7A9A0), radius = 1.3f * u, center = Offset(16.4f * u, 15f * u))
    }
}

/** The floating Milo on every screen except Home and Today. */
@Composable
fun MiloFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(60.dp)
            .shadow(10.dp, CircleShape, ambientColor = Color(0x592D4034), spotColor = Color(0x592D4034))
            .clip(CircleShape)
            .background(Color.White)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Ask Milo" },
        contentAlignment = Alignment.Center
    ) {
        MiloFace()
    }
}

/** The closed "Tell Milo…" bar on Home and Today. Tapping it opens Milo; the mic starts voice. */
@Composable
fun MiloBar(onClick: () -> Unit, modifier: Modifier = Modifier, placeholder: String = "Tell Milo…", onMic: (() -> Unit)? = null) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .glass(PillShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 20.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(placeholder, style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted))
        if (onMic != null) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onMic), contentAlignment = Alignment.Center) {
                Icon(MellowIcons.Mic, "Speak to Milo", tint = MellowColors.Label, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Milo's thought, shown beside Milo in the scene, on glass. The tail corner points down-left at
 * Milo, or down-right with [tailEnd] (the bubble sits up and to the left of Milo).
 * Keep the text to a sentence or two.
 *
 * [fill] is the glass: the lighter [MellowColors.Glass] lets the scene show through. With [cloud]
 * it is a thought cloud ([CloudShape]) with no tail corner; beads join it to Milo instead.
 */
@Composable
fun SpeechBubble(
    text: String,
    modifier: Modifier = Modifier,
    primary: String? = null,
    onPrimary: () -> Unit = {},
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    tailEnd: Boolean = false,
    fill: Color = MellowColors.GlassStrong,
    cloud: Boolean = false
) {
    val shape = if (cloud) CloudShape else if (tailEnd) RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
    else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)
    Column(
        modifier
            .widthIn(max = if (LocalWideLayout.current) 260.dp else if (cloud) 228.dp else 200.dp)
            .glass(shape, fill)
            .padding(horizontal = if (cloud) 22.dp else 14.dp, vertical = if (cloud) 20.dp else 12.dp)
    ) {
        Text(text, style = MellowTheme.type.bodySmall)
        if (primary != null || secondary != null) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (primary != null) BubbleLink(primary, MellowColors.Sage, onPrimary)
                if (secondary != null) BubbleLink(secondary, MellowColors.Muted, onSecondary)
            }
        }
    }
}

@Composable
private fun BubbleLink(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        style = MellowTheme.type.bodySmall.copy(color = color, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
        // A link is one line: "Not now" must never break in two.
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.clip(PillShape).clickable(role = Role.Button, onClick = onClick).padding(end = 12.dp, top = 4.dp, bottom = 2.dp)
    )
}
