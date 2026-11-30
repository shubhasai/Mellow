package com.olyxit.mellow.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.olyxit.mellow.resources.Res
import com.olyxit.mellow.resources.newsreader_italic
import com.olyxit.mellow.resources.newsreader_medium
import com.olyxit.mellow.resources.newsreader_regular
import com.olyxit.mellow.resources.plus_jakarta_sans_medium
import com.olyxit.mellow.resources.plus_jakarta_sans_regular
import com.olyxit.mellow.resources.plus_jakarta_sans_semibold
import org.jetbrains.compose.resources.Font

/** The palette from the Stitch mocks. Use these; do not hard-code colours in screens. */
object MellowColors {
    val Sage = Color(0xFF5D7A68)
    val SageDeep = Color(0xFF456150)
    val SageWash = Color(0x145D7A68)
    val Amber = Color(0xFFE5B869)
    val AmberText = Color(0xFF966A1F)
    val AmberWash = Color(0x26E5B869)

    /** Headlines and primary text. */
    val Ink = Color(0xFF1C1917)
    /** Icons. */
    val InkSoft = Color(0xFF44403C)
    /** Small labels above a title. */
    val Label = Color(0xFF57534E)
    /** Secondary lines under a title, placeholders. */
    val Muted = Color(0xFF78716C)

    val Cream = Color(0xFFFAF8F5)
    val Linen = Color(0xFFF4EEE7)
    val Hairline = Color(0xFFD9E2DC)
    val Error = Color(0xFFBA1A1A)

    // Glass. There is no backdrop blur, so the fills are more opaque than in the mocks.
    /** Pills, round buttons, cards floating on the scene. */
    val Glass = Color(0xBDFFFFFF)
    /** The big sheet. */
    val GlassSheet = Color(0xB8FAF8F5)
    /** Speech bubble, menus: nearly solid. */
    val GlassStrong = Color(0xEBFFFFFF)
    /** Inset wells inside a sheet: fields, set pills, action circles. */
    val Well = Color(0xC7FFFFFF)
    val GlassBorder = Color(0x8CFFFFFF)
    val Handle = Color(0x331C1917)
    val Scrim = Color(0x591C1917)

    // Milo's room: the drawn scene before sign-in, where only Milo appears (see MiloRoom).
    val RoomWallTop = Color(0xFFF1E4CF)
    val RoomWallBottom = Color(0xFFEDDCC3)
    val RoomFloorTop = Color(0xFFDDBD94)
    val RoomFloorBottom = Color(0xFFD2AD81)
    /** The shaft of window light across the wall. */
    val RoomSunlight = Color(0xBFFFF4D6)
    /** The thin light line where the wall meets the floor. */
    val RoomSkirting = Color(0x59FFFFFF)

    // Milo, drawn full-body.
    val MiloLight = Color(0xFFA9C2AE)
    val MiloBody = Color(0xFF7F9E88)
    val MiloShade = Color(0xFF5B7865)
    val MiloFeet = Color(0xFF587461)
    val MiloFeatures = Color(0xFF2F4437)
    val MiloCheek = Color(0xD9E7A9A0)
    val MiloGloss = Color(0x33FFFFFF)
    val MiloShadow = Color(0x574A341E)
}

/** The type scale as drawn in the mocks (not Material's). */
data class MellowType(
    /** Home headline. Newsreader 34/40. */
    val display: TextStyle,
    /** Sheet headline. Newsreader 28/34. */
    val headline: TextStyle,
    /** Smaller serif heading. Newsreader 22/28. */
    val headlineSmall: TextStyle,
    /** Card title. 18/26 semibold. */
    val title: TextStyle,
    /** List row title. 16/22 medium. */
    val rowTitle: TextStyle,
    /** Input text and bar placeholder. 15/22. */
    val bodyLarge: TextStyle,
    /** Default text. 14/20. */
    val body: TextStyle,
    /** Bubble text. 13/18. */
    val bodySmall: TextStyle,
    /** Buttons. 16/22 medium. */
    val button: TextStyle,
    /** Links and emphasised body. 14/20 medium. */
    val link: TextStyle,
    /** Kicker above a title, section names, pills. 12/16 medium. */
    val label: TextStyle,
    val serif: FontFamily,
    val sans: FontFamily
)

private val LocalMellowType = staticCompositionLocalOf<MellowType> { error("MellowTheme is missing") }

object MellowTheme {
    val type: MellowType
        @Composable @ReadOnlyComposable get() = LocalMellowType.current
}

@Composable
fun MellowTheme(content: @Composable () -> Unit) {
    val serif = FontFamily(
        Font(Res.font.newsreader_regular, FontWeight.Normal),
        Font(Res.font.newsreader_medium, FontWeight.Medium),
        Font(Res.font.newsreader_italic, FontWeight.Normal, FontStyle.Italic)
    )
    val sans = FontFamily(
        Font(Res.font.plus_jakarta_sans_regular, FontWeight.Normal),
        Font(Res.font.plus_jakarta_sans_medium, FontWeight.Medium),
        Font(Res.font.plus_jakarta_sans_semibold, FontWeight.SemiBold)
    )
    val ink = MellowColors.Ink
    fun serif(size: Int, line: Int) =
        TextStyle(fontFamily = serif, fontWeight = FontWeight.Normal, fontSize = size.sp, lineHeight = line.sp, color = ink)
    fun sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, color: Color = ink) =
        TextStyle(fontFamily = sans, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, color = color)

    val type = MellowType(
        display = serif(34, 40),
        headline = serif(28, 34),
        headlineSmall = serif(22, 28),
        title = sans(18, 26, FontWeight.SemiBold),
        rowTitle = sans(16, 22, FontWeight.Medium),
        bodyLarge = sans(15, 22),
        body = sans(14, 20),
        bodySmall = sans(13, 18),
        button = sans(16, 22, FontWeight.Medium),
        link = sans(14, 20, FontWeight.Medium, MellowColors.Label),
        label = sans(12, 16, FontWeight.Medium, MellowColors.Label),
        serif = serif,
        sans = sans
    )
    val scheme = lightColorScheme(
        primary = MellowColors.Sage,
        onPrimary = Color.White,
        secondary = MellowColors.Amber,
        background = MellowColors.Cream,
        surface = MellowColors.Cream,
        onBackground = ink,
        onSurface = ink,
        error = MellowColors.Error,
        // Material pieces we do use (the date and time pickers) pick these up.
        primaryContainer = MellowColors.Hairline,
        onPrimaryContainer = ink,
        secondaryContainer = MellowColors.Hairline,
        onSecondaryContainer = ink,
        tertiaryContainer = MellowColors.Hairline,
        onTertiaryContainer = ink,
        surfaceVariant = MellowColors.Linen,
        onSurfaceVariant = MellowColors.Label,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = MellowColors.Cream,
        surfaceContainer = MellowColors.Cream,
        surfaceContainerHigh = MellowColors.Cream,
        surfaceContainerHighest = MellowColors.Linen,
        surfaceTint = MellowColors.Sage,
        outline = MellowColors.Muted,
        outlineVariant = MellowColors.Hairline
    )
    CompositionLocalProvider(LocalMellowType provides type) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
