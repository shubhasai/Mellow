package com.olyxit.mellow.ui.nav

import androidx.compose.runtime.Composable

/** The system back gesture or button. Does nothing on platforms that have none. */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
