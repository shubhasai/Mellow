package com.olyxit.mellow.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.resources.Res
import com.olyxit.mellow.resources.scene_bedroom
import com.olyxit.mellow.resources.scene_bedroom_wide
import com.olyxit.mellow.resources.scene_club
import com.olyxit.mellow.resources.scene_club_wide
import com.olyxit.mellow.resources.scene_gym
import com.olyxit.mellow.resources.scene_gym_wide
import com.olyxit.mellow.resources.scene_home
import com.olyxit.mellow.resources.scene_home_wide
import com.olyxit.mellow.resources.scene_office
import com.olyxit.mellow.resources.scene_office_wide
import com.olyxit.mellow.resources.scene_outdoor
import com.olyxit.mellow.resources.scene_outdoor_wide
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/**
 * The six clay scenes. The character and Milo stand in the middle third of each.
 *
 * The other values describe the landscape image ([wide], 1376 x 768), measured on the image, as
 * fractions of its width and height: [focusX] is the middle of the character and Milo together,
 * [miloX] the middle of Milo's head and [miloTop] the top of it.
 */
enum class Scene(
    val image: DrawableResource,
    /** The landscape version, for wide windows. */
    val wide: DrawableResource,
    val focusX: Float,
    val miloX: Float,
    val miloTop: Float
) {
    HOME(Res.drawable.scene_home, Res.drawable.scene_home_wide, focusX = 0.305f, miloX = 0.243f, miloTop = 0.694f),
    GYM(Res.drawable.scene_gym, Res.drawable.scene_gym_wide, focusX = 0.34f, miloX = 0.378f, miloTop = 0.681f),
    BEDROOM(Res.drawable.scene_bedroom, Res.drawable.scene_bedroom_wide, focusX = 0.383f, miloX = 0.448f, miloTop = 0.703f),
    OFFICE(Res.drawable.scene_office, Res.drawable.scene_office_wide, focusX = 0.383f, miloX = 0.448f, miloTop = 0.703f),
    OUTDOOR(Res.drawable.scene_outdoor, Res.drawable.scene_outdoor_wide, focusX = 0.41f, miloX = 0.455f, miloTop = 0.690f),
    CLUB(Res.drawable.scene_club, Res.drawable.scene_club_wide, focusX = 0.30f, miloX = 0.361f, miloTop = 0.700f)
}

/** Pixel size of the landscape scene images. */
private const val WIDE_IMAGE_W = 1376f
private const val WIDE_IMAGE_H = 768f
/** Height, as a fraction of the image, kept at the middle of the window: between the head and the feet. */
private const val WIDE_FOCUS_Y = 0.52f

/**
 * Where a landscape scene image lands in a box: it covers the box (like [ContentScale.Crop])
 * at [scale], with its top-left corner at ([left], [top]) in the box's pixels.
 */
class SceneFit(val scale: Float, val left: Float, val top: Float) {
    /** A width given as a fraction of the image's width, in the box's pixels. */
    fun spanX(fraction: Float): Float = fraction * WIDE_IMAGE_W * scale

    /** A point of the image, given as fractions of its width and height, in the box's pixels. */
    fun toBox(fx: Float, fy: Float): Offset = Offset(left + fx * WIDE_IMAGE_W * scale, top + fy * WIDE_IMAGE_H * scale)
}

/**
 * How [scene]'s landscape image is placed in a [boxWidth] x [boxHeight] box (pixels) so the
 * character and Milo stand in the middle of the first [sceneWidth] pixels (column A), as far as
 * the image allows without leaving a gap at an edge. The one place this is worked out: the
 * scene and anything anchored to it (Milo's bubble) both use it.
 */
fun wideSceneFit(scene: Scene, boxWidth: Float, boxHeight: Float, sceneWidth: Float): SceneFit {
    val scale = max(boxWidth / WIDE_IMAGE_W, boxHeight / WIDE_IMAGE_H)
    val w = WIDE_IMAGE_W * scale
    val h = WIDE_IMAGE_H * scale
    val left = (sceneWidth / 2f - scene.focusX * w).coerceIn(minOf(0f, boxWidth - w), 0f)
    val top = (boxHeight / 2f - WIDE_FOCUS_Y * h).coerceIn(minOf(0f, boxHeight - h), 0f)
    return SceneFit(scale, left, top)
}

/**
 * True on wide windows (web, tablets in landscape): the two-column layout, see [WideMetrics].
 */
val LocalWideLayout = compositionLocalOf { false }

/**
 * The scene, filling its parent. Home shows it as it is; sheet screens zoom in and slide it
 * up so the character stays visible above the sheet.
 */
