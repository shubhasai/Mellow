@file:OptIn(ExperimentalWasmJsInterop::class)

package com.olyxit.mellow

import kotlin.js.ExperimentalWasmJsInterop

/** An iPhone or iPad (iPadOS presents itself as a Mac, but with a touch screen). */
private fun jsAppleTouch(): Boolean =
    js("/iP(hone|ad|od)/.test(navigator.userAgent) || (/Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1)")

actual fun canFocusFieldsItself(): Boolean = runCatching { !jsAppleTouch() }.getOrDefault(true)
