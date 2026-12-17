package com.cocoaprime.moment.ui

import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.cocoaprime.moment.MainActivity
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.MetadataChoice

@Composable
internal fun EditScreen(model: MomentViewModel, chooseArtwork: () -> Unit) {
    val game = model.localGame ?: return
    var editing by rememberSaveable(game.id) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MenuButton("back", 0, onClick = { model.back() }, outlined = true) { Text("← Game details") }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GameArt(game, Modifier.size(88.dp))
            Column(Modifier.weight(1f)) {
                Text(game.title, style = MaterialTheme.typography.headlineSmall)
                Text(game.name, color = Color(0xFFB5C0D1), fontSize = 14.sp)
            }
        }
        Text(when {
            model.saving -> "Saving…"
            model.fileError != null -> model.fileError.orEmpty()
            model.notice != null -> model.notice.orEmpty()
            else -> "Changes apply to this entry only. Clear the title to use the filename."
        }, color = if (model.fileError != null) Color(0xFFFFC6AD) else Color(0xFF9BE3C0))
        MenuButton("title", 10, onClick = { editing = "title" }, outlined = true) { Text("Edit title") }
        MenuButton("description", 20, onClick = { editing = "description" }, outlined = true) {
            Text("Edit description")
        }
        MenuButton("art", 30, onClick = chooseArtwork) {
            Text(if (game.artVersion == 0L) "Choose artwork" else "Replace artwork")
        }
        if (game.artVersion != 0L) {
            MenuButton("removeArt", 40, onClick = {
                model.focusControl("art")
                model.saveArtwork(game.id) { null }
            }, outlined = true) { Text("Remove artwork") }
        }
        if (game.description.isNotBlank()) Text(game.description,
            Modifier.menuControl("notes", 50, onActivate = {}).padding(8.dp))
    }
    val field = editing
    if (field != null && !model.saving) {
        val title = field == "title"
        TextPrompt(
            label = if (title) "Display title" else "Description",
            initial = if (title) game.customTitle else game.description,
            limit = if (title) LocalGame.TITLE_LIMIT else LocalGame.DESCRIPTION_LIMIT,
            dismiss = { editing = null },
            multiline = !title,
        ) { text ->
            editing = null
            if (title) model.saveDetails(text, game.description) else model.saveDetails(game.customTitle, text)
        }
    }
}

/** Route controller A to the focused field or button, never the whole dialog. */
@Composable
private fun Modifier.promptAction(outline: Boolean = true, action: () -> Unit): Modifier {
    val activity = LocalActivity.current as? MainActivity
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        if ((activity?.logicalButton(event.keyCode) ?: event.keyCode) != KeyEvent.KEYCODE_BUTTON_A) return@onPreviewKeyEvent false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) action()
        true
    }.then(if (outline && focused) Modifier.border(3.dp, Color(0xFF83F5D6), RoundedCornerShape(12.dp))
        else Modifier)
}

