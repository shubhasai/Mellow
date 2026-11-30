package com.olyxit.mellow.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.scale
import com.olyxit.mellow.resources.character_boy
import com.olyxit.mellow.resources.character_girl
import com.olyxit.mellow.resources.character_man
import com.olyxit.mellow.resources.character_older_man
import com.olyxit.mellow.resources.character_older_woman
import com.olyxit.mellow.resources.character_woman
import com.olyxit.mellow.shared.model.AccountCharacter
import com.olyxit.mellow.shared.model.SceneKind
import com.olyxit.mellow.shared.model.ScenePicker
import com.olyxit.mellow.shared.model.MiloMood
import com.olyxit.mellow.ui.theme.MellowColors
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
import androidx.compose.ui.unit.isSpecified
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
 * Where the account's character and Milo stand in one picture of a scene, as fractions of the
 * picture: [personX] and [miloX] are their middles, [feetY] the floor line both stand on, and
 * the heights are the character's (an adult's) and Milo's whole drawing.
 */
class Stage(val personX: Float, val feetY: Float, val personHeight: Float, val miloX: Float, val miloHeight: Float) {
    /** The top of Milo's head. */
    val miloTop: Float get() = feetY - miloHeight * MILO_BODY
}

/** How much of Milo's drawing is body: from the top of the head down to the floor. */
private const val MILO_BODY = 162f / 190f

/** The portrait pictures share one layout: the character right of the middle, Milo at their feet on the left. */
// Both stand well forward on the floor, so Milo's head clears the bubble Home puts above it.
private val PortraitStage = Stage(personX = 0.64f, feetY = 0.775f, personHeight = 0.46f, miloX = 0.385f, miloHeight = 0.105f)

/** The landscape pictures: both in the clear patch left of the furniture. */
private val WideStage = Stage(personX = 0.245f, feetY = 0.80f, personHeight = 0.60f, miloX = 0.35f, miloHeight = 0.155f)

/**
 * The six clay scenes. Each is three layers: the empty room (a picture), the account's character
 * (a cut-out, see [AccountCharacter]) and Milo (drawn and animated, see [AnimatedMilo]).
 *
 * [light] is the colour of the room's light; the character and Milo are multiplied by it so the
 * same cut-out sits in every room. [portrait] and [landscape] say where the two stand in
 * [image] and [wide].
 */
enum class Scene(
    val image: DrawableResource,
    /** The landscape version, for wide windows. */
    val wide: DrawableResource,
    val light: Color,
    val portrait: Stage = PortraitStage,
    val landscape: Stage = WideStage
) {
    HOME(Res.drawable.scene_home, Res.drawable.scene_home_wide, light = Color(0xFFFFF6EA)),
    GYM(Res.drawable.scene_gym, Res.drawable.scene_gym_wide, light = Color(0xFFF7F8EE)),
    BEDROOM(Res.drawable.scene_bedroom, Res.drawable.scene_bedroom_wide, light = Color(0xFFD9C9E2)),
    OFFICE(Res.drawable.scene_office, Res.drawable.scene_office_wide, light = Color(0xFFFFFDF8)),
    OUTDOOR(Res.drawable.scene_outdoor, Res.drawable.scene_outdoor_wide, light = Color(0xFFFFF0DC)),
    CLUB(
        Res.drawable.scene_club, Res.drawable.scene_club_wide, light = Color(0xFFFFD4AA),
        // The sofa starts further left here.
        landscape = Stage(personX = 0.215f, feetY = 0.80f, personHeight = 0.60f, miloX = 0.315f, miloHeight = 0.155f)
    );

    // The landscape picture, as the wide layout and Milo's bubble need it.
    /** The middle of the character and Milo together. */
    val focusX: Float get() = (landscape.personX + landscape.miloX) / 2f
    /** The middle of Milo's head. */
    val miloX: Float get() = landscape.miloX
    /** The top of Milo's head. */
    val miloTop: Float get() = landscape.miloTop
}

/** The picture of each character, how wide it is for its height, and how tall beside an adult. */
private class CharacterArt(val image: DrawableResource, val aspect: Float, val tall: Float)

