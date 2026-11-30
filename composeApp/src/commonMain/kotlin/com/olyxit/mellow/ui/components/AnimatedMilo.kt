package com.olyxit.mellow.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.ui.theme.MellowColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Milo's drawing is 200 x 190 units: the body, its feet and the shadow under it. */
const val MILO_W = 200f
const val MILO_H = 190f

/** The emotion Milo wears in the scenes right now; set once at the top of the app. */
val LocalMiloEmotion = compositionLocalOf { MiloEmotion.CALM }

/**
 * Milo, full body and moving: the sage pebble with feet and a shadow, playing the animation of
 * [emotion]. Every emotion in [MiloEmotion] has one; there are no others. Changing [emotion]
 * squashes Milo for a moment and swaps the face while it is squashed.
 *
 * [tint] is the colour of the light in the scene Milo stands in (white for none): Milo's colours
 * are multiplied by it, so the same drawing sits in a warm lounge and a dusky bedroom.
 *
 * Size it [MILO_W] : [MILO_H]. Marks beside the head (the z's, the thinking dots) are drawn a
 * little outside those bounds.
 */
@Composable
fun AnimatedMilo(emotion: MiloEmotion, modifier: Modifier = Modifier, tint: Color = Color.White) {
    // Seconds since Milo appeared. Read only while drawing, so a frame redraws and nothing recomposes.
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { time.floatValue = (it - start) / 1_000_000_000f }
    }
    var shown by remember { mutableStateOf(emotion) }
    val pop = remember { Animatable(0f) }
    LaunchedEffect(emotion) {
        if (emotion == shown) return@LaunchedEffect
        pop.animateTo(1f, tween(110))
        shown = emotion
        pop.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 240f))
    }
    Canvas(modifier) { drawMilo(shown, time.floatValue, pop.value, tint) }
}

private enum class Eyes { ARC, OPEN, HALF, CLOSED }
private enum class Mouth { SMILE, BIG, SMALL_O, FLAT, SIDE, FROWN, YAWN }

/** Where the body is this frame, in drawing units and degrees, and what the face shows. */
private class Pose {
    var dx = 0f
    var dy = 0f
    var tilt = 0f
    var sx = 1f
    var sy = 1f
    var eyes = Eyes.ARC
    var mouth = Mouth.SMILE
    /** Size of the left and right eye, 1 = normal. */
    var eyeL = 1f
    var eyeR = 1f
    var gazeX = 0f
    var gazeY = 0f
    /** Size of an open mouth, 1 = normal. */
    var mouthSize = 1f
    var cheeks = 1f
    var blinks = false
}

private fun wave(t: Float, period: Float): Float = sin(2f * PI.toFloat() * t / period)

/** How far [t] is into the first [length] seconds of each [period], 0..1; -1 outside them. */
private fun within(t: Float, period: Float, length: Float, offset: Float = 0f): Float {
    val at = (t + period - offset) % period
    return if (at < length) at / length else -1f
}

