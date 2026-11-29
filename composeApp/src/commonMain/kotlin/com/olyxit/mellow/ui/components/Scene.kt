package com.olyxit.mellow.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.resources.Res
import com.olyxit.mellow.resources.scene_bedroom
import com.olyxit.mellow.resources.scene_club
import com.olyxit.mellow.resources.scene_gym
import com.olyxit.mellow.resources.scene_home
import com.olyxit.mellow.resources.scene_office
import com.olyxit.mellow.resources.scene_outdoor
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/** The six clay scenes. The character and Milo stand in the middle third of each. */
enum class Scene(val image: DrawableResource) {
    HOME(Res.drawable.scene_home),
    GYM(Res.drawable.scene_gym),
    BEDROOM(Res.drawable.scene_bedroom),
    OFFICE(Res.drawable.scene_office),
    OUTDOOR(Res.drawable.scene_outdoor),
    CLUB(Res.drawable.scene_club)
}

/**
 * The scene, filling its parent. Home shows it as it is; sheet screens zoom in and slide it
 * up so the character stays visible above the sheet.
 */
@Composable
fun SceneBackground(scene: Scene, modifier: Modifier = Modifier, zoom: Float = 1f, shiftY: Dp = 0.dp) {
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