@Composable
fun SceneBackground(scene: Scene, modifier: Modifier = Modifier, zoom: Float = 1f, shiftY: Dp = 0.dp) {
    if (LocalWideLayout.current) {
        // The landscape scene fills the window; the character and Milo stand in the middle of
        // column A, left of the panel, and the calm right of the image sits behind the panel.
        BoxWithConstraints(modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val sceneWidth = with(density) { WideMetrics.sceneColumnWidth(maxWidth).toPx() }
            val fit = wideSceneFit(scene, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), sceneWidth)
            Image(
                painter = painterResource(scene.wide),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = { _, _, _ -> IntOffset(fit.left.roundToInt(), fit.top.roundToInt()) },
                modifier = Modifier.fillMaxSize()
            )
        }
        return
    }
    Image(
        painter = painterResource(scene.image),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = Alignment.TopCenter,
        modifier = modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(0.5f, 0f)
            scaleX = zoom
            scaleY = zoom
            translationY = shiftY.toPx()
        }
    )
}

/**
 * Places [content] (Milo's speech bubble) beside Milo's head in [scene] on a wide window: up and
 * to the left of it, over the wall and window rather than the character (who stands to Milo's
 * right), so the bubble's square bottom-right corner points down at Milo, wherever the image
 * lands for this window size. When there is no room on the left it goes up and to the right;
 * [content] is told which (true: the tail is the bottom-right corner). It fills its parent, which must be the same box as the
 * [SceneBackground]. The bubble is kept inside column A, at least [minTop] from the top.
 */
@Composable
fun BubbleBesideMilo(scene: Scene, minTop: Dp, maxBubbleWidth: Dp = 260.dp, content: @Composable (tailEnd: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val boxWidth = constraints.maxWidth.toFloat()
        val boxHeight = constraints.maxHeight.toFloat()
        val sceneWidth = with(density) { WideMetrics.sceneColumnWidth(maxWidth).toPx() }
        val fit = wideSceneFit(scene, boxWidth, boxHeight, sceneWidth)
        val head = fit.toBox(scene.miloX, scene.miloTop)
        val margin = with(density) { 16.dp.toPx() }
        // Up-left of Milo when a bubble of a comfortable width fits there (narrower than
        // [maxBubbleWidth] if need be); otherwise up-right.
        val roomLeft = head.x - fit.spanX(0.012f) - margin
        val onLeft = roomLeft >= with(density) { 190.dp.toPx() }
        val widest = with(density) { maxBubbleWidth.toPx() }.let { if (onLeft) minOf(it, roomLeft) else it }
        Layout({ content(onLeft) }) { measurables, _ ->
            val bubble = measurables.first().measure(Constraints(maxWidth = minOf(widest, sceneWidth - 2 * margin).toInt().coerceAtLeast(0)))
            // The tail corner sits just over the near half of Milo's head.
            val wantX = if (onLeft) head.x - fit.spanX(0.012f) - bubble.width else head.x + fit.spanX(0.012f)
            val wantY = head.y - 6.dp.toPx() - bubble.height
            val x = wantX.coerceAtMost(sceneWidth - margin - bubble.width).coerceAtLeast(margin)
            val y = wantY.coerceAtMost(boxHeight - margin - bubble.height).coerceAtLeast(minTop.toPx())
            layout(constraints.maxWidth, constraints.maxHeight) { bubble.place(x.roundToInt(), y.roundToInt()) }
        }
    }
}

/**
 * Picks the scene for a target from its data source and tags, looking up the parents when the
 * target itself says nothing. Rules only for now; later Milo tags a scene when it creates a target.
 */
fun sceneFor(target: Target?, evaluator: TargetEvaluator): Scene {
    var t = target
    var guard = 0
    while (t != null && guard++ < 8) {
        sceneOf(t)?.let { return it }
        t = t.parentId?.let(evaluator::target)
    }
    return Scene.HOME
}

private fun sceneOf(t: Target): Scene? {
    when (t.dataSource) {
        DataSource.HEALTH_SLEEP, DataSource.HEALTH_MINDFUL -> return Scene.BEDROOM
        DataSource.HEALTH_STEPS, DataSource.HEALTH_DISTANCE -> return Scene.OUTDOOR
        DataSource.HEALTH_EXERCISE_MINS, DataSource.HEALTH_CALORIES -> return Scene.GYM
        else -> Unit
    }
    val words = (t.tags + t.title).joinToString(" ").lowercase()
    fun has(vararg keys: String) = keys.any { it in words }
    return when {
        has("sleep", "bed", "wind down", "meditat") -> Scene.BEDROOM
        has("walk", "run", "steps", "cycle", "hike", "outdoor") -> Scene.OUTDOOR
        has("gym", "fitness", "workout", "lift", "exercise", "yoga") -> Scene.GYM
        has("study", "work", "career", "finance", "budget", "bill", "learn", "read", "code") -> Scene.OFFICE
        has("social", "friends", "family", "party", "music", "club") -> Scene.CLUB
        else -> null
    }
}