private fun poseFor(emotion: MiloEmotion, t: Float): Pose = Pose().apply {
    when (emotion) {
        MiloEmotion.CALM -> {
            // Slow breathing, eyes closed in a smile: Milo as it has always looked.
            val b = wave(t, 3.6f)
            sy = 1f + 0.015f * b
            sx = 1f - 0.008f * b
        }
        MiloEmotion.HAPPY -> {
            // A light, steady bounce and a wide smile.
            val s = abs(sin(PI.toFloat() * t / 0.62f))
            dy = -7f * s
            sy = 0.97f + 0.05f * s
            sx = 1.03f - 0.05f * s
            mouth = Mouth.BIG
            cheeks = 1.25f
        }
        MiloEmotion.CHEERING -> {
            // Crouch, jump, land: a real hop, leaning one way then the other.
            val period = 1.25f
            val p = (t % period) / period
            val side = if (((t / period).toInt() % 2) == 0) 1f else -1f
            when {
                p < 0.15f -> { val q = p / 0.15f; sy = 1f - 0.12f * q; sx = 1f + 0.08f * q }
                p < 0.60f -> {
                    val q = (p - 0.15f) / 0.45f
                    dy = -34f * 4f * q * (1f - q)
                    sy = 1.07f
                    sx = 0.95f
                    tilt = 6f * side * sin(PI.toFloat() * q)
                }
                p < 0.76f -> { val q = (p - 0.60f) / 0.16f; sy = 0.9f + 0.1f * q; sx = 1.07f - 0.07f * q }
            }
            mouth = Mouth.BIG
            cheeks = 1.3f
        }
        MiloEmotion.CURIOUS -> {
            // Head tilted, one eye wider, a small "o".
            tilt = 10f + 1.5f * wave(t, 2.8f)
            sy = 1f + 0.01f * wave(t, 3.2f)
            eyes = Eyes.OPEN
            eyeL = 0.95f
            eyeR = 1.28f
            mouth = Mouth.SMALL_O
            blinks = true
        }
        MiloEmotion.THINKING -> {
            // Swaying, looking up and away, mouth to one side.
            tilt = -3f + 3f * wave(t, 3f)
            sy = 1f + 0.01f * wave(t, 3f)
            eyes = Eyes.OPEN
            gazeX = 3.5f
            gazeY = -4.5f
            mouth = Mouth.SIDE
            blinks = true
        }
        MiloEmotion.LISTENING -> {
            // Leaning in and still, eyes wide.
            tilt = -5f
            sy = 1.03f + 0.008f * wave(t, 2.4f)
            eyes = Eyes.OPEN
            eyeL = 1.15f
            eyeR = 1.15f
            blinks = true
        }
        MiloEmotion.NUDGING -> {
            // Calm, then a quick wiggle and a hop every few seconds.
            val w = within(t, 3.2f, 0.9f)
            if (w >= 0f) {
                dx = 7f * sin(2f * PI.toFloat() * 3f * w) * (1f - w)
                dy = -6f * abs(sin(2f * PI.toFloat() * w))
            } else {
                sy = 1f + 0.014f * wave(t, 3.2f)
            }
            eyes = Eyes.OPEN
            blinks = true
        }
        MiloEmotion.CONCERNED -> {
            // A little sunk, slow breath, worried brows.
            sy = 0.972f + 0.01f * wave(t, 4.2f)
            sx = 1.012f
            eyes = Eyes.OPEN
            eyeL = 0.9f
            eyeR = 0.9f
            gazeY = 1.5f
            mouth = Mouth.FROWN
            cheeks = 0.55f
            blinks = true
        }
        MiloEmotion.SLEEPY -> {
            // Heavy lids, a nod that catches itself, and a yawn now and then.
            val b = wave(t, 4.4f)
            sy = 1f + 0.02f * b
            sx = 1f - 0.01f * b
            val nod = within(t, 6f, 1.7f)
            if (nod >= 0f) {
                val n = sin(PI.toFloat() * nod)
                tilt = 7f * n * n
                dy = 2f * n
            }
            eyes = Eyes.HALF
            val yawn = within(t, 6f, 1.5f, offset = 3f)
            if (yawn >= 0f) {
                mouth = Mouth.YAWN
                mouthSize = 0.35f + 0.65f * sin(PI.toFloat() * yawn)
            } else {
                mouth = Mouth.FLAT
            }
            cheeks = 0.8f
        }
        MiloEmotion.ASLEEP -> {
            // Eyes shut, deep slow breathing, leaning a little.
            val b = wave(t, 4.8f)
            sy = 0.985f + 0.035f * b
            sx = 1.008f - 0.018f * b
            tilt = 4f
            eyes = Eyes.CLOSED
            mouth = Mouth.SMALL_O
            mouthSize = 0.7f + 0.2f * b
            cheeks = 0.85f
        }
    }
}

private fun Color.lit(tint: Color): Color = Color(red * tint.red, green * tint.green, blue * tint.blue, alpha)

private val Sparkle = Color(0xFFF2C76B)
private val Alert = Color(0xFFD98A6A)
private val Drop = Color(0xD9BFE0F0)