private val AccountCharacter.art: CharacterArt
    get() = when (this) {
        AccountCharacter.MAN -> CharacterArt(Res.drawable.character_man, 429f / 1101f, 1f)
        AccountCharacter.WOMAN -> CharacterArt(Res.drawable.character_woman, 433f / 1095f, 0.98f)
        AccountCharacter.BOY -> CharacterArt(Res.drawable.character_boy, 396f / 1007f, 0.72f)
        AccountCharacter.GIRL -> CharacterArt(Res.drawable.character_girl, 446f / 1044f, 0.72f)
        AccountCharacter.OLDER_MAN -> CharacterArt(Res.drawable.character_older_man, 500f / 1124f, 0.97f)
        AccountCharacter.OLDER_WOMAN -> CharacterArt(Res.drawable.character_older_woman, 456f / 1118f, 0.94f)
    }

/** The character's picture, for a picker. */
val AccountCharacter.image: DrawableResource get() = art.image

fun AccountCharacter.label(): String = when (this) {
    AccountCharacter.MAN -> "Man"
    AccountCharacter.WOMAN -> "Woman"
    AccountCharacter.BOY -> "Boy"
    AccountCharacter.GIRL -> "Girl"
    AccountCharacter.OLDER_MAN -> "Older man"
    AccountCharacter.OLDER_WOMAN -> "Older woman"
}

/** The character the account chose; set once at the top of the app. */
val LocalAccountCharacter = compositionLocalOf { AccountCharacter.MAN }

/** Pixel size of the portrait scene images. */
private const val IMAGE_W = 720f
private const val IMAGE_H = 1280f

/**
 * The character and Milo, standing on [stage] of a picture whose height on screen is
 * [imageHeight] pixels; [at] turns a point of the picture (fractions) into pixels of this box.
 * Must fill the same box as the picture.
 */
@Composable
private fun SceneCast(stage: Stage, light: Color, imageHeight: Float, at: (Float, Float) -> Offset) {
    val density = LocalDensity.current
    val art = LocalAccountCharacter.current.art
    val feet = at(stage.personX, stage.feetY)
    val personH = stage.personHeight * art.tall * imageHeight
    val personW = personH * art.aspect
    val miloH = stage.miloHeight * imageHeight
    val miloW = miloH * MILO_W / MILO_H
    val miloFeet = at(stage.miloX, stage.feetY)
    // The character's shadow on the floor (Milo draws its own).
    Canvas(Modifier.fillMaxSize()) {
        val centre = Offset(feet.x, feet.y - personH * 0.012f)
        val radius = personW * 0.62f
        scale(scaleX = 1f, scaleY = 0.16f, pivot = centre) {
            drawCircle(Brush.radialGradient(listOf(MellowColors.MiloShadow, Color.Transparent), center = centre, radius = radius), radius = radius, center = centre)
        }
    }
    Image(
        painter = painterResource(art.image),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        colorFilter = ColorFilter.tint(light, BlendMode.Modulate),
        modifier = Modifier
            .offset { IntOffset((feet.x - personW / 2f).roundToInt(), (feet.y - personH).roundToInt()) }
            .size(with(density) { personW.toDp() }, with(density) { personH.toDp() })
    )
    // Milo a touch nearer than the character, its shadow's middle on the floor line.
    AnimatedMilo(
        emotion = LocalMiloEmotion.current,
        tint = light,
        modifier = Modifier
            .offset { IntOffset((miloFeet.x - miloW / 2f).roundToInt(), (miloFeet.y + imageHeight * 0.008f - miloH * 176f / 190f).roundToInt()) }
            .size(with(density) { miloW.toDp() }, with(density) { miloH.toDp() })
    )
}

