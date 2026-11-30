package com.olyxit.mellow

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * An activity-result launcher kept for as long as its screen lives, for code that shows a system
 * screen (a permission prompt, the photo picker) but has no screen of its own.
 *
 * Held strongly on purpose: nothing else keeps the launcher object alive, so a weak reference is
 * cleared by the first garbage collection, after which every request quietly fails without
 * showing anything. It is let go when the activity is destroyed; the next one sets its own.
 */
class ScreenLauncher<I> {
    private var launcher: ActivityResultLauncher<I>? = null

    fun get(): ActivityResultLauncher<I>? = launcher

    fun set(activity: ComponentActivity, value: ActivityResultLauncher<I>) {
        launcher = value
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && launcher === value) launcher = null
        })
    }
}
