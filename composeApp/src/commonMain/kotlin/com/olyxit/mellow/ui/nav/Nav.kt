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

    /** The create flow; [parentId] adds a part to an existing plan. */
    data class Create(val parentId: String? = null) : Route
    data class EditTarget(val id: String) : Route

    /**
     * The opened Milo bar and chat. [targetId] scopes Milo to one task; [prefill] is sent
     * straight away; [deep] uses the cloud Plan Builder.
     */
    data class Milo(val targetId: String? = null, val prefill: String? = null, val deep: Boolean = false) : Route

    /** Progress across everything (menu: Progress). */
    data object Progress : Route
    data object Settings : Route
    data object MiloSettings : Route
    data object Debug : Route
}

/** A plain back stack. Home is always at the bottom. */
@Stable
class Navigator {
    private val stack = mutableStateListOf<Route>(Route.Home)

    val current: Route get() = stack.last()
    val canPop: Boolean get() = stack.size > 1

    /** The fan-out menu, drawn above whatever screen is showing. */
    var menuOpen by mutableStateOf(false)

    fun push(route: Route) {
        menuOpen = false
        if (stack.last() != route) stack += route
    }

    fun pop() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Swaps the top screen, e.g. after a create flow lands on the new target. */
    fun replace(route: Route) {
        menuOpen = false
        if (stack.size > 1) stack[stack.lastIndex] = route else stack += route
    }

    fun home() {
        menuOpen = false
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Goes to [route] from Home, dropping whatever was open (used by the menu). */
    fun jump(route: Route) {
        home()
        if (route != Route.Home) stack += route
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("Navigator is missing") }
