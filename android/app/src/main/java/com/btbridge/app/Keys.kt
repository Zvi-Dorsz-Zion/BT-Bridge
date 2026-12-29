package com.btbridge.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

// For phones with keys. Everything here waits for a key: with a finger, nothing of it runs and nothing looks different.

/** The menu key of the phone opens the menu of the screen that is shown: the newest [MenuButton]. */
object MenuKey {
    private val menus = ArrayList<() -> Unit>()

    internal fun add(open: () -> Unit) { menus += open }
    internal fun remove(open: () -> Unit) { menus -= open }

    /** False: this screen has no menu. */
    fun press(): Boolean {
        val open = menus.lastOrNull() ?: return false
        open()
        return true
    }
}

/** The ⋮ of a screen, which the phone's menu key presses too. */
@Composable
fun MenuButton(label: String = "עוד", onClick: () -> Unit) {
    val now by rememberUpdatedState(onClick)
    DisposableEffect(Unit) {
        val open = { now() }
        MenuKey.add(open)
        onDispose { MenuKey.remove(open) }
    }
    IconButton(onClick = onClick) { Icon(Icons.Filled.MoreVert, label) }
}

/**
 * The first arrow in a screen marks something in the bar at its top, the closest to the corner. From there this goes one
 * step down, into the screen itself. Only when an arrow came in from outside: a field that was tapped, or that the app
 * opened for typing, stays marked.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun KeysStart(content: @Composable () -> Unit) {
    val view = LocalView.current
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val status = WindowInsets.statusBars
    val came = remember { booleanArrayOf(false) }
    Box(
        Modifier
            .onFocusedBoundsChanged { at ->
                if (at == null || !came[0] || !at.isAttached) return@onFocusedBoundsChanged
                came[0] = false
                val bar = status.getTop(density) + with(density) { 64.dp.toPx() }
                if (!view.isInTouchMode && at.boundsInRoot().bottom <= bar) view.post { focus.moveFocus(FocusDirection.Down) }
            }
            .focusProperties {
                enter = { d ->
                    came[0] = d == FocusDirection.Down || d == FocusDirection.Up || d == FocusDirection.Left || d == FocusDirection.Right
                    FocusRequester.Default
                }
            }
            .focusGroup(),
        propagateMinConstraints = true,
    ) { content() }
}
