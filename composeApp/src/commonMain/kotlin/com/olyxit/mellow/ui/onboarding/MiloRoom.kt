package com.olyxit.mellow.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import com.olyxit.mellow.resources.Res
import com.olyxit.mellow.resources.scene_milo
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.components.LocalWideLayout
import com.olyxit.mellow.ui.components.SpeechBubble
import com.olyxit.mellow.ui.components.WideMetrics
import com.olyxit.mellow.ui.theme.MellowColors
import kotlin.math.roundToInt

/** Milo's drawing is 200 x 190 units: the body, its feet and the shadow under it. */
private const val MILO_W = 200f
private const val MILO_H = 190f

// Where Milo sits in scene_milo.jpg (768 x 1376), as fractions of the picture.
private const val SCENE_ASPECT = 768f / 1376f
private const val SCENE_MILO_CENTER_X = 0.505f
private const val SCENE_MILO_FEET_Y = 0.759f
private const val SCENE_MILO_HEIGHT = 0.1525f
private const val SCENE_MILO_WIDTH = 0.29f

/**
 * The room shown before sign-in: a warm wall and floor with only Milo in it (the person appears
 * after sign-in, in the photo scenes). [bubble] is what Milo says beside it, if anything.
 *
 * On phones this is the clay picture of Milo alone in the room, moved and scaled so Milo sits
 * just above the sheet, whose top is [sheetTop] below the safe area (as passed to
 * SceneSheetScaffold). On wide windows, which the portrait picture cannot fill sharply, the room
 * is drawn and Milo stands in the middle of column A, left of the panel.
 */
@Composable
fun MiloRoom(bubble: String?, sheetTop: Dp) {
    val insetTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val wide = LocalWideLayout.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        // Milo's height, where its feet are, and how wide the area it stands in is.
        val miloH: Dp
        val feetY: Dp
        val areaWidth: Dp
        if (wide) {
            areaWidth = WideMetrics.sceneColumnWidth(width)
            miloH = (height * 0.3f).coerceIn(150.dp, 260.dp)
            feetY = height * 0.66f
        } else {
            areaWidth = width
            // Room for Milo between the top bar (about 56 dp) and the sheet.
            val room = sheetTop - 56.dp - 14.dp
            miloH = (room * 0.92f).coerceIn(96.dp, 230.dp)
            feetY = insetTop + sheetTop - 14.dp
        }
        val miloW = miloH * (MILO_W / MILO_H)
        // The floor starts a little above Milo's feet, so it stands on it.
        val floorY = feetY - miloH * 0.13f
        val miloX = when {
            wide -> (areaWidth - miloW) / 2
            bubble != null -> 20.dp
            else -> (width - miloW) / 2
        }
        val miloY = feetY - miloH

        RoomBackdrop(floorY)
        // The picture, sized so its Milo is [miloH] tall but never smaller than the screen, and
        // placed so that Milo's feet land on [feetY]; it never leaves a gap at the top or sides.
        val sceneH = maxOf(miloH / SCENE_MILO_HEIGHT, height, width / SCENE_ASPECT)
        val sceneW = sceneH * SCENE_ASPECT
        val sceneMiloW = sceneW * SCENE_MILO_WIDTH
        val sceneMiloH = sceneH * SCENE_MILO_HEIGHT
        val wantCenterX = if (bubble != null) width * 0.36f else width / 2
        val sceneLeft = (wantCenterX - sceneW * SCENE_MILO_CENTER_X).coerceIn(width - sceneW, 0.dp)
        // No gap at the top; below the picture (always under the sheet) the drawn floor carries on.
        val sceneTop = (feetY - sceneH * SCENE_MILO_FEET_Y).coerceAtMost(0.dp)
        // Where Milo ends up, for placing the bubble beside it.
        val shownMiloX = if (wide) miloX else sceneLeft + sceneW * SCENE_MILO_CENTER_X - sceneMiloW / 2
        val shownMiloY = if (wide) miloY else sceneTop + sceneH * SCENE_MILO_FEET_Y - sceneMiloH
        val shownMiloW = if (wide) miloW else sceneMiloW
        val shownMiloH = if (wide) miloH else sceneMiloH
        Layout(
            content = {
                if (wide) {
                    MiloFigure(Modifier)
                } else {
                    Image(painterResource(Res.drawable.scene_milo), contentDescription = null, contentScale = ContentScale.FillBounds)
                }
                if (bubble != null) Box { SpeechBubble(bubble) }
            }
        ) { measurables, constraints ->
            val miloPx = if (wide) {
                measurables[0].measure(Constraints.fixed(miloW.roundToPx(), miloH.roundToPx()))
            } else {
                measurables[0].measure(Constraints.fixed(sceneW.roundToPx(), sceneH.roundToPx()))
            }
            val margin = 16.dp.roundToPx()
            val x0 = shownMiloX.roundToPx()
            val y0 = shownMiloY.roundToPx()
            val bubblePlaceable = measurables.getOrNull(1)?.let { m ->
                // Up and to the right of Milo's head, inside the area Milo stands in.
                val left = x0 + (shownMiloW * 0.72f).roundToPx()
                val maxW = (areaWidth.roundToPx() - margin - left).coerceAtLeast(0)
                m.measure(Constraints(maxWidth = maxW)) to left
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                if (wide) miloPx.place(x0, y0) else miloPx.place(sceneLeft.roundToPx(), sceneTop.roundToPx())
                bubblePlaceable?.let { (b, left) ->
                    val minTop = (insetTop + 60.dp).roundToPx()
                    val top = (y0 + (shownMiloH * 0.3f).roundToPx() - b.height).coerceAtLeast(minTop)
                    b.place(left, top)
                }
            }
        }
    }
}

