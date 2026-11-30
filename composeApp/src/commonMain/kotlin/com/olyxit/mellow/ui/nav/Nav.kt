package com.olyxit.mellow.ui.nav

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** Every screen in the app. `App.kt` maps each one to its composable. */
sealed interface Route {
    data object Home : Route

    /** The Today sheet over the Home scene. */
    data object Today : Route

    /** Every target, including paused ones (menu: Tasks). */
    data object Tasks : Route

    /** A plan, a day, or a single task. */
    data class Target(val id: String) : Route
    data class TargetProgress(val id: String) : Route
    data class TargetLog(val id: String) : Route
    data class TargetNotes(val id: String) : Route
    data class NoteEditor(val targetId: String) : Route

    /** Add an amount to [targetId], or edit the entry [logId]. */
    data class LogEntry(val targetId: String, val logId: String? = null) : Route

    /** The create flow; [parentId] adds a part to an existing plan, [title] starts with the name filled in. */
    data class Create(val parentId: String? = null, val title: String? = null) : Route
    data class EditTarget(val id: String) : Route

    /**
     * The opened Milo bar and chat. [targetId] scopes Milo to one task; [prefill] is sent
     * straight away; [deep] uses the cloud Plan Builder; [startVoice] opens it already listening.
     */
    data class Milo(
        val targetId: String? = null,
        val prefill: String? = null,
        val deep: Boolean = false,
        val startVoice: Boolean = false,
        /** A past exchange to reopen, with its conversation around it. */
        val openRecordId: String? = null
    ) : Route

    /** Past conversations with Milo kept on this device: one task's, or all of them. */
    data class MiloHistory(val targetId: String? = null) : Route

    /** Ready-made targets to start from (the "Start here" card on an empty Home). */
    data object Templates : Route

    /** One template's parts, with "Use this template". */
    data class TemplatePreview(val id: String) : Route

    /** Progress across everything (menu: Progress). */
    data object Progress : Route
    data object Settings : Route
    data object MiloSettings : Route
    data object Debug : Route
}

/** What the last navigation did, so sheets know whether to slide or just swap. */
enum class NavMove {
    /** Home -> a sheet: the sheet slides up. */
    OPEN,

    /** A sheet -> Home: the sheet slides down. */
    CLOSE,

    /** One sheet to another: the sheet stays put and its content changes. */
    BETWEEN
}

/** A plain back stack. Home is always at the bottom. */
@Stable
class Navigator {
    private val stack = mutableStateListOf<Route>(Route.Home)

    val current: Route get() = stack.last()
    val canPop: Boolean get() = stack.size > 1

    /** How many screens are open, Home included. 2 means back returns to Home. */
    val depth: Int get() = stack.size

    var lastMove by mutableStateOf(NavMove.BETWEEN)
        private set

    /** The fan-out menu, drawn above whatever screen is showing. */
    var menuOpen by mutableStateOf(false)

    fun push(route: Route) {
        menuOpen = false
        if (stack.last() != route) {
            lastMove = if (stack.size == 1) NavMove.OPEN else NavMove.BETWEEN
            stack += route
        }
    }

    fun pop() {
        if (stack.size > 1) {
            lastMove = if (stack.size == 2) NavMove.CLOSE else NavMove.BETWEEN
            stack.removeAt(stack.lastIndex)
        }
    }

    /** Swaps the top screen, e.g. after a create flow lands on the new target. */
    fun replace(route: Route) {
        menuOpen = false
        lastMove = if (stack.size == 1) NavMove.OPEN else NavMove.BETWEEN
        if (stack.size > 1) stack[stack.lastIndex] = route else stack += route
    }

    fun home() {
        menuOpen = false
        if (stack.size > 1) lastMove = NavMove.CLOSE
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Goes to [route] from Home, dropping whatever was open (used by the menu). */
    fun jump(route: Route) {
        val wasHome = stack.size == 1
        home()
        if (route != Route.Home) {
            lastMove = if (wasHome) NavMove.OPEN else NavMove.BETWEEN
            stack += route
        }
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("Navigator is missing") }