/** Pixel size of the landscape scene images. */
private const val WIDE_IMAGE_W = 1280f
private const val WIDE_IMAGE_H = 720f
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
 * The scene, filling its parent: the room, then the account's character, then Milo wearing
 * [LocalMiloEmotion]. Home shows it as it is; sheet screens zoom in and slide it up so the
 * character stays visible above the sheet. On a phone, [feetAbove] keeps the character and Milo
 * standing above whatever starts there (Home's cards), on any screen height.
 */
@Composable
fun SceneBackground(scene: Scene, modifier: Modifier = Modifier, zoom: Float = 1f, shiftY: Dp = 0.dp, feetAbove: Dp = Dp.Unspecified) {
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
            SceneCast(scene.landscape, scene.light, WIDE_IMAGE_H * fit.scale) { fx, fy -> fit.toBox(fx, fy) }
        }
        return
    }
    // The three layers move together under the zoom and the shift.
    BoxWithConstraints(
        modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(0.5f, 0f)
            scaleX = zoom
            scaleY = zoom
            translationY = shiftY.toPx()
        }
    ) {
        val feetLimit = if (feetAbove.isSpecified) with(LocalDensity.current) { feetAbove.toPx() } else null
        val fit = portraitSceneFit(scene, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), feetLimit)
        Image(
            painter = painterResource(scene.image),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize()
        )
        SceneCast(scene.portrait, scene.light, IMAGE_H * fit.scale, fit::toBox)
    }
}

/**
 * Where a portrait scene image lands in a box: it covers the box from the top, centred (the same
 * as Crop and TopCenter), at [scale] with its left edge at [left]. The character and Milo are
 * moved up by [lift] pixels from where the picture has them, when something on the screen (the
 * cards on Home) would otherwise cover their feet.
 */
class PortraitFit(val scale: Float, val left: Float, val lift: Float, private val stage: Stage) {
    /** A point of the stage, given as fractions of the picture, in the box's pixels. */
    fun toBox(fx: Float, fy: Float): Offset = Offset(left + fx * IMAGE_W * scale, fy * IMAGE_H * scale - lift)

    /** The top of Milo's head, in the box's pixels: where its bubble starts. */
    val miloHead: Offset get() = toBox(stage.miloX, stage.miloTop)

    /** How wide Milo is, in pixels. */
    val miloWidth: Float get() = stage.miloHeight * IMAGE_H * scale * MILO_W / MILO_H
}

/**
 * How [scene]'s portrait image is placed in a [boxWidth] x [boxHeight] box (pixels). With
 * [feetAbove], the character and Milo stand no lower than that many pixels from the top. The one
 * place this is worked out: the scene and Milo's bubble on Home both use it.
 */
fun portraitSceneFit(scene: Scene, boxWidth: Float, boxHeight: Float, feetAbove: Float? = null): PortraitFit {
    val scale = max(boxWidth / IMAGE_W, boxHeight / IMAGE_H)
    val left = (boxWidth - IMAGE_W * scale) / 2f
    // Milo's drawing reaches a little below the floor line (its shadow).
    val bottom = (scene.portrait.feetY + scene.portrait.miloHeight * 0.09f) * IMAGE_H * scale
    val lift = if (feetAbove == null) 0f else (bottom - feetAbove).coerceAtLeast(0f)
    return PortraitFit(scale, left, lift, scene.portrait)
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

/** The pictures for a room picked by the rules. */
private fun SceneKind.scene(): Scene = when (this) {
    SceneKind.HOME -> Scene.HOME
    SceneKind.GYM -> Scene.GYM
    SceneKind.BEDROOM -> Scene.BEDROOM
    SceneKind.OFFICE -> Scene.OFFICE
    SceneKind.OUTDOOR -> Scene.OUTDOOR
    SceneKind.CLUB -> Scene.CLUB
}

/**
 * The scene for a target, from where its numbers come from and the words in its tags and title,
 * looking up the parents when the target itself says nothing. The rules are [ScenePicker].
 */
fun sceneFor(target: Target?, evaluator: TargetEvaluator): Scene = ScenePicker.forTarget(target, evaluator::target).scene()

/**
 * The scene Home shows right now: the room of the [next] task when it has one of its own, else
 * the bedroom at night and the living room by day. Rules only ([ScenePicker]); no model is asked.
 */
fun sceneForNow(next: Target?, hour: Int, evaluator: TargetEvaluator): Scene = ScenePicker.forNow(next, hour, evaluator::target).scene()