/** The wall, the floor, the light line between them and a soft shaft of window light. */
@Composable
private fun RoomBackdrop(floorY: Dp) {
    Canvas(Modifier.fillMaxSize()) {
        val floor = floorY.toPx().coerceIn(0f, size.height)
        drawRect(
            Brush.verticalGradient(listOf(MellowColors.RoomWallTop, MellowColors.RoomWallBottom), endY = floor),
            size = Size(size.width, floor)
        )
        drawRect(
            Brush.verticalGradient(listOf(MellowColors.RoomFloorTop, MellowColors.RoomFloorBottom), startY = floor, endY = size.height),
            topLeft = Offset(0f, floor),
            size = Size(size.width, size.height - floor)
        )
        drawRect(MellowColors.RoomSkirting, topLeft = Offset(0f, floor - 5.dp.toPx()), size = Size(size.width, 5.dp.toPx()))
        val shaftWidth = minOf(size.width * 0.7f, 360.dp.toPx())
        val shaft = Path().apply {
            moveTo(-0.15f * shaftWidth, 0f)
            lineTo(0.85f * shaftWidth, 0f)
            lineTo(0.45f * shaftWidth, floor)
            lineTo(-0.55f * shaftWidth, floor)
            close()
        }
        drawPath(
            shaft,
            Brush.linearGradient(
                0f to MellowColors.RoomSunlight,
                0.62f to Color.Transparent,
                start = Offset(0f, 0f),
                end = Offset(shaftWidth, floor * 0.45f)
            )
        )
    }
}

/** Milo, full body: the sage pebble with closed smiling eyes, pink cheeks, feet and a shadow. */
@Composable
fun MiloFigure(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.width / MILO_W
        fun p(x: Float, y: Float) = Offset(x * u, y * u)

        // Shadow on the floor.
        scale(scaleX = 1f, scaleY = 13f / 92f, pivot = p(100f, 176f)) {
            drawCircle(
                Brush.radialGradient(listOf(MellowColors.MiloShadow, Color.Transparent), center = p(100f, 176f), radius = 92f * u),
                radius = 92f * u,
                center = p(100f, 176f)
            )
        }
        // Feet.
        drawOval(MellowColors.MiloFeet, topLeft = p(51f, 161f), size = Size(38f * u, 18f * u))
        drawOval(MellowColors.MiloFeet, topLeft = p(111f, 161f), size = Size(38f * u, 18f * u))
        // Body.
        val body = Path().apply {
            moveTo(100f * u, 14f * u)
            cubicTo(148f * u, 14f * u, 180f * u, 50f * u, 180f * u, 100f * u)
            cubicTo(180f * u, 146f * u, 152f * u, 172f * u, 100f * u, 172f * u)
            cubicTo(48f * u, 172f * u, 20f * u, 146f * u, 20f * u, 100f * u)
            cubicTo(20f * u, 50f * u, 52f * u, 14f * u, 100f * u, 14f * u)
            close()
        }
        drawPath(
            body,
            Brush.radialGradient(
                0f to MellowColors.MiloLight,
                0.45f to MellowColors.MiloBody,
                1f to MellowColors.MiloShade,
                center = p(81f, 58f),
                radius = 127f * u
            )
        )
        // Gloss.
        rotate(-24f, pivot = p(74f, 52f)) {
            drawOval(MellowColors.MiloGloss, topLeft = p(48f, 37f), size = Size(52f * u, 30f * u))
        }
        // Eyes and smile.
        val eyes = Path().apply {
            moveTo(62f * u, 96f * u); quadraticTo(73f * u, 83f * u, 84f * u, 96f * u)
            moveTo(116f * u, 96f * u); quadraticTo(127f * u, 83f * u, 138f * u, 96f * u)
        }
        drawPath(eyes, MellowColors.MiloFeatures, style = Stroke(width = 5f * u, cap = StrokeCap.Round))
        val smile = Path().apply {
            moveTo(90f * u, 112f * u); quadraticTo(100f * u, 121f * u, 110f * u, 112f * u)
        }
        drawPath(smile, MellowColors.MiloFeatures, style = Stroke(width = 4f * u, cap = StrokeCap.Round))
        // Cheeks.
        drawOval(MellowColors.MiloCheek, topLeft = p(42f, 108f), size = Size(24f * u, 16f * u))
        drawOval(MellowColors.MiloCheek, topLeft = p(134f, 108f), size = Size(24f * u, 16f * u))
    }
}
