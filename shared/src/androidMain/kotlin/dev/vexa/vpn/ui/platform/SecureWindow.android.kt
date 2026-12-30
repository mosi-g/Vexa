package dev.vexa.vpn.ui.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.WeakHashMap

/**
 * Ref-counted FLAG_SECURE holds, per window. A sensitive sheet
 * and a dialog over it each hold the activity window (and their
 * own dialog windows); the flag is only cleared when the last
 * holder leaves, so closing the dialog never unprotects the
 * sheet underneath. Main-thread only (composition effects), but
 * synchronized anyway for safety.
 */
private object SecureWindowHolds {
    private val counts = WeakHashMap<Window, Int>()

    fun acquire(window: Window) {
        synchronized(counts) {
            val next = (counts[window] ?: 0) + 1
            counts[window] = next
            if (next == 1) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    fun release(window: Window) {
        synchronized(counts) {
            val next = (counts[window] ?: 0) - 1
            if (next <= 0) {
                counts.remove(window)
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                counts[window] = next
            }
        }
    }
}

/** Windows currently holding the whole-app screenshot block. */
private val wholeAppHolds = WeakHashMap<Window, Boolean>()

/**
 * Whole-app FLAG_SECURE hold on [window], ref-counted together
 * with the sensitive-section holds so turning the whole-app
 * block off never clears a sensitive sheet's protection, and a
 * sensitive sheet closing never clears the whole-app block.
 */
fun setWholeAppScreenshotBlock(window: Window, enabled: Boolean) {
    synchronized(wholeAppHolds) {
        val held = wholeAppHolds[window] == true
        if (enabled && !held) {
            wholeAppHolds[window] = true
            SecureWindowHolds.acquire(window)
        } else if (!enabled && held) {
            wholeAppHolds.remove(window)
            SecureWindowHolds.release(window)
        }
    }
}

private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return context as? Activity
}

@Composable
actual fun SecureWindow() {
    val view = LocalView.current
    val enabled = ScreenshotGuard.enabled
    DisposableEffect(view, enabled) {
        if (!enabled) {
            // User allowed screenshots: hold nothing, and do not
            // clear flags other holders may still own.
            return@DisposableEffect onDispose { }
        }
        // The dialog/sheet window this content lives in, if any:
        // a secure flag on the activity alone does not stop a
        // screenshot capturing a non-secure dialog layer.
        var parent = view.parent
        var dialogWindow: Window? = null
        while (parent != null) {
            if (parent is DialogWindowProvider) {
                dialogWindow = parent.window
                break
            }
            parent = parent.parent
        }
        // Also hold the activity window: sensitive content drawn
        // directly in it (credential screens) needs it, and while
        // a sensitive sheet is open the screen behind it should
        // not be capturable either.
        val activityWindow = view.context.findActivity()?.window
        val windows = listOfNotNull(dialogWindow, activityWindow).distinct()
        windows.forEach { SecureWindowHolds.acquire(it) }
        onDispose {
            windows.forEach { SecureWindowHolds.release(it) }
        }
    }
}