/** Separate window keeps keyboard input out of the activity's controller menu. */
@Composable
internal fun TextPrompt(
    label: String, initial: String, limit: Int, dismiss: () -> Unit, multiline: Boolean = false,
    confirm: String = "Save", privateInput: Boolean = false, password: Boolean = false, save: (String) -> Unit,
) {
    var input by if (privateInput || password) remember { mutableStateOf(initial) }
        else rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    var pad by rememberSaveable { mutableStateOf(false) }
    val search = confirm == "Search"
    val mode = LocalInputModeManager.current
    val openPad = {
        mode.requestInputMode(InputMode.Keyboard)
        pad = true
    }
    PromptWindow({ if (pad) pad = false else dismiss() }, focus, secure = privateInput || password,
        controllerKeys = if (search && !pad) openPad else null) {
        if (pad) {
            Text(input.ifEmpty { "Search" }, style = MaterialTheme.typography.titleMedium)
            FlowRow {
                ("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789" + " ").forEachIndexed { index, c ->
                    val append = { if (input.length < limit) input += c }
                    TextButton(append, (if (index == 0) Modifier.focusRequester(focus) else Modifier)
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp).promptAction(action = append),
                        contentPadding = PaddingValues(4.dp)) { Text(if (c == ' ') "Space" else c.toString()) }
                }
                val erase = { input = input.dropLast(1) }
                TextButton(erase, Modifier.promptAction(action = erase)) { Text("Delete") }
            }
        } else OutlinedTextField(
            value = input, onValueChange = { if (it.length <= limit) input = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).promptAction(outline = false) { save(input) },
            label = { Text(label) },
            singleLine = !multiline, maxLines = if (multiline) 3 else 1,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, keyboardType = when {
                password -> KeyboardType.Password
                privateInput -> KeyboardType.Uri
                else -> KeyboardType.Text
            }),
            keyboardActions = KeyboardActions(onDone = { save(input) }),
        )
        LaunchedEffect(pad) { focus.requestFocus() }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically) {
            if (!privateInput && !password) Text("${input.length}/$limit", color = Color(0xFFB5C0D1), fontSize = 12.sp)
            val clear = { input = "" }
            val submit = { save(input) }
            if (search && !pad) {
                TextButton(openPad, Modifier.promptAction(action = openPad)) { Text("X  Controller keys") }
            }
            TextButton(onClick = clear, modifier = Modifier.promptAction(action = clear)) { Text("Clear") }
            TextButton(onClick = dismiss, modifier = Modifier.promptAction(action = dismiss)) { Text("Cancel") }
            Button(onClick = submit, modifier = Modifier.promptAction(action = submit)) { Text(confirm) }
        }
    }
}

@Composable
internal fun MetadataPrompt(count: Int, answer: (MetadataChoice) -> Unit) {
    val focus = remember { FocusRequester() }
    val dismiss = { answer(MetadataChoice.LATER) }
    val accept = { answer(MetadataChoice.ONCE) }
    val always = { answer(MetadataChoice.ALWAYS) }
    PromptWindow(dismiss, focus) {
        Text("Download metadata from RoMM?", style = MaterialTheme.typography.headlineSmall)
        val found = if (count == 1) "1 game is" else "$count games are"
        Text("$found missing details or artwork. Moment can check for exact matches and download available descriptions and covers. Your ROMs and edits stay in place.")
        Text("Always download also checks new games in this folder on future scans with this account.")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = dismiss, modifier = Modifier.focusRequester(focus).promptAction(action = dismiss)) {
                Text("Not now")
            }
            Button(onClick = accept, modifier = Modifier.promptAction(action = accept)) { Text("Download metadata") }
            Button(onClick = always, modifier = Modifier.promptAction(action = always)) { Text("Always download") }
        }
    }
}

@Composable
private fun PromptWindow(
    dismiss: () -> Unit, focus: FocusRequester, secure: Boolean = false,
    controllerKeys: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val activity = LocalActivity.current as? MainActivity
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
    )) {
        val dialogView = LocalView.current
        val keyboard = LocalSoftwareKeyboardController.current
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        DisposableEffect(activity, dialogView) {
            val detach = activity?.attachEditor(dialogView)
            onDispose { detach?.invoke() }
        }
        Surface(Modifier.padding(12.dp).widthIn(max = 560.dp).fillMaxWidth().onPreviewKeyEvent { key ->
            val event = key.nativeKeyEvent
            when (activity?.logicalButton(event.keyCode) ?: event.keyCode) {
                // Back can also arrive via the other display, bypassing the
                // dialog's platform back handler and the software keyboard.
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        if (controllerKeys != null && imeVisible) keyboard?.hide() else dismiss()
                    }
                    true
                }
                KeyEvent.KEYCODE_BUTTON_X -> {
                    if (controllerKeys == null) return@onPreviewKeyEvent false
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) {
                        keyboard?.hide()
                        controllerKeys()
                    }
                    true
                }
                else -> false
            }
        }, shape = RoundedCornerShape(20.dp), tonalElevation = 8.dp) {
            Column(Modifier.padding(16.dp).imePadding().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
