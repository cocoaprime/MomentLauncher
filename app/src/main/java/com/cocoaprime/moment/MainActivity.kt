package com.cocoaprime.moment

import android.annotation.SuppressLint
import android.app.Presentation
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.view.InputDevice
import com.cocoaprime.moment.state.GridStep
import com.cocoaprime.moment.state.MomentViewModel.Sheet
import kotlinx.coroutines.delay
import kotlin.math.abs
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupWindow
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.cocoaprime.moment.state.NavigationStore
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import com.cocoaprime.moment.state.MenuNavigator
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.catalog.LibraryProblem
import com.cocoaprime.moment.catalog.FileFingerprint
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.home.LibraryTask
import com.cocoaprime.moment.launch.EmulatorProfile
import com.cocoaprime.moment.launch.Route
import com.cocoaprime.moment.launch.RetroLaunch
import com.cocoaprime.moment.catalog.Artwork
import com.cocoaprime.moment.catalog.LocalGameStore
import com.cocoaprime.moment.launch.ControllerReturn
import com.cocoaprime.moment.launch.DolphinLaunchIntent
import com.cocoaprime.moment.launch.DolphinSessionActivity
import com.cocoaprime.moment.ui.DisplayInfo
import com.cocoaprime.moment.ui.MomentScreen
import com.cocoaprime.moment.ui.ReturnToDolphin
import com.cocoaprime.moment.ui.theme.MomentTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private companion object { const val COMPANION_TARGET = "activeDolphinDisplay" }
    private val dolphinPackage = DolphinLaunchIntent.PACKAGE
    private val choices by lazy { NavigationStore(applicationContext) }
    private val model: MomentViewModel by viewModels {
        viewModelFactory {
            initializer {
                val saved = choices.load()
                val home = isLauncherEntry(intent)
                val initial = if (home && saved.page == Page.REMOTE) saved.copy(page = Page.CATALOGUE) else saved
                MomentViewModel(initial, choices::save, gameStore, initialRecent = choices.recent(),
                    offerSetup = choices.offerSetup, startOnPlatforms = home)
            }
        }
    }
    private val menuNavigator by lazy { MenuNavigator(model) }
    private val gameStore by lazy { LocalGameStore.get(applicationContext) }
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private var presentation: MomentPresentation? = null
    private var displays by mutableStateOf<List<DisplayInfo>>(emptyList())
    private var secondaryDisplayId by mutableStateOf<Int?>(null)
    private var displayError by mutableStateOf<String?>(null)
    private var localError: String?
        get() = model.launchError
        set(value) { model.launchError = value }
    private var consumeBackKeyUp = false
    private var externalLaunchActive by mutableStateOf(false)
    private var externalGameDisplayId: Int? = null
    private var returnSession by mutableStateOf<Int?>(null)
    private var returnIssue by mutableStateOf(false)
    private val controllerReturn = ControllerReturn()
    private var openedFromIcon = false
    private var topForInput = false
    private var editor: View? = null
    private var passiveTouches: PopupWindow? = null

    private var relinkId: Long? = null
    private var pickerPlatform: GamePlatform? = null
    private var artworkId: Long? = null
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = artworkId
        artworkId = null
        if (uri != null && id != null) {
            val resolver = applicationContext.contentResolver
            model.saveArtwork(id) { Artwork.read(resolver, uri) }
        }
    }
    private var changingRoot = false
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val replace = changingRoot
        changingRoot = false
        if (tree != null) model.scanFolder(tree, replace = replace)
    }
    private val pickGame = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = relinkId
        val platform = pickerPlatform
        relinkId = null
        pickerPlatform = null
        if (uri != null && platform != null) {
            val store = gameStore
            model.importGame { store.pick(uri, target, platform) }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshDisplays()
        override fun onDisplayRemoved(displayId: Int) = refreshDisplays()
        override fun onDisplayChanged(displayId: Int) = refreshDisplays()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        if (savedInstanceState?.containsKey(COMPANION_TARGET) == true) {
            externalGameDisplayId = savedInstanceState.getInt(COMPANION_TARGET)
        }
        if (savedInstanceState == null) {
            openedFromIcon = isLauncherEntry(intent)
            handleReturn(intent)
        }
        changingRoot = savedInstanceState?.getBoolean("changingRoot") == true
        pickerPlatform = GamePlatform.fromId(savedInstanceState?.getString("pickerPlatform"))
        relinkId = savedInstanceState?.getLong("relinkId")?.takeIf { it > 0 }
        artworkId = savedInstanceState?.getLong("artworkId")?.takeIf { it > 0 }
        setContent {
            MomentTheme {
                // Include the asynchronous library read in Android's time to full display.
                // Artwork and optional network access do not block navigation.
                ReportDrawnWhen { !model.loading }
                BackHandler(enabled = externalLaunchActive) {
                    if (returnSession != null) moveTaskToBack(true)
                }
                BackHandler(enabled = !externalLaunchActive && !model.loading && !model.loadFailed &&
                    (model.page != Page.CATALOGUE || !model.atHome || model.sheet != null || model.verifyingLaunch != null)) { model.back() }
                if (returnSession != null) ReturnToDolphin(returnIssue, ::returnToDolphin)
                else MomentScreen(
                    model, true, secondaryDisplayId != null, displays, currentDisplayId(), secondaryDisplayId,
                    displayError, localError, canLaunchOnSecondDisplay(), ::openGamePicker, ::playLocalGame, menuNavigator,
                    passive = externalLaunchActive,
                )
            }
        }
        keepMenuKeyFocus(findViewById(android.R.id.content))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // This is only a hint for a recreated window. A cold open never resumes a game.
        externalGameDisplayId?.let { outState.putInt(COMPANION_TARGET, it) }
        pickerPlatform?.let { outState.putString("pickerPlatform", it.id) }
        relinkId?.let { outState.putLong("relinkId", it) }
        outState.putBoolean("changingRoot", changingRoot)
        artworkId?.let { outState.putLong("artworkId", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (!externalLaunchActive) model.foreground()
        if (!externalLaunchActive) model.updates?.checkUpdates(automatic = true)
        restoreIfGameEnded(requestInput = openedFromIcon)
        openedFromIcon = false
        getSystemService(InputManager::class.java).registerInputDeviceListener(padListener, null)
        displayManager.registerDisplayListener(displayListener, null)
        refreshDisplays()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (com.cocoaprime.moment.home.HomeCatalogueRequest.consume() && !externalLaunchActive &&
            !DolphinSessionActivity.hasGameOnTop(this)) model.openHomeCatalogue()
        window.decorView.post {
            protectCompanion()
            restoreController()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) resetPad()
        if (hasFocus && controllerReturn.pending) window.decorView.post { restoreController() }
    }

    override fun onPause() {
        resetPad()
        super.onPause()
    }

    override fun onStop() {
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(padListener)
        model.background()
        controllerReturn.cancel()
        removeCompanionGuard()
        model.cancelVerification?.invoke()
        displayManager.unregisterDisplayListener(displayListener)
        if (!externalLaunchActive) dismissPresentation()
        if (!isChangingConfigurations) gameStore.covers.trim()
        super.onStop()
    }

    override fun onDestroy() {
        dismissPresentation()
        super.onDestroy()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topForInput = isTopResumedActivity
        if (!isTopResumedActivity) controllerReturn.cancel()
        if (isTopResumedActivity && externalLaunchActive) {
            restoreIfGameEnded()
            refreshDisplays()
            if (controllerReturn.pending) window.decorView.post { restoreController() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        controllerReturn.cancel()
        restoreIfGameEnded(requestInput = isLauncherEntry(intent))
        handleReturn(intent)
        refreshDisplays()
    }

    // Home's Return action raises the game itself. Never repeat that handoff on a
    // passive focus change, activity recreation, or an intent restored from Recents.
    private fun isLauncherEntry(intent: Intent): Boolean =
        intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            !DolphinSessionActivity.fromHistory(intent)

    // Android's launcher icon can bring the library forward while Dolphin is still alive.
    // A saved display ID is only a hint. Recheck this package's actual private task first.
    private fun restoreIfGameEnded(requestInput: Boolean = false) {
        val active = runCatching { DolphinSessionActivity.gameTask(this)?.taskInfo }.getOrNull()
        if (active == null || active.taskId < 0 || active.numActivities <= 1) {
            endExternalPlay()
            return
        }
        val origin = currentDisplayId()
        if (!DolphinSessionActivity.needsCompanionTask(active.baseIntent)) {
            // Once the library is in front on the same display, only an explicit Return
            // may bring the game back. No second Play or navigation behind this screen.
            if (!externalLaunchActive || externalGameDisplayId != origin) beginExternalPlay(origin)
            returnSession = active.taskId
            controllerReturn.cancel()
            return
        }
        val target = externalGameDisplayId?.takeIf { it != origin && displayManager.getDisplay(it) != null }
            ?: displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .firstOrNull { it.displayId != origin }?.displayId
        if (target == null) {
            endExternalPlay()
            return
        }
        if (!externalLaunchActive || externalGameDisplayId != target) beginExternalPlay(target)
        returnSession = null
        controllerReturn.reconcile(active.taskId, requestInput)
    }

    private fun restoreController() {
        val id = controllerReturn.takeIfReady(
            topForInput, hasWindowFocus(), lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) ?: return
        if (!DolphinSessionActivity.resumeExisting(this, id)) {
            restoreIfGameEnded()
            refreshDisplays()
        }
    }

    private fun returnToDolphin() {
        val id = returnSession ?: return
        if (!DolphinSessionActivity.resumeExisting(this, id)) {
            restoreIfGameEnded()
            refreshDisplays()
            returnIssue = returnSession != null
        }
    }

    private fun handleReturn(intent: Intent) {
        // The launcher is exported. Never render arbitrary extras or start games from incoming data.
        if (intent.action == DolphinSessionActivity.FAILED) {
            localError = "Dolphin could not be opened. Check your game and emulator, then try again."
        }
    }

    /** A null destination hands both displays to a DS emulator with its own presentation. */
    private fun beginExternalPlay(displayId: Int?) {
        externalGameDisplayId = displayId
        externalLaunchActive = true
        if (displayId == null) {
            dismissPresentation()
            return
        }
        if (displayId != currentDisplayId()) {
            dismissPresentation()
            protectCompanion()
        } else {
            presentation?.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
    }

    /** Keep the activity as Android's key target for its own display. A key explicitly
     * addressed there must be consumed, not left waiting for a focusable window. A
     * non-focusable child of this window absorbs touches over the passive artwork
     * without transferring the user's controller from the game on the other panel. */
    @SuppressLint("ClickableViewAccessibility") // Input shield only. There is no click or accessibility action.
    private fun protectCompanion() {
        val target = externalGameDisplayId ?: return
        val decor = window.decorView
        if (target == currentDisplayId() || passiveTouches != null || !decor.isAttachedToWindow ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val fill = ViewGroup.LayoutParams.MATCH_PARENT
        val shield = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val guard = PopupWindow(shield, fill, fill, false).apply {
            setTouchInterceptor { _, _ -> true }
        }
        try {
            guard.showAtLocation(decor, Gravity.NO_GRAVITY, 0, 0)
            passiveTouches = guard
        } catch (_: WindowManager.BadTokenException) {
            // This window is being replaced. The new activity installs its own child.
        }
    }

    private fun removeCompanionGuard() {
        passiveTouches?.dismiss()
        passiveTouches = null
    }

    private fun endExternalPlay() {
        model.refreshRecent(choices.recent())
        externalLaunchActive = false
        externalGameDisplayId = null
        returnSession = null
        controllerReturn.cancel()
        returnIssue = false
        removeCompanionGuard()
        presentation?.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        (externalLaunchActive && returnSession == null) || super.dispatchTouchEvent(event)

    private fun canLaunchOnSecondDisplay(): Boolean =
        secondaryDisplayId != null && packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)

    private fun openGamePicker(platform: GamePlatform) {
        if (model.writing || checkingGame) return
        localError = null
        if (model.page == Page.FOLDER) {
            changingRoot = model.focusedControl() == "change"
            pickFolder.launch(model.folder?.tree)
            return
        }
        if (model.page == Page.EDIT) {
            artworkId = model.localGame?.id ?: return
            pickImage.launch(arrayOf("image/*"))
            return
        }
        pickerPlatform = platform
        relinkId = if (model.page == Page.LOCAL_DETAILS) model.localGame?.id else null
        pickGame.launch(arrayOf("*/*"))
    }

    private var checkingGame = false

    private fun playLocalGame() {
        val origin = model.page
        val tile = if (model.gridEnabled) model.gridKey else null
        if (tile == null && origin != Page.LOCAL_DETAILS && origin != Page.REMOTE_DETAILS) return
        val game = model.launchGame ?: return
        val record = when {
            origin == Page.REMOTE_DETAILS -> model.browser?.selected ?: return
            tile != null -> model.gridRemote
            else -> null
        }
        val link = record?.let { model.linkFor(it) ?: return }
        if (checkingGame || model.writing || externalLaunchActive || game.missing) return
        if (DolphinSessionActivity.hasGameOnTop(this)) {
            restoreIfGameEnded(requestInput = true)
            refreshDisplays()
            restoreController()
            return
        }
        val fingerprint = link?.let { FileFingerprint(it.size, it.sha1) }
            ?: game.download?.let { FileFingerprint(it.size, it.sha1) }
        model.clearFileError()
        checkingGame = true
        lifecycleScope.launch {
            val route = model.route(game.platform, game.key)
            val profile = route?.adapter
            if (profile == null) {
                checkingGame = false
                localError = "No compatible launch route. Review Emulator settings."
                return@launch
            }
            val job = coroutineContext.job
            if (fingerprint != null) {
                model.verifyingLaunch = 0
                model.cancelVerification = { job.cancel() }
            }
            var companions = emptyList<android.net.Uri>()
            val (readable, issue) = try {
                withContext(Dispatchers.IO) {
                    val available = profile.availabilityError(packageManager)
                    val checked = if (fingerprint != null && available == null) {
                        // Both a verified link and a private installation must still identify
                        // the expected file at Play time, even after an offline restart.
                        var last = -1
                        val report: (Long) -> Unit = { bytes ->
                            ensureActive()
                            val percent = (bytes.toDouble() / fingerprint.length * 100).toInt()
                            if (percent != last) {
                                last = percent
                                launch(Dispatchers.Main.immediate) { model.verifyingLaunch = percent }
                            }
                        }
                        val verified = if (link?.disc != null) gameStore.verifiedDisc(game, link.disc, report)
                            else gameStore.verifiedGame(game, fingerprint, report)
                        verified to null
                    } else gameStore.readableGame(game) to available
                    val document = checked.first
                    if (available == null && document != null) {
                        try {
                            companions = gameStore.validateLaunch(document)
                        } catch (problem: LibraryProblem) {
                            return@withContext document to problem.explanation
                        }
                    }
                    checked
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                null to ((error as? LibraryProblem)?.explanation ?: "Could not read this game. Check the file and retry.")
            } finally {
                checkingGame = false
                if (fingerprint != null) {
                    model.verifyingLaunch = null
                    model.cancelVerification = null
                }
            }
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                model.page != origin || model.launchGame != game || model.writing ||
                (record != null && (model.linkFor(record) != link ||
                    (if (tile != null) model.gridRemote else model.browser?.selected) != record)) ||
                (if (tile == null) model.focusedControl() != "play" else !model.gridEnabled || model.gridKey != tile)) return@launch
            if (tile != null && (readable == null || issue != null)) model.confirm()
            if (readable == null) {
                if (game.download != null) {
                    localError = "Saved copy unavailable or changed. Remove the download and retry from RoMM."
                    model.flagDownload(game)
                } else if (link == null) model.requestRepair("File unavailable. Restore storage or choose the game again.")
                else localError = issue ?: "File unavailable. Open local details to restore access."
                return@launch
            }
            if (issue != null) {
                localError = issue
                return@launch
            }
            when (profile) {
                EmulatorProfile.DOLPHIN -> launchDolphin(readable)
                else -> launchExternal(readable, profile, route, companions)
            }
        }
    }

    private fun launchExternal(game: LocalGame, profile: EmulatorProfile, route: Route, companions: List<android.net.Uri>) {
        if (route.core != null && RetroLaunch.serialize(game.uri) == null) {
            localError = "RetroArch needs a supported game in your Android storage folder. Rescan the library folder."
            return
        }
        // External emulators own their displays until normal exit. Grant this intent only.
        try {
            val request = profile.request(this, game, route, companions)
            beginExternalPlay(null)
            startActivity(request)
        } catch (_: RuntimeException) {
            endExternalPlay()
            refreshDisplays()
            localError = "Couldn’t start ${profile.label}. Check the chosen version and open this file in the emulator first."
            return
        }
        choices.recordLaunch(game.id)
    }

    private fun launchDolphin(game: LocalGame) {
        val origin = currentDisplayId()
        val targetDisplayId = if (model.playOnSecondDisplay && canLaunchOnSecondDisplay())
            secondaryDisplayId ?: origin else origin
        val intent = DolphinSessionActivity.createIntent(this, game, origin, targetDisplayId)
        try {
            val options = if (packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
                val manager = getSystemService(ActivityManager::class.java)
                if (!manager.isActivityStartAllowedOnDisplay(this, targetDisplayId, intent)) {
                    localError = "Android does not allow Dolphin to start on display $targetDisplayId. Choose the other display."
                    return
                }
                ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
            } else null
            // Dolphin's MainActivity forwards the URI to its non-exported emulation activity.
            // Keep a scoped package grant while this document remains on the shelf.
            grantUriPermission(dolphinPackage, game.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            beginExternalPlay(targetDisplayId)
            startActivity(intent, options)
        } catch (error: ActivityNotFoundException) {
            endExternalPlay()
            refreshDisplays()
            runCatching { revokeUriPermission(dolphinPackage, game.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            localError = "Dolphin's launcher activity is unavailable in this installed version."
        } catch (error: SecurityException) {
            endExternalPlay()
            refreshDisplays()
            runCatching { revokeUriPermission(dolphinPackage, game.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            localError = "Android denied access. Choose the file again and check Dolphin."
        } catch (error: IllegalArgumentException) {
            endExternalPlay()
            refreshDisplays()
            runCatching { revokeUriPermission(dolphinPackage, game.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            localError = "Android rejected the display request. Choose the other display."
        }
    }

    private fun currentDisplayId(): Int = display?.displayId ?: Display.DEFAULT_DISPLAY

    private fun refreshDisplays() {
        externalGameDisplayId?.let { id ->
            if (displayManager.getDisplay(id) == null) endExternalPlay()
        }
        val eligibleIds = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { it.displayId != currentDisplayId() && it.state == Display.STATE_ON }
            .map { it.displayId }
            .toSet()
        displays = displayManager.displays.map { display ->
            val mode = display.mode
            DisplayInfo(
                display.displayId, display.name, mode.physicalWidth, mode.physicalHeight,
                mode.refreshRate, display.rotation, displayStateName(display.state), display.flags,
                display.displayId in eligibleIds,
            )
        }
        val candidate = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId in eligibleIds }
        // Never layer a Presentation above the game or WatermelonDS's second window.
        if (externalLaunchActive && (externalGameDisplayId == null || candidate?.displayId == externalGameDisplayId)) {
            dismissPresentation()
            return
        }
        if (candidate?.displayId == secondaryDisplayId && presentation?.isShowing == true) return
        dismissPresentation()
        displayError = null
        if (candidate != null) {
            try {
                val next = MomentPresentation(this, candidate)
                next.show()
                presentation = next
                secondaryDisplayId = candidate.displayId
            } catch (error: WindowManager.InvalidDisplayException) {
                displayError = error.message ?: "Display ${candidate.displayId} rejected the presentation"
            } catch (error: SecurityException) {
                displayError = error.message ?: "Presentation was not permitted"
            }
        }
    }

    private fun dismissPresentation() {
        presentation?.dismiss()
        presentation = null
        secondaryDisplayId = null
    }

    // A touch on a Presentation can leave Android sending controller and IME
    // input to that display even after the activity has shown its text dialog.
    internal fun attachEditor(view: View): () -> Unit {
        resetPad()
        editor = view
        focusEditorDisplay()
        return { if (editor === view) editor = null }
    }

    private fun focusEditorDisplay() {
        if (editor == null || presentation == null || externalLaunchActive ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        // A touch can change the focused display before the top-resumed
        // callback. Give this explicit edit request to the visible library
        // even if Android still considers its activity top-resumed.
        runCatching { LibraryTask.find(this, taskId)?.moveToFront() }
    }

    // Activity's public key-dispatch override is inherited through AndroidX Core's
    // restricted implementation class. Keep dispatch before native focus so a
    // controller confirm cannot also activate a different Compose control.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handleInput(event, false) || super.dispatchKeyEvent(event)

    private val padListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) = resetPad()
        override fun onInputDeviceChanged(deviceId: Int) = resetPad()
    }
    private var repeatJob: kotlinx.coroutines.Job? = null
    private var direction: GridStep? = null
    private val triggers = mutableSetOf<Int>()
    private var heldDirection = 0
    private var heldHome = false
    private var heldPage: Page? = null
    private var heldSheet: Sheet? = null

    private fun resetPad() {
        repeatJob?.cancel()
        direction = null
        heldDirection = 0
        triggers.clear()
    }

    private fun move(step: GridStep) {
        if (model.onGrid && model.sheet == null && menuNavigator.grid != null) menuNavigator.step(step)
        else if (step != GridStep.NEXT && step != GridStep.PREVIOUS) {
            menuNavigator.move(if (step == GridStep.LEFT || step == GridStep.UP) -1 else 1)
        }
    }

    private fun trigger(code: Int, pressed: Boolean) {
        if (!pressed) triggers.remove(code)
        else if (triggers.add(code) && model.gridEnabled) {
            move(if (code == KeyEvent.KEYCODE_BUTTON_L2) GridStep.PREVIOUS else GridStep.NEXT)
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        padMotion(event) || super.dispatchGenericMotionEvent(event)

    private fun padMotion(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.action != MotionEvent.ACTION_MOVE ||
            externalLaunchActive || editor != null || model.searching || model.loading || model.loadFailed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        fun axis(first: Int, second: Int): Float {
            val a = event.getAxisValue(first)
            val b = event.getAxisValue(second)
            return if (abs(a) >= abs(b)) a else b
        }
        trigger(KeyEvent.KEYCODE_BUTTON_L2, axis(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) > .55f)
        trigger(KeyEvent.KEYCODE_BUTTON_R2, axis(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS) > .55f)
        val x = axis(MotionEvent.AXIS_X, MotionEvent.AXIS_HAT_X)
        val y = axis(MotionEvent.AXIS_Y, MotionEvent.AXIS_HAT_Y)
        val next = when {
            heldDirection != 0 || maxOf(abs(x), abs(y)) < .35f -> null
            maxOf(abs(x), abs(y)) < .55f -> direction
            abs(x) > abs(y) -> if (x < 0) GridStep.LEFT else GridStep.RIGHT
            else -> if (y < 0) GridStep.UP else GridStep.DOWN
        }
        if (direction == next) return true
        repeatJob?.cancel()
        direction = next
        if (next != null) {
            val page = model.page
            val layer = model.sheet
            val home = model.atHome
            move(next)
            repeatJob = lifecycleScope.launch {
                delay(320)
                while (page == model.page && layer == model.sheet && home == model.atHome && !externalLaunchActive &&
                    editor == null && !model.searching && model.metadataPromptCount == 0) {
                    move(next)
                    delay(95)
                }
            }
        }
        return true
    }

    internal fun logicalButton(code: Int): Int = if (!model.swapButtons) code else when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
        KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
        else -> code
    }

    @SuppressLint("GestureBackNavigation")
    internal fun handleInput(event: KeyEvent, fromPresentation: Boolean): Boolean {
        if (event.isSystem && event.keyCode != KeyEvent.KEYCODE_BACK &&
            event.keyCode != KeyEvent.KEYCODE_MENU && event.keyCode != KeyEvent.KEYCODE_SEARCH) return false
        val code = logicalButton(event.keyCode)
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0 && !event.isCanceled
        val confirm = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_BUTTON_A ||
            code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B
        if (externalLaunchActive) {
            if (!fromPresentation && returnSession != null && first) {
                if (confirm) returnToDolphin() else if (back) moveTaskToBack(true)
            }
            return true
        }
        editor?.let {
            if (it.isAttachedToWindow) it.dispatchKeyEvent(event)
            return true
        }
        if (model.searching || model.metadataPromptCount > 0) return true
        if (model.loading || model.loadFailed) {
            if (model.loadFailed && first && confirm) model.loadLibrary()
            return code != KeyEvent.KEYCODE_BACK
        }
        if (back) {
            if (!down) return (fromPresentation || consumeBackKeyUp).also { consumeBackKeyUp = false }
            if (!first) return true
            consumeBackKeyUp = model.back() || fromPresentation
            if (!consumeBackKeyUp && code != KeyEvent.KEYCODE_BACK) {
                finish()
                consumeBackKeyUp = true
            }
            return consumeBackKeyUp
        }
        if (confirm) {
            if (first) menuNavigator.activate()
            return true
        }
        val step = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> GridStep.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> GridStep.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> GridStep.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> GridStep.RIGHT
            else -> null
        }
        if (step != null) {
            if (!down) {
                if (heldDirection == code) heldDirection = 0
            } else if (direction == null) {
                if (first) {
                    heldDirection = code
                    heldHome = model.atHome
                    heldPage = model.page
                    heldSheet = model.sheet
                }
                if (heldDirection == code && heldHome == model.atHome && heldPage == model.page && heldSheet == model.sheet) move(step)
            }
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 -> if (first || !down) trigger(code, down)
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> if (first && model.gridEnabled)
                menuNavigator.switchPlatform(if (code == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1)
            KeyEvent.KEYCODE_BUTTON_START -> if (first) model.openSheet(Sheet.MENU)
            KeyEvent.KEYCODE_BUTTON_SELECT -> if (first) model.openSheet(Sheet.VIEW)
            KeyEvent.KEYCODE_BUTTON_X -> if (first && model.gridEnabled && !model.atHome && model.gridKey != null) model.confirm()
            KeyEvent.KEYCODE_BUTTON_Y -> if (first && model.gridEnabled && !model.atHome && model.gridKey != null) model.toggleFavourite()
            KeyEvent.KEYCODE_SEARCH -> if (first && model.gridEnabled) model.beginSearch()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_F1 -> if (first && model.sheet == null) model.showDiagnostics()
            else -> return false
        }
        return true
    }

    private fun displayStateName(state: Int) = when (state) {
        Display.STATE_ON -> "on"
        Display.STATE_OFF -> "off"
        Display.STATE_DOZE -> "doze"
        Display.STATE_DOZE_SUSPEND -> "doze suspend"
        else -> "unknown ($state)"
    }

    private class MomentPresentation(private val activity: MainActivity, display: Display) : Presentation(activity, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val view = ComposeView(context).apply {
                id = View.generateViewId()
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            }
            view.setViewTreeLifecycleOwner(activity)
            view.setViewTreeViewModelStoreOwner(activity)
            view.setViewTreeSavedStateRegistryOwner(activity)
            view.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides activity) {
                    MomentTheme {
                        MomentScreen(
                            activity.model, false, true, activity.displays,
                            activity.currentDisplayId(), display.displayId,
                            activity.displayError, activity.localError, activity.canLaunchOnSecondDisplay(),
                            activity::openGamePicker, activity::playLocalGame, activity.menuNavigator,
                            passive = activity.externalLaunchActive,
                        )
                    }
                }
            }
            setContentView(view)
            keepMenuKeyFocus(view)
            if (activity.externalLaunchActive) window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
            activity.padMotion(event) || super.dispatchGenericMotionEvent(event)

        override fun dispatchKeyEvent(event: KeyEvent): Boolean =
            activity.handleInput(event, true) || super.dispatchKeyEvent(event)

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (activity.externalLaunchActive) return true
            if (activity.editor != null) {
                if (event.actionMasked == MotionEvent.ACTION_UP) activity.focusEditorDisplay()
                return true
            }
            return activity.model.searching || super.dispatchTouchEvent(event)
        }
    }
}

// Android can consume the first direction after touch to establish native focus.
// Keep a focusable host inside each window so our ordered menu receives that key.
private fun keepMenuKeyFocus(host: ViewGroup) {
    host.isFocusableInTouchMode = true
    host.requestFocus()
}
