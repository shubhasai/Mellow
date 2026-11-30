package com.olyxit.mellow.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The stroke icons used in the mocks (24 px grid, 1.8 stroke, round caps). Tint them with
 * `Icon(tint = …)`. To add one, pass the SVG path data to [strokeIcon].
 */
object MellowIcons {
    val Menu = strokeIcon("Menu", "M4 7h16M4 12h16M4 17h16")
    val Back = strokeIcon("Back", "M19 12H5M12 19l-7-7 7-7")
    val Forward = strokeIcon("Forward", "M5 12h14M12 5l7 7-7 7")
    val Close = strokeIcon("Close", "M18 6 6 18M6 6l12 12")
    val Plus = strokeIcon("Plus", "M12 5v14M5 12h14")
    val Minus = strokeIcon("Minus", "M5 12h14")
    val Check = strokeIcon("Check", "M20 6 9 17l-5-5")
    val ChevronRight = strokeIcon("ChevronRight", "m9 18 6-6-6-6")
    val ChevronUp = strokeIcon("ChevronUp", "m6 15 6-6 6 6")
    val ChevronDown = strokeIcon("ChevronDown", "m6 9 6 6 6-6")
    val Mic = strokeIcon("Mic", "M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z", "M19 10v2a7 7 0 0 1-14 0v-2", "M12 19v3")
    val Stop = strokeIcon("Stop", "M7 7h10v10H7z")
    val Send = strokeIcon("Send", "M12 19V5M5 12l7-7 7 7")
    val Search = strokeIcon("Search", "M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16Z", "m21 21-4.3-4.3")
    val Tasks = strokeIcon("Tasks", "M9 6h11M9 12h11M9 18h11", "M4 6h.01M4 12h.01M4 18h.01")
    val Bolt = strokeIcon("Bolt", "M13 2 4 14h7l-1 8 9-12h-7l1-8Z")
    val Target = strokeIcon("Target", "M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z", "M12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z")
    val Chart = strokeIcon("Chart", "M4 20V10M10 20V4M16 20v-7M22 20H2")
    val Settings = strokeIcon(
        "Settings",
        "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6Z",
        "M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1Z"
    )
    val Edit = strokeIcon("Edit", "M12 20h9", "M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z")
    val Trash = strokeIcon("Trash", "M3 6h18M8 6V4h8v2M19 6l-1 14H6L5 6M10 11v6M14 11v6")
    val Undo = strokeIcon("Undo", "M3 7v6h6", "M21 17a9 9 0 0 0-15-6.7L3 13")
    val Note = strokeIcon("Note", "M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9Z", "M14 3v6h6M8 13h8M8 17h5")
    val Link = strokeIcon("Link", "M10 13a5 5 0 0 0 7.5.5l3-3a5 5 0 0 0-7-7l-1.7 1.7", "M14 11a5 5 0 0 0-7.5-.5l-3 3a5 5 0 0 0 7 7l1.7-1.7")
    val Photo = strokeIcon("Photo", "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z", "M8.5 10a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3Z", "m21 15-5-5L5 21")
    val Clock = strokeIcon("Clock", "M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z", "M12 6v6l4 2")
    val Calendar = strokeIcon("Calendar", "M5 4h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z", "M16 2v4M8 2v4M3 10h18")
    val Pause = strokeIcon("Pause", "M8 5v14M16 5v14")
    val Play = strokeIcon("Play", "M6 4l14 8-14 8Z")
    val Person = strokeIcon("Person", "M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2", "M12 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z")
    val Cloud = strokeIcon("Cloud", "M18 10h-1.3A8 8 0 1 0 9 20h9a5 5 0 0 0 0-10Z")
    val Heart = strokeIcon("Heart", "M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21.2l7.8-7.7 1-1.1a5.5 5.5 0 0 0 0-7.8Z")
    val Bell = strokeIcon("Bell", "M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9", "M13.7 21a2 2 0 0 1-3.4 0")
    val Lock = strokeIcon("Lock", "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2Z", "M7 11V7a5 5 0 0 1 10 0v4")
    val Sparkle = strokeIcon("Sparkle", "M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9Z", "M19 15v4M17 17h4")
    val More = strokeIcon("More", "M12 13a1 1 0 1 0 0-2 1 1 0 0 0 0 2ZM19 13a1 1 0 1 0 0-2 1 1 0 0 0 0 2ZM5 13a1 1 0 1 0 0-2 1 1 0 0 0 0 2Z")
}

/** Builds a 24×24 stroke icon from one or more SVG path strings. */
fun strokeIcon(name: String, vararg paths: String): ImageVector {
    val builder = ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    paths.forEach { data ->
        builder.addPath(
            pathData = addPathNodes(data),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
    }
    return builder.build()
}
