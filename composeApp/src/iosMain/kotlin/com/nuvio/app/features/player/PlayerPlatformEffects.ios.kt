package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import platform.AVFAudio.AVAudioSession
import platform.AVKit.AVPictureInPictureController
import platform.AVFAudio.outputVolume
import platform.Foundation.NSNotificationCenter
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIScreen
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIWindowScene
import platform.UIKit.UISlider

private const val playerPictureInPictureDidStartNotification = "NuvioPlayerPictureInPictureDidStart"
private const val playerPictureInPictureDidStopNotification = "NuvioPlayerPictureInPictureDidStop"
// Posted by the PiP button; PlayerPictureInPictureController.swift observes it
// and calls startPictureInPicture() on the live AVPictureInPictureController.
private const val playerPictureInPictureStartRequestNotification = "NuvioPlayerPictureInPictureStartRequest"

/**
 * Process-wide PiP state, fed by the Swift delegate's DidStart/DidStop
 * notifications. Kept outside composition so a screen composed after PiP
 * already started (or while it runs over the app on iPad) still reads the
 * true state instead of a fresh false. Observers register once and stay for
 * the process lifetime; they only flip this flag.
 */
private var playerPictureInPictureActive by mutableStateOf(false)
private var playerPictureInPictureObserversRegistered = false

private fun ensurePlayerPictureInPictureObservers() {
    if (playerPictureInPictureObserversRegistered) return
    playerPictureInPictureObserversRegistered = true
    NSNotificationCenter.defaultCenter.addObserverForName(
        name = playerPictureInPictureDidStartNotification,
        `object` = null,
        queue = null,
    ) { _ ->
        playerPictureInPictureActive = true
    }
    NSNotificationCenter.defaultCenter.addObserverForName(
        name = playerPictureInPictureDidStopNotification,
        `object` = null,
        queue = null,
    ) { _ ->
        playerPictureInPictureActive = false
    }
}

private const val lockPlayerToLandscapeNotification = "NuvioPlayerLockLandscape"
private const val unlockPlayerOrientationNotification = "NuvioPlayerUnlockOrientation"
private var playerLandscapeLockCount = 0

@Composable
actual fun LockPlayerToLandscape() {
    DisposableEffect(Unit) {
        playerLandscapeLockCount += 1
        if (playerLandscapeLockCount == 1) {
            NSNotificationCenter.defaultCenter.postNotificationName(
                lockPlayerToLandscapeNotification,
                null,
            )
        }

        onDispose {
            playerLandscapeLockCount -= 1
            if (playerLandscapeLockCount == 0) {
                NSNotificationCenter.defaultCenter.postNotificationName(
                    unlockPlayerOrientationNotification,
                    null,
                )
            }
        }
    }
}

@Composable
actual fun FullscreenPlayerDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            usePlatformInsets = false,
            useSoftwareKeyboardInset = false,
        ),
        content = content,
    )
}

@Composable
actual fun HidePlayerSystemBars() = Unit

@Composable
actual fun EnterImmersivePlayerMode(keepScreenAwake: Boolean) {
    SideEffect {
        UIApplication.sharedApplication.setIdleTimerDisabled(keepScreenAwake)
    }

    DisposableEffect(Unit) {
        onDispose {
            UIApplication.sharedApplication.setIdleTimerDisabled(false)
        }
    }
}

@Composable
actual fun ManagePlayerPictureInPicture(
    isPlaying: Boolean,
    videoSize: IntSize,
) {
    // Nothing to push to AVKit per frame: the Swift controller already sets
    // canStartPictureInPictureAutomaticallyFromInline and owns the
    // background handoff, and its playback delegate reads position/rate
    // from the MPV owner directly. This only arms the state observers so
    // rememberIsInPictureInPicture() is truthful from the first start.
    // isPlaying/videoSize are Android session parameters; unused here.
    SideEffect { ensurePlayerPictureInPictureObservers() }
}

@Composable
actual fun rememberIsInPictureInPicture(): Boolean {
    SideEffect { ensurePlayerPictureInPictureObservers() }
    return playerPictureInPictureActive
}