private fun DrawScope.drawMilo(emotion: MiloEmotion, t: Float, pop: Float, tint: Color) {
    val u = size.width / MILO_W
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val pose = poseFor(emotion, t)
    // The squash when the emotion changes.
    pose.sy *= 1f - 0.10f * pop
    pose.sx *= 1f + 0.07f * pop
    val features = MellowColors.MiloFeatures.lit(tint)

    // Shadow on the floor: smaller and fainter while Milo is in the air.
    val lift = (-pose.dy / 34f).coerceIn(0f, 1f)
    val shadowR = 92f * u * (1f - 0.3f * lift)
    val shadowAt = p(100f + pose.dx, 176f)
    scale(scaleX = 1f, scaleY = 13f / 92f, pivot = shadowAt) {
        drawCircle(
            Brush.radialGradient(
                listOf(MellowColors.MiloShadow.copy(alpha = MellowColors.MiloShadow.alpha * (1f - 0.4f * lift)), Color.Transparent),
                center = shadowAt,
                radius = shadowR
            ),
            radius = shadowR,
            center = shadowAt
        )
    }

    withTransform({
        translate(pose.dx * u, pose.dy * u)
        rotate(pose.tilt, pivot = p(100f, 170f))
        scale(pose.sx, pose.sy, pivot = p(100f, 172f))
    }) {
        // Feet.
        val feet = MellowColors.MiloFeet.lit(tint)
        drawOval(feet, topLeft = p(51f, 161f), size = Size(38f * u, 18f * u))
        drawOval(feet, topLeft = p(111f, 161f), size = Size(38f * u, 18f * u))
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
                0f to MellowColors.MiloLight.lit(tint),
                0.45f to MellowColors.MiloBody.lit(tint),
                1f to MellowColors.MiloShade.lit(tint),
                center = p(81f, 58f),
                radius = 127f * u
            )
        )
        // Gloss.
        rotate(-24f, pivot = p(74f, 52f)) {
            drawOval(MellowColors.MiloGloss, topLeft = p(48f, 37f), size = Size(52f * u, 30f * u))
        }
        // Cheeks.
        val cheek = MellowColors.MiloCheek.lit(tint).let { it.copy(alpha = (it.alpha * pose.cheeks).coerceIn(0f, 1f)) }
        drawOval(cheek, topLeft = p(42f, 108f), size = Size(24f * u, 16f * u))
        drawOval(cheek, topLeft = p(134f, 108f), size = Size(24f * u, 16f * u))

        // Eyes. Open eyes close for a moment every few seconds.
        val blink = pose.blinks && within(t, 4.2f, 0.14f, offset = 1.3f) >= 0f
        drawEye(pose.eyes, 73f + pose.gazeX, 92f + pose.gazeY, pose.eyeL, blink, features, u)
        drawEye(pose.eyes, 127f + pose.gazeX, 92f + pose.gazeY, pose.eyeR, blink, features, u)
        // Brows, where the emotion has them.
        val brow = Stroke(width = 3.5f * u, cap = StrokeCap.Round)
        when (emotion) {
            MiloEmotion.CONCERNED -> {
                drawLine(features, p(60f, 80f), p(79f, 74f), strokeWidth = brow.width, cap = StrokeCap.Round)
                drawLine(features, p(121f, 74f), p(140f, 80f), strokeWidth = brow.width, cap = StrokeCap.Round)
            }
            MiloEmotion.CURIOUS -> drawPath(
                Path().apply { moveTo(116f * u, 73f * u); quadraticTo(127f * u, 66f * u, 139f * u, 73f * u) },
                features,
                style = brow
            )
            else -> Unit
        }
        drawMouth(pose.mouth, pose.mouthSize, features, u)
    }

    drawMarks(emotion, t, lift, features, u)
}

private fun DrawScope.drawEye(eyes: Eyes, cx: Float, cy: Float, k: Float, blink: Boolean, color: Color, u: Float) {
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val line = Stroke(width = 5f * u, cap = StrokeCap.Round)
    when {
        eyes == Eyes.ARC -> drawPath(
            Path().apply { moveTo((cx - 11f) * u, (cy + 4f) * u); quadraticTo(cx * u, (cy - 9f) * u, (cx + 11f) * u, (cy + 4f) * u) },
            color,
            style = line
        )
        eyes == Eyes.CLOSED -> drawPath(
            Path().apply { moveTo((cx - 11f) * u, (cy - 1f) * u); quadraticTo(cx * u, (cy + 9f) * u, (cx + 11f) * u, (cy - 1f) * u) },
            color,
            style = line
        )
        eyes == Eyes.OPEN && blink -> drawLine(color, p(cx - 7f * k, cy), p(cx + 7f * k, cy), strokeWidth = 4f * u, cap = StrokeCap.Round)
        eyes == Eyes.OPEN -> {
            val rx = 5.4f * k
            val ry = 7.2f * k
            drawOval(color, topLeft = p(cx - rx, cy - ry), size = Size(2f * rx * u, 2f * ry * u))
            drawCircle(Color.White.copy(alpha = 0.85f), radius = 1.7f * k * u, center = p(cx - 1.7f * k, cy - 2.6f * k))
        }
        else -> {
            // Half shut: the lower half of the eye under a heavy lid.
            val rx = 6f * k
            val ry = 6.5f * k
            drawArc(color, startAngle = 0f, sweepAngle = 180f, useCenter = true, topLeft = p(cx - rx, cy - ry), size = Size(2f * rx * u, 2f * ry * u))
            drawLine(color, p(cx - 8f * k, cy), p(cx + 8f * k, cy), strokeWidth = 4f * u, cap = StrokeCap.Round)
        }
    }
}

