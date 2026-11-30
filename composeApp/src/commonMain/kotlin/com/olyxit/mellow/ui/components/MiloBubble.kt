package com.olyxit.mellow.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors

/**
 * How Milo's bubble arrives: it grows out of Milo's face. First a trail of two small glass
 * beads ([trail], 0..1), then the bubble opens from the corner nearest Milo ([open], 0..1, with
 * a soft overshoot). Afterwards the bubble floats a little ([drift], -1..1).
 */
@Stable
class BubbleMotion internal constructor(
    private val trailState: Animatable<Float, *>,
    private val openState: Animatable<Float, *>,
    private val driftState: () -> Float
) {
    val trail: Float get() = trailState.value
    val open: Float get() = openState.value
    val drift: Float get() = driftState()

    /** Scales and fades the bubble open from [origin], the point of it nearest Milo's face. */
    fun opening(origin: TransformOrigin): Modifier = Modifier.graphicsLayer {
        val p = open
        scaleX = 0.2f + 0.8f * p
        scaleY = 0.2f + 0.8f * p
        alpha = (p * 1.8f).coerceIn(0f, 1f)
        transformOrigin = origin
        translationY = drift * 2.dp.toPx() * p.coerceIn(0f, 1f)
    }
}

/** Plays the arrival again whenever [key] changes (a new thought). */
@Composable
fun rememberBubbleMotion(key: Any?): BubbleMotion {
    val trail = remember { Animatable(0f) }
    val open = remember { Animatable(0f) }
    val drift by rememberInfiniteTransition().animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse)
    )
    LaunchedEffect(key) {
        trail.snapTo(0f)
        open.snapTo(0f)
        trail.animateTo(1f, tween(300))
        open.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 170f))
    }
    return remember(trail, open) { BubbleMotion(trail, open) { drift } }
}

/**
 * A thought cloud, the classic one: big round lobes all the way round, each overlapping the
 * next, so the outline is nothing but soft bumps with shallow dips between them. There is a lobe
 * on every corner and the rest are spaced evenly along each side, a little uneven in size. The
 * lobes are sized from the bubble's own height, so a short thought and a long one are the same
 * cloud. Content needs about 20 dp of padding to stay clear of the dips.
 */
val CloudShape: Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        // The biggest lobe; every lobe's middle sits this far in from the edge.
        val big = with(density) { 27.dp.toPx() }.coerceAtMost(minOf(w, h) * 0.34f)
        var cloud = Path().apply {
            addRoundRect(RoundRect(Rect(big * 0.4f, big * 0.4f, w - big * 0.4f, h - big * 0.4f), CornerRadius(big)))
        }
        val sizes = floatArrayOf(1f, 0.88f, 0.97f, 0.84f, 0.93f)
        var n = 0
        fun lobe(cx: Float, cy: Float) {
            val r = big * sizes[n++ % sizes.size]
            cloud = Path.combine(PathOperation.Union, cloud, Path().apply { addOval(Rect(Offset(cx, cy), r)) })
        }
        // Lobes this far apart overlap enough that only a shallow dip is left between them.
        val apart = big * 1.3f
        val across = w - 2f * big
        val down = h - 2f * big
        val columns = (across / apart).roundToInt().coerceAtLeast(1)
        val rows = (down / apart).roundToInt().coerceAtLeast(1)
        // Clockwise from the top-left corner, so neighbours differ in size all the way round.
        for (i in 0 until columns) lobe(big + across * i / columns, big)
        for (i in 0 until rows) lobe(w - big, big + down * i / rows)
        for (i in 0 until columns) lobe(w - big - across * i / columns, h - big)
        for (i in 0 until rows) lobe(big, h - big - down * i / rows)
        return Outline.Generic(cloud)
    }
}

/**
 * Milo's thought on a phone: a glass cloud above Milo's head, joined to it by two glass beads
 * that rise from the head, and opening from the point nearest the head.
 * [head] is the top of Milo's head in this box's pixels and [miloWidth] its width (see
 * [portraitSceneFit]); the cloud follows them, so it is over Milo on every screen size. It leans
 * to the left of Milo, away from the character standing on Milo's right.
 * [key] is what the cloud says; a new one plays the arrival again. Fills its parent,
 * which must be the same box as the [SceneBackground]; the cloud stays at least [minTop] from the top.
 */
@Composable
fun BubbleFromMilo(key: Any?, head: Offset, miloWidth: Float, minTop: Dp, modifier: Modifier = Modifier, bubble: @Composable () -> Unit) {
    val motion = rememberBubbleMotion(key)
    // Where Milo's head is across the cloud's width, 0..1: the cloud opens from there.
    val originX = remember { mutableFloatStateOf(0.5f) }
    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            Box(
                Modifier.graphicsLayer {
                    val p = motion.open
                    scaleX = 0.2f + 0.8f * p
                    scaleY = 0.2f + 0.8f * p
                    alpha = (p * 1.8f).coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(originX.floatValue, 1.15f)
                    translationY = motion.drift * 2.dp.toPx() * p.coerceIn(0f, 1f)
                }
            ) { bubble() }
            // The beads rise from Milo's head to the cloud, the nearer one first.
            Canvas(Modifier.size(width = 36.dp, height = 30.dp)) {
                val first = (motion.trail * 2.2f).coerceIn(0f, 1f)
                val second = ((motion.trail - 0.45f) * 2.2f).coerceIn(0f, 1f)
                val rise = motion.drift * 1.dp.toPx()
                listOf(
                    // A small one by the head, a bigger one nearer the cloud, stepping up and away.
                    Triple(Offset(25.dp.toPx(), 24.dp.toPx() + rise), 4.5.dp.toPx(), first),
                    Triple(Offset(12.dp.toPx(), 10.dp.toPx() + rise), 8.dp.toPx(), second)
                ).forEach { (centre, radius, shown) ->
                    if (shown > 0f) {
                        drawCircle(MellowColors.Glass.copy(alpha = MellowColors.Glass.alpha * shown), radius * shown, centre)
                        drawCircle(MellowColors.GlassBorder.copy(alpha = MellowColors.GlassBorder.alpha * shown), radius * shown, centre, style = Stroke(1.dp.toPx()))
                    }
                }
            }
        }
    ) { measurables, constraints ->
        val margin = 16.dp.roundToPx()
        val cloud = measurables[0].measure(Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)))
        val beads = measurables[1].measure(Constraints())
        // The beads stand on Milo's head; the cloud sits on them, mostly to Milo's left.
        val beadsX = (head.x - beads.width * 0.72f).roundToInt()
        val beadsY = (head.y + miloWidth * 0.02f - beads.height).roundToInt()
        val x = (head.x - cloud.width * 0.68f).roundToInt()
            .coerceAtMost(constraints.maxWidth - margin - cloud.width).coerceAtLeast(margin)
        val y = (beadsY - cloud.height + 2.dp.roundToPx()).coerceAtLeast(minTop.roundToPx())
        if (cloud.width > 0) originX.floatValue = ((head.x - x) / cloud.width).coerceIn(0f, 1f)
        layout(constraints.maxWidth, constraints.maxHeight) {
            cloud.place(x, y)
            beads.place(beadsX, beadsY)
        }
    }
}
