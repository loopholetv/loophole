package io.github.loopholetv

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import android.graphics.drawable.ColorDrawable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.mutableStateOf
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.data.settings.orDefaultsOnError
import io.github.loopholetv.i18n.wrapForLanguage
import io.github.loopholetv.player.DisplayModeSwitcher
import io.github.loopholetv.player.enterPictureInPicture
import androidx.compose.runtime.remember
import io.github.loopholetv.ui.nav.StartSlot
import io.github.loopholetv.ui.nav.resolveStartFor
import io.github.loopholetv.ui.nav.showsProfilePicker
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.record.EXTRA_PLAY_CHANNEL
import io.github.loopholetv.record.parsePlayChannel
import androidx.navigation.compose.rememberNavController
import io.github.loopholetv.ui.nav.AppNav
import io.github.loopholetv.ui.nav.startDestination
import io.github.loopholetv.ui.splash.FirstInProcess
import io.github.loopholetv.ui.splash.SplashKeyResult
import io.github.loopholetv.ui.splash.SplashScreen
import io.github.loopholetv.ui.splash.SplashSession
import io.github.loopholetv.ui.splash.shouldShowSplash
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.ui.theme.Palettes
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Whether an activity has been created yet in this process (cold start detection). */
private val firstActivityInProcess = FirstInProcess()

class MainActivity : ComponentActivity() {
    private var splash: SplashSession? = null

    /** This activity's window display mode (frame-rate matching); one per activity, never shared. */
    private val displayModes by lazy { DisplayModeSwitcher(window) }

    private val container get() = (application as LoopholeApp).container

