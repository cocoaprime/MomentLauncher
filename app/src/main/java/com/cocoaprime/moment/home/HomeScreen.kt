package com.cocoaprime.moment.home

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.cocoaprime.moment.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class Choice(val key: String, val title: String, val target: HomeTarget?, val note: String? = null)

private fun dashboard(info: HomeInfo) = buildList {
    if (info.inDolphin) add(Choice("dolphin", "Return to Dolphin", HomeTarget.Dolphin))
    else add(Choice("library", "Open Moment", HomeTarget.Library, "Resume your library or setup"))
    if (info.hasCatalogue && !info.inDolphin) {
        add(Choice("romm", "Browse RoMM", HomeTarget.RoMM, "Open your saved catalogue"))
    }
    add(Choice("apps", "All apps", null))
    add(Choice("settings", "Android Settings", HomeTarget.Settings))
    add(Choice("switch", "Home settings", HomeTarget.Switch, "Choose another launcher"))
    if (info.role == HomeRole.AVAILABLE) add(Choice("request", "Set as Home", HomeTarget.Request,
        "Add Moment to the Home list and ask Android"))
}

@Composable
internal fun HomeScreen(
    info: HomeInfo, message: String?, getApps: () -> List<DeviceApp>,
    open: (HomeTarget) -> Unit, close: () -> Unit, clearMessage: () -> Unit,
) {
    var drawer by rememberSaveable { mutableStateOf(false) }
    var focused by rememberSaveable { mutableStateOf("") }
    var lastApp by rememberSaveable { mutableStateOf("back") }
    val apps by produceState<List<DeviceApp>?>(null, drawer, info.refresh) {
        if (drawer) value = withContext(Dispatchers.IO) {
            runCatching(getApps).getOrDefault(emptyList())
        }
    }
    val choices = remember(drawer, apps, info) {
        if (!drawer) dashboard(info) else buildList {
            add(Choice("back", "← Back to Home", null))
            val duplicates = apps.orEmpty().groupingBy { it.label }.eachCount()
            apps.orEmpty().forEach { item ->
                val id = item.component.flattenToString()
                add(Choice(id, item.label, HomeTarget.App(item.component),
                    if (duplicates[item.label] != 1) item.component.flattenToShortString() else null))
            }
        }
    }
    val home = rememberLazyListState()
    val allApps = rememberLazyListState()
    val list = if (drawer) allApps else home
    val current = if (drawer) lastApp else focused
    val index = choices.indexOfFirst { it.key == current }.coerceAtLeast(0)
    val choice = choices[index]
    var reveal by remember { mutableIntStateOf(0) }
    fun highlight(next: Choice) {
        if (drawer) lastApp = next.key else focused = next.key
        clearMessage()
    }
    fun back() {
        clearMessage()
        when {
            drawer -> { drawer = false; focused = "apps" }
            info.fromHome -> { focused = ""; reveal++ }
            else -> close()
        }
    }
    fun activate(next: Choice) {
        highlight(next)
        when (next.key) {
            "apps" -> drawer = true
            "back" -> back()
            else -> next.target?.let(open)
        }
    }
    BackHandler { back() }
    var viewport by remember { mutableIntStateOf(0) }
    LaunchedEffect(list, choice.key, reveal, choices, viewport) {
        withFrameNanos { }
        val offset = list.revealDistance(choice.key)
        if (offset == null) list.scrollToItem(index) else if (offset != 0) list.scrollBy(offset.toFloat())
    }
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) { requester.requestFocus() }
    val controls = Modifier.focusRequester(requester).onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        val down = key.action == KeyEvent.ACTION_DOWN
        val code = if (info.swapButtons) when (key.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            else -> key.keyCode
        } else key.keyCode
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down) {
                    val delta = if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP || key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    highlight(choices[(index + delta).coerceIn(choices.indices)])
                    reveal++
                }
            }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && key.repeatCount == 0) {
                    if (list.revealDistance(choice.key) == 0 && !list.isScrollInProgress) activate(choice) else reveal++
                }
            }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> if (down && key.repeatCount == 0) back()
            else -> return@onPreviewKeyEvent false
        }
        true
    }.focusable()
    val note = message ?: when {
        drawer && apps == null -> "Loading apps…"
        drawer && apps.isNullOrEmpty() -> "No other apps were found."
        drawer -> "${apps?.size} apps on this profile"
        info.otherPanel -> "Your game is on the other screen. Exit in Dolphin to return to the library."
        info.inDolphin -> "Exit your game in Dolphin to return to the library."
        info.role == HomeRole.CURRENT -> "Moment is your Home app."
        info.role == HomeRole.AVAILABLE -> "Home mode is optional. Your library works either way."
        else -> "Choose your launcher in Android Home settings."
    }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding().then(controls).padding(horizontal = 18.dp, vertical = 12.dp)) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val wide = maxWidth >= 580.dp * scale && maxHeight >= 210.dp * scale
            val short = !wide && maxHeight < 310.dp * scale
            val title = if (drawer) "All apps" else "Apps & Home"
            val heading: @Composable () -> Unit = {
                if (short) {
                    val important = message != null || (drawer && apps.isNullOrEmpty())
                    Text(if (important) note else title, color = MaterialTheme.colorScheme.primary,
                        fontSize = 15.sp, lineHeight = 18.sp, maxLines = if (important) 2 else 1,
                        overflow = TextOverflow.Ellipsis)
                } else Column { HomeHeading(title, note, wide, message != null, info.swapButtons) }
            }
            val menu: @Composable (Modifier) -> Unit = { modifier ->
                LazyColumn(modifier.onSizeChanged { viewport = it.height }, state = list,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices, key = { it.key }) { option ->
                        ChoiceRow(option, option.key == choice.key, compact = maxHeight < 144.dp * scale) { activate(option) }
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(0.38f).align(Alignment.CenterVertically)) { heading() }
                    menu(Modifier.weight(0.62f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 12.dp)) {
                    heading()
                    menu(Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

/** Null means the highlighted item is outside the composed viewport. A confirm
 * after a touch scroll first reveals that item, without opening an unseen app. */
private fun LazyListState.revealDistance(key: String): Int? {
    val layout = layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return null
    val above = item.offset - layout.viewportStartOffset
    val below = item.offset + item.size - layout.viewportEndOffset
    return when {
        above < 0 -> above
        below > 0 -> below
        else -> 0
    }
}

@Composable
private fun HomeHeading(title: String, note: String, wide: Boolean, warning: Boolean, swapped: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, modifier = Modifier.size(if (wide) 56.dp else 42.dp)
            .background(Color(0xFF1F303B), RoundedCornerShape(14.dp)))
        Column {
            if (wide) Text("M O M E N T", color = colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(title, fontSize = if (wide) 25.sp else 20.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
    Spacer(Modifier.height(if (wide) 14.dp else 4.dp))
    Text(note, color = if (warning) Color(0xFFFFC6AD) else colors.secondary, fontSize = 14.sp, lineHeight = 19.sp)
    if (wide) {
        Spacer(Modifier.height(16.dp))
        Text(if (swapped) "D-pad to move  ·  B to select  ·  A to go back" else "D-pad to move  ·  A to select  ·  B to go back", fontSize = 12.sp, color = colors.primary)
    }
}

@Composable
private fun ChoiceRow(option: Choice, active: Boolean, compact: Boolean, select: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(shape)
        .background(if (active) Color(0xFF203C39) else Color(0xFF1D2432))
        .then(if (active) Modifier.border(3.dp, Color(0xFFFFD166), shape) else Modifier)
        .semantics { selected = active }.clickable(role = Role.Button, onClick = select)
        .padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (option.target is HomeTarget.App) {
            val manager = LocalContext.current.packageManager
            val image by produceState<ImageBitmap?>(null, option.target.component) {
                value = withContext(Dispatchers.IO) {
                    runCatching { manager.getActivityIcon(option.target.component).toBitmap(72, 72).asImageBitmap() }.getOrNull()
                }
            }
            Box(Modifier.size(34.dp)) { image?.let { Image(it, null, Modifier.fillMaxSize()) } }
        }
        Column(Modifier.weight(1f)) {
            Text(option.title, fontWeight = FontWeight.SemiBold, color = Color.White,
                fontSize = 16.sp, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (!compact) option.note?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = Color(0xFFC2D0DC)) }
        }
        if (option.key != "back") Text("›", fontSize = 24.sp, color = MaterialTheme.colorScheme.primary)
    }
}