@Composable
actual fun rememberEnterPictureInPicture(): (() -> Boolean)? {
    if (!AVPictureInPictureController.isPictureInPictureSupported()) return null
    return remember {
        {
            // The Swift controller is the only owner of the
            // AVPictureInPictureController, so the request crosses by
            // notification (same bridge as DidStart/DidStop and the
            // landscape lock). True means the request was dispatched;
            // AVKit confirms asynchronously via DidStart, and the Swift
            // side declines silently when PiP is not currently possible
            // (no frame yet, already active/starting, no live player).
            ensurePlayerPictureInPictureObservers()
            NSNotificationCenter.defaultCenter.postNotificationName(
                playerPictureInPictureStartRequestNotification,
                null,
            )
            true
        }
    }
}

// The iOS player has no audio delay control yet.
@Composable
internal actual fun rememberAudioOutputKey(enabled: Boolean): String? = null

@Composable
internal actual fun rememberPlatformPlayerGestureController(): PlayerGestureController? {
    val controller = remember { IOSPlayerGestureController() }

    DisposableEffect(controller) {
        // La luminosità è globale: va restituita appena l'app perde il foreground
        // (Apple QA1751), altrimenti resta alzata su Home e PiP, dove il player non
        // viene distrutto e nessuno la ripristinerebbe.
        val resignObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationWillResignActiveNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.restoreBrightness()
        }
        val activeObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationDidBecomeActiveNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.reapplyBrightness()
        }
        // Su iPad il PiP può partire con l'app ancora attiva: nessun resign, quindi il
        // delegate del PiP è l'unico punto in cui restituire la luminosità.
        val pipStartObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = playerPictureInPictureDidStartNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.restoreBrightness()
        }
        val pipStopObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = playerPictureInPictureDidStopNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            // Sulla Home il PiP si chiude con l'app in background: riaccendere lo schermo
            // lì sarebbe di nuovo il problema iniziale.
            if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) {
                controller.reapplyBrightness()
            }
        }

        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(resignObserver)
            NSNotificationCenter.defaultCenter.removeObserver(activeObserver)
            NSNotificationCenter.defaultCenter.removeObserver(pipStartObserver)
            NSNotificationCenter.defaultCenter.removeObserver(pipStopObserver)
            controller.restoreBrightness()
        }
    }

    return controller
}

private class IOSPlayerGestureController : PlayerGestureController {
    private val volumeView = MPVolumeView().apply {
        hidden = true
        alpha = 0.01
    }
    private var originalBrightness: Pair<UIScreen, Double>? = null
    private var lastBrightness: Double? = null

    override fun currentBrightness(): Float =
        playerScreen().brightness.toFloat().coerceIn(0f, 1f)

    override fun setBrightness(level: Float): Float {
        val target = level.coerceIn(0f, 1f)
        val screen = playerScreen()
        if (originalBrightness == null) {
            originalBrightness = screen to screen.brightness
        }
        lastBrightness = target.toDouble()
        screen.brightness = target.toDouble()
        return target
    }

    override fun currentVolume(): PlayerAudioLevel {
        val current = AVAudioSession.sharedInstance().outputVolume.coerceIn(0f, 1f)
        return PlayerAudioLevel(
            fraction = current,
            isMuted = current <= 0.001f,
        )
    }

    override fun setVolume(level: Float): PlayerAudioLevel {
        val target = level.coerceIn(0f, 1f)
        val slider = volumeView.subviews.filterIsInstance<UISlider>().firstOrNull()
            ?: return currentVolume()
        slider.value = target
        slider.sendActionsForControlEvents(UIControlEventValueChanged)
        return PlayerAudioLevel(
            fraction = target,
            isMuted = target <= 0.001f,
        )
    }

    fun restoreBrightness() {
        val (screen, original) = originalBrightness ?: return
        originalBrightness = null
        screen.brightness = original
    }

    fun reapplyBrightness() {
        val value = lastBrightness ?: return
        val screen = playerScreen()
        if (originalBrightness == null) {
            originalBrightness = screen to screen.brightness
        }
        screen.brightness = value
    }
}

private fun playerScreen(): UIScreen {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive && it.keyWindow != null }
        ?: scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
    return scene?.screen ?: UIScreen.mainScreen
}