private fun DrawScope.drawMouth(mouth: Mouth, k: Float, color: Color, u: Float) {
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val line = Stroke(width = 4f * u, cap = StrokeCap.Round)
    when (mouth) {
        Mouth.SMILE -> drawPath(Path().apply { moveTo(90f * u, 112f * u); quadraticTo(100f * u, 121f * u, 110f * u, 112f * u) }, color, style = line)
        Mouth.BIG -> drawPath(
            Path().apply { moveTo(86f * u, 110f * u); quadraticTo(100f * u, 132f * u, 114f * u, 110f * u); close() },
            color
        )
        Mouth.SMALL_O -> drawOval(color, topLeft = p(100f - 4.5f * k, 116f - 5.5f * k), size = Size(9f * k * u, 11f * k * u))
        Mouth.YAWN -> drawOval(color, topLeft = p(100f - 6.5f * k, 117f - 8.5f * k), size = Size(13f * k * u, 17f * k * u))
        Mouth.FLAT -> drawLine(color, p(93f, 116f), p(107f, 116f), strokeWidth = line.width, cap = StrokeCap.Round)
        Mouth.SIDE -> drawLine(color, p(97f, 117f), p(109f, 114f), strokeWidth = line.width, cap = StrokeCap.Round)
        Mouth.FROWN -> drawPath(Path().apply { moveTo(91f * u, 119f * u); quadraticTo(100f * u, 112f * u, 109f * u, 119f * u) }, color, style = line)
    }
}

/** The small marks beside Milo's head that belong to an emotion: z's, dots, sparkles. */
private fun DrawScope.drawMarks(emotion: MiloEmotion, t: Float, lift: Float, features: Color, u: Float) {
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    when (emotion) {
        MiloEmotion.ASLEEP -> repeat(3) { i ->
            // Three z's drift up and away, one after another.
            val q = ((t + i * 1.2f) % 3.6f) / 3.6f
            val s = (7f + 7f * q) * u
            val at = p(146f + 32f * q, 34f - 42f * q)
            val alpha = (sin(PI.toFloat() * q)).coerceIn(0f, 1f) * 0.8f
            drawPath(
                Path().apply { moveTo(at.x, at.y); lineTo(at.x + s, at.y); lineTo(at.x, at.y + s); lineTo(at.x + s, at.y + s) },
                features.copy(alpha = alpha),
                style = Stroke(width = s * 0.22f, cap = StrokeCap.Round)
            )
        }
        MiloEmotion.THINKING -> {
            // Three dots rise one by one, then clear.
            val shown = ((t % 2.8f) / 0.7f).toInt()
            val dots = listOf(Triple(150f, 34f, 4f), Triple(164f, 19f, 5.5f), Triple(181f, 2f, 7f))
            dots.take(shown).forEach { (x, y, r) -> drawCircle(Color.White.copy(alpha = 0.9f), radius = r * u, center = p(x, y)) }
        }
        MiloEmotion.CHEERING -> if (lift > 0.25f) {
            // Sparkles at the top of the jump.
            val a = ((lift - 0.25f) / 0.75f).coerceIn(0f, 1f)
            listOf(Triple(26f, 30f, 8f), Triple(176f, 22f, 10f), Triple(160f, 70f, 6f), Triple(38f, 78f, 6f)).forEach { (x, y, r) ->
                val c = p(x, y - 34f * lift)
                val arm = r * u * a
                drawLine(Sparkle.copy(alpha = a), Offset(c.x - arm, c.y), Offset(c.x + arm, c.y), strokeWidth = 2.6f * u, cap = StrokeCap.Round)
                drawLine(Sparkle.copy(alpha = a), Offset(c.x, c.y - arm), Offset(c.x, c.y + arm), strokeWidth = 2.6f * u, cap = StrokeCap.Round)
            }
        }
        MiloEmotion.LISTENING -> repeat(2) { i ->
            // Two soft arcs arriving from the side.
            val q = ((t + i * 0.6f) % 1.2f) / 1.2f
            val x = -16f + 22f * q
            val alpha = sin(PI.toFloat() * q) * 0.7f
            drawArc(
                Color.White.copy(alpha = alpha),
                startAngle = -40f,
                sweepAngle = 80f,
                useCenter = false,
                topLeft = p(x - 26f, 62f),
                size = Size(26f * u, 44f * u),
                style = Stroke(width = 3.2f * u, cap = StrokeCap.Round)
            )
        }
        MiloEmotion.NUDGING -> {
            // An exclamation mark while it wiggles.
            val w = within(t, 3.2f, 0.9f)
            if (w >= 0f) {
                val alpha = sin(PI.toFloat() * w)
                drawLine(Alert.copy(alpha = alpha), p(166f, 8f), p(163f, 30f), strokeWidth = 5.5f * u, cap = StrokeCap.Round)
                drawCircle(Alert.copy(alpha = alpha), radius = 3.2f * u, center = p(161.5f, 41f))
            }
        }
        MiloEmotion.CONCERNED -> {
            // A drop slides down the side of the head now and then.
            val d = within(t, 3.6f, 1.4f)
            if (d >= 0f) {
                val alpha = sin(PI.toFloat() * d)
                drawOval(Drop.copy(alpha = Drop.alpha * alpha), topLeft = p(153f, 40f + 20f * d), size = Size(7f * u, 10f * u))
            }
        }
        else -> Unit
    }
}
