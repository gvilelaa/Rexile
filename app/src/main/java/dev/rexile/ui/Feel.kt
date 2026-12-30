package dev.rexile.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

/** What a finger feels. Each kind of moment has its own, so that they can be told apart without looking. */
enum class Feel {
    /** A key, or anything else that's pressed. */
    Key,

    /** One step along a row of them, such as a slider's stops or a place that would take what's dragged. */
    Tick,
    On,
    Off,

    /** Something is held long enough to come loose or to open its menu. */
    Lift,
    Drop,

    /** It worked, and it mattered. */
    Confirm,
    Reject,
    ;

    internal val constant get() = when (this) {
        Key -> HapticFeedbackConstants.KEYBOARD_TAP
        Tick -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
        On -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.KEYBOARD_TAP
        Off -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
        Lift -> HapticFeedbackConstants.LONG_PRESS
        Drop -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.VIRTUAL_KEY
        Confirm -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        Reject -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
    }
}

/** Lets a finger feel something, if Haptic Feedback is on. */
internal val LocalFeel = staticCompositionLocalOf<(Feel) -> Unit> { {} }

@Composable
internal fun rememberFeel(c: Controller): (Feel) -> Unit {
    val view = LocalView.current
    return remember(view, c) { view.feel { c.graph.settings.value.haptics } }
}

/**
 * It comes right after whatever the finger did. Some phones hold the app for two frames while they start to buzz, and a
 * key would wait for that before it's sent.
 */
internal fun View.feel(on: () -> Boolean): (Feel) -> Unit = { f -> if (on()) post { performHapticFeedback(f.constant) } }
