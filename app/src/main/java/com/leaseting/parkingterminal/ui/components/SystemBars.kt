package com.leaseting.parkingterminal.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Which set of status bar icons this screen needs.
 *
 * The app draws behind the status bar, so the clock and the battery sit on
 * whatever the screen puts up there. Every working screen puts the brand blue
 * bar there and needs the light icons; sign-in puts the page under it and needs
 * the dark ones. Left to the platform, the choice comes from the device's dark
 * mode setting instead, which on a light-mode handheld paints navy on blue.
 */
@Composable
fun StatusBarIcons(onDarkBackground: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return

    val window = view.context.findActivity()?.window ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars =
            !onDarkBackground
    }
}

/**
 * Hands the keyboard's height to the layout while this is on screen, instead of
 * letting the platform slide the whole window up to reach the focused field.
 * Something pinned above the keyboard would be moved twice otherwise. Screens
 * with nothing pinned keep the platform's own behaviour.
 */
@Composable
fun ResizeForKeyboard() {
    val view = LocalView.current
    if (view.isInEditMode) return

    val window = view.context.findActivity()?.window ?: return
    DisposableEffect(window) {
        val previous = window.attributes.softInputMode
        // Deprecated for windows that fit the system bars. This one draws behind
        // them, where it is still what stops the window from panning.
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(previous) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