    /** A channel a reminder asked to open (from its notification or overlay), until the navigation takes it. */
    private val playRequest = mutableStateOf<ChannelRef?>(null)
    private var started = false

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapForLanguage(newBase))
    }

    /** A language or layout direction change is handled in place; one made on the TV's app-language page is adopted. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (application as LoopholeApp).adoptSystemLanguage()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as LoopholeApp
        val repo = app.container.playlistRepository
        if (savedInstanceState == null) takePlayRequest(intent)

        // Cold start only; a configuration change recreates the activity without it. While the
        // splash shows, a start channel opened behind it does not connect (the session's gate).
        val session = SplashSession(app.container.startGate)
        val firstInProcess = firstActivityInProcess.take()
        session.begin(shouldShowSplash(savedInstanceState != null, firstInProcess))
        splash = session
        // The update check runs once per process, after the splash (it waits on the start gate).
        if (firstInProcess) app.container.updater.onColdStart()

        // Decide the start screen from the DB before showing any NavHost (no flash of the wrong
        // screen), and kick off the once-per-process background refresh only if a playlist exists.
        // This runs behind the splash, independent of composition.
        val hasPlaylist = mutableStateOf<Boolean?>(null)
        var skipped = false
        // One-shot (StartSlot): taken by the first guide composition, so a later return to the guide
        // (e.g. all playlists deleted -> onboarding -> new playlist) can't replay it.
        var startSlot = StartSlot(null)
        val fresh = savedInstanceState == null
        // Whether "Who's watching?" comes first; known together with [hasPlaylist].
        var pick = false
        // Whether the profile in use is a Kids profile, known with [hasPlaylist]: it has no first-start screens.
        var kidsAtStart = false
        // A fresh start may turn out to need the profile page: until that is known nothing is taken from other TVs.
        if (fresh) app.container.holds.set(HoldReasons.Reason.PICKER, true)
        lifecycleScope.launch {
            // Channel visibility must reflect the PIN being asked for again before any screen reads it.
            // A failed start-up lock throws here, so nothing is shown from stale visibility.
            app.container.parentalReady.await()
            val exists = repo.playlists().first().isNotEmpty()
            // Resolve before the refresh starts so it cannot remove the channel in between;
            // never on recreation.
            val c = app.container
            pick = showsProfilePicker(fresh, c.profiles.profiles.value.size, c.profiles.kidsAtExit.value)
            kidsAtStart = c.profiles.isKids.value
            if (fresh) c.holds.set(HoldReasons.Reason.PICKER, pick)
            // With a choice to make, the start channel is found after it, from the chosen profile's history.
            if (exists && fresh && !pick) startSlot = StartSlot(resolveStartFor(c, c.currentProfile()))
            if (exists) app.startupRefresher.start() else app.startupRefresher.markFilledWithoutPlaylists()
            skipped = app.container.settingsStore.settings.orDefaultsOnError().first().onboardingSkipped
            hasPlaylist.value = exists
        }

        // A picture-in-picture window must not hold the TV at the stream's frame rate while
        // another app is full screen behind it; full screen asks again once it settles.
        addOnPictureInPictureModeChangedListener {
            if (it.isInPictureInPictureMode) displayModes.restore()
            // The setup screens can't show in the small window: other TVs' requests are refused meanwhile.
            app.container.setupController.setPaused(it.isInPictureInPictureMode)
            // Home on the full-screen player only pauses the activity: lock here, as onStop would.
            if (shouldRelockOnPipChange(it.isInPictureInPictureMode)) app.container.parentalLock.onLeftApp()
            updateForeground()
        }
        // The notification permission is asked for once, when a reminder is first booked.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.container.scheduleRepository.askNotifications.collect { askForNotificationsOnce() }
            }
        }
        // The sleep timer has stopped playback: a picture-in-picture window would stay open, black.
        lifecycleScope.launch {
            app.container.sleepTimer.expired.collect {
                if (shouldCloseWindowOnSleepExpiry(isInPictureInPictureMode)) moveTaskToBack(true)
            }
        }

        setContent {
            val settingsFlow = remember { app.container.settingsStore.settings.orDefaultsOnError() }
            // Starts from the stored settings, so a recreated activity opens in the right theme.
            // The language starts from the synchronous mirror: the snapshot's default is "Follow the TV".
            val initialSettings = remember {
                val s = app.container.settingsSnapshot.current
                s.copy(appearance = s.appearance.copy(language = app.container.appLocale.language))
            }
            val settings by settingsFlow.collectAsState(initial = initialSettings)
            // The window shows behind the app while it starts and returns: it takes the theme's
            // background, so a light theme doesn't flash dark. The opaque splash covers it, so then
            // the fill is skipped.
            val windowColor = Palettes.of(settings.appearance.theme).background.toArgb()
            val splashVisible = session.visible
            DisposableEffect(windowColor, splashVisible) {
                window.setBackgroundDrawable(if (splashVisible) null else ColorDrawable(windowColor))
                onDispose {}
            }
            LoopholeTheme(settings.appearance) {
                val decided = hasPlaylist.value
                Box(Modifier.fillMaxSize()) {
                    // The next screen composes under the splash (at launch, or once the logo has
                    // settled) and is drawn only once the splash starts to fade.
                    Box(
                        Modifier.fillMaxSize()
                            .drawWithContent { if (session.drawContentUnder) drawContent() }
                            .background(Tokens.Background),
                    ) {
                        if (decided != null && session.contentAllowed) {
                            LaunchedEffect(Unit) { session.onContentComposed(SystemClock.uptimeMillis()) }
                            AppNav(
                                rememberNavController(), startDestination(decided, skipped, pick, kidsAtStart),
                                startPlayback = startSlot, confirmExit = settings.confirmExit,
                                playChannel = playRequest.value, onPlayChannelHandled = { playRequest.value = null },
                                afterPick = startDestination(decided, skipped),
                            )
                        }
                    }
                    if (session.visible) SplashScreen(session)
                }
            }
        }
    }

    /** A reminder's Watch while Loophole is open arrives here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takePlayRequest(intent)
    }

    private fun takePlayRequest(intent: Intent?) {
        val ref = parsePlayChannel(intent?.getStringExtra(EXTRA_PLAY_CHANNEL)) ?: return
        // Not again if the activity is recreated.
        intent?.removeExtra(EXTRA_PLAY_CHANNEL)
        playRequest.value = ref
    }

    private suspend fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (container.settingsStore.current().askedNotifications) return
        container.settingsStore.update { it.copy(askedNotifications = true) }
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Reminders show inside Loophole only while it is on screen and not in a picture-in-picture window. */
    private fun updateForeground() {
        container.uiForeground = started && !isInPictureInPictureMode
        // A reminder kept for the profile page goes out the background way once the app is not in front.
        if (!container.uiForeground) container.reminders.postHeldAway()
    }

    /** While the splash shows, a remote key skips it; that key never reaches the screen below. */
    // Activity.dispatchKeyEvent is public platform API; lint flags it only through the
    // androidx.core ComponentActivity override.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = event.action
        if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
            val session = splash
            val result = session?.onKey(
                action == KeyEvent.ACTION_DOWN, event.keyCode, event.repeatCount, SystemClock.uptimeMillis(),
            )
            if (result != null && result != SplashKeyResult.PASS) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Other TVs can find this one, and it them, only while Loophole is on screen. */
    override fun onStart() {
        super.onStart()
        started = true
        container.activityStarted = true
        updateForeground()
        // The setup copy's routes are on the cast server before it starts (added once; later calls do nothing).
        container.setupController.register()
        // The picture-in-picture callback doesn't always arrive when its window closes.
        container.setupController.setPaused(isInPictureInPictureMode)
        container.castController.onForeground(true)
        container.phoneServer.onForeground(true)
    }

    override fun onResume() {
        super.onResume()
        container.setupController.setPaused(isInPictureInPictureMode)
        // Back from the install-permission screen or the system installer.
        container.updater.onResumed()
    }

    /** Home while the full-screen player plays opens picture-in-picture, when that is turned on. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val c = container
        val enter = shouldEnterPipOnLeave(
            pipOnHome = c.settingsSnapshot.current.playback.pipOnHome,
            playerShowing = c.pipGate.playerShowing,
            state = c.playback.state.value,
            supported = c.pipSupported,
        )
        if (enter) enterPictureInPicture(this)
    }

    /**
     * Leaving the app (Home, another app, screen off, or closing the picture-in-picture window)
     * ends this TV's cast or leaves the one it follows, stops the stream and the sleep timer and
     * gives the display back its own mode; screens restart playback on return. Picture-in-picture
     * itself only pauses the activity (and locks again, from its mode-change listener).
     */
    override fun onDestroy() {
        // Back out of the start page ends the activity with the page's hold on; nothing else would clear it. A
        // recreation keeps it, for the next activity's page to decide.
        if (isFinishing) container.holds.set(HoldReasons.Reason.PICKER, false)
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        started = false
        container.activityStarted = false
        updateForeground()
        if (shouldReleaseOnStop(isChangingConfigurations)) {
            val c = container
            // First, so the other TVs hear "stopped casting" rather than seeing the stream stop.
            c.castController.onForeground(false)
            c.phoneServer.onForeground(false)
            c.playback.stop()
            // The grid's pictures are let go of too and the set is kept, to open again when the app is back.
            io.github.loopholetv.multiview.releaseGridOnStop({ c.multiviewIfBuilt() }, c.mainScope)
            c.sleepTimer.cancel()
            c.parentalLock.onLeftApp()
            displayModes.restore()
        }
    }
}
