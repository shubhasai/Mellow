package com.olyxit.mellow

/**
 * Whether a screen may put the cursor in a text field by itself (when it opens, say).
 *
 * False in an iPhone or iPad browser. There the on-screen keyboard only opens for a field
 * focused during a touch: a field the app focuses by itself shows a cursor and no keyboard, and
 * with Compose 1.12 on the web it then keeps refusing the keyboard on later taps too (YouTrack
 * CMP-10971). Leaving the field alone means the first tap on it opens the keyboard as usual.
 */
expect fun canFocusFieldsItself(): Boolean
