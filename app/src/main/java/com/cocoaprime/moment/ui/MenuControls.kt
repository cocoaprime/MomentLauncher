package com.cocoaprime.moment.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cocoaprime.moment.state.MenuNavigator
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page

/** A constrained layout can finish measuring the outgoing menu after navigation.
 * Its controls always belong to the page that chose to show that menu. */
internal class MenuScope(val model: MomentViewModel, val navigator: MenuNavigator, private val ownsInput: Boolean) {
    val page = model.page
    private val sheet = model.sheet
    val current get() = page == model.page && sheet == model.sheet
    val active get() = ownsInput && current
}
internal val LocalMenu = staticCompositionLocalOf<MenuScope> { error("Menu scope missing") }

// Replacing a static CompositionLocal invalidates every child, including the toolbar
// and both lazy layouts. Ownership changes with the page or role, not each D-pad step.
@Composable
internal fun rememberMenuScope(model: MomentViewModel, navigator: MenuNavigator, active: Boolean): MenuScope =
    remember(model, navigator, model.page, model.sheet, active) { MenuScope(model, navigator, active) }

/** A swipe can move the highlighted action outside a scrolling menu. Check the
 * current clipped bounds at confirmation, without recomposing on every pixel. */
private class ControlPlacement {
    var coordinates: LayoutCoordinates? = null
    fun isVisible(): Boolean {
        val position = coordinates?.takeIf { it.isAttached } ?: return false
        val visible = position.boundsInRoot()
        return !visible.isEmpty && visible.height + 1f >= position.size.height &&
            visible.width + 1f >= position.size.width
    }
}

/** Run in the same composition as the controls. A parent may still see the old menu
 * while a constrained layout is waiting to measure. A stopped Presentation has no vote. */
@Composable
internal fun ReconcileMenuFocus() {
    val scope = LocalMenu.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    // File import temporarily disables the picker. Keep its location through a rejection.
    if (scope.active && state == Lifecycle.State.RESUMED && !scope.model.importing) {
        SideEffect {
            if (scope.active && !scope.model.importing) scope.navigator.reconcileFocus()
        }
    }
}

@Composable
internal fun Modifier.menuControl(
    key: String, order: Int, enabled: Boolean = true,
    revealOn: Any? = null, onSelect: () -> Unit = {}, onActivate: () -> Unit,
): Modifier {
    val scope = LocalMenu.current
    val page = scope.page
    val select by rememberUpdatedState(onSelect)
    val activate by rememberUpdatedState(onActivate)
    val placement = remember { ControlPlacement() }
    var reveal by remember { mutableIntStateOf(0) }
    DisposableEffect(scope, scope.active, key, order, enabled) {
        val control = MenuNavigator.Control(page, key, order, { select() }) {
            if (scope.active && scope.model.focusedControl() == key) {
                if (placement.isVisible()) activate() else reveal++
            }
        }
        if (scope.active && enabled) scope.navigator.register(control)
        onDispose { scope.navigator.unregister(control) }
    }
    val focused by remember(scope, enabled, key) {
        derivedStateOf { scope.active && enabled && scope.model.focusedControl() == key }
    }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(focused, page, reveal, revealOn) {
        if (focused) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    return onPlaced { placement.coordinates = it }.bringIntoViewRequester(requester).then(
        if (focused) Modifier.border(3.dp, Color(0xFF83F5D6), RoundedCornerShape(12.dp)) else Modifier
    )
}

@Composable
internal fun MenuButton(
    key: String, order: Int, onClick: () -> Unit, enabled: Boolean = true,
    outlined: Boolean = false, compact: Boolean = false, content: @Composable RowScope.() -> Unit,
) {
    val scope = LocalMenu.current
    val modifier = Modifier.menuControl(key, order, enabled, onActivate = onClick)
    val click = {
        // A touch shortcut on the artwork panel is not the catalogue's footer.
        if (scope.current) {
            if (scope.active) scope.model.focusControl(key)
            onClick()
        }
    }
    val interactive = enabled && scope.current && (scope.active || scope.page == Page.CATALOGUE)
    val padding = if (compact) PaddingValues(horizontal = 12.dp, vertical = 6.dp) else ButtonDefaults.ContentPadding
    if (outlined) OutlinedButton(onClick = click, modifier = modifier, enabled = interactive, contentPadding = padding, content = content)
    else Button(onClick = click, modifier = modifier, enabled = interactive, contentPadding = padding, content = content)
}
