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
import com.olyxit.mellow.ui.components.AnimatedMilo
import com.olyxit.mellow.ui.components.LocalMiloEmotion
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
        // The picture is at least as wide as the screen, but when it is sized from the width the
        // rounding can leave it a hair narrower; the lower bound must never pass zero or coerceIn throws.
        val sceneLeft = (wantCenterX - sceneW * SCENE_MILO_CENTER_X).coerceIn(minOf(width - sceneW, 0.dp), 0.dp)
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

/** Milo, full body and moving, wearing the emotion of the moment (see [AnimatedMilo]). */
@Composable
fun MiloFigure(modifier: Modifier = Modifier) {
    AnimatedMilo(LocalMiloEmotion.current, modifier)
}
