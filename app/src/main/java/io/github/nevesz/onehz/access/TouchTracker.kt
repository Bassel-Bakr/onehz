package io.github.nevesz.onehz.access

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.nevesz.onehz.diagnostic.Diagnostics

/**
 * Turns the signals a normal app can see into the DOWN/UP edges the engine expects.
 *
 * Without shell access there is no raw touch stream. The accessibility overlay gets one
 * `ACTION_OUTSIDE` per new gesture (finger down) but nothing when the finger lifts, so UP is
 * synthesized: [UP_AFTER_DOWN_MS] after the last DOWN, or [UP_AFTER_SCROLL_MS] after the last
 * scroll event while content keeps moving. The engine's own tier-1 hold then runs from there,
 * exactly as it does after a real UP.
 *
 * Scroll events extend an open gesture, and can re-open one only within [SCROLL_WINDOW_MS] of a
 * real touch. An auto-scrolling carousel on its own can never keep the panel high.
 *
 * All calls arrive on the main thread (overlay input and accessibility callbacks).
 */
object TouchTracker {

    const val UP_AFTER_DOWN_MS = 500L
    const val UP_AFTER_SCROLL_MS = 350L
    const val SCROLL_WINDOW_MS = 8_000L

    /** Hard cap: scroll events alone never hold a gesture open longer than this. */
    const val MAX_SCROLL_ONLY_MS = 30_000L

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var sink: ((Boolean) -> Unit)? = null

    private var touching = false
    private var lastDownAt = 0L

    private val syntheticUp = Runnable {
        if (!touching) return@Runnable
        touching = false
        Diagnostics.log("touch", "UP (synthetic)")
        sink?.invoke(false)
    }

    /** Starts delivering edges. Safe to call repeatedly. */
    fun enable(onTouchState: (Boolean) -> Unit) {
        sink = onTouchState
    }

    /** Stops delivering edges and closes an open gesture without notifying the engine. */
    fun disable() {
        sink = null
        handler.post {
            handler.removeCallbacks(syntheticUp)
            touching = false
        }
    }

    val enabled: Boolean
        get() = sink != null

    fun onDown() {
        val target = sink ?: return
        lastDownAt = SystemClock.elapsedRealtime()
        Diagnostics.lastTouchAt.value = timeNow()
        handler.removeCallbacks(syntheticUp)
        if (!touching) {
            touching = true
            Diagnostics.log("touch", "DOWN (overlay)")
            target(true)
        }
        handler.postDelayed(syntheticUp, UP_AFTER_DOWN_MS)
    }

    fun onScroll() {
        val target = sink ?: return
        val now = SystemClock.elapsedRealtime()
        // A gesture that is still open keeps going for as long as content moves. Re-opening one
        // after the synthetic UP needs a real touch in the last few seconds.
        if (lastDownAt == 0L) return
        val sinceDown = now - lastDownAt
        if (!touching && sinceDown > SCROLL_WINDOW_MS) return
        if (sinceDown > MAX_SCROLL_ONLY_MS) return
        handler.removeCallbacks(syntheticUp)
        if (!touching) {
            // Content is still moving (a fling) after the synthetic UP: back to tier 1.
            touching = true
            Diagnostics.log("touch", "DOWN (scroll)")
            target(true)
        }
        // Never close earlier than the DOWN window would have.
        handler.postDelayed(syntheticUp, maxOf(UP_AFTER_SCROLL_MS, UP_AFTER_DOWN_MS - sinceDown))
    }

    private fun timeNow(): String =
        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault())
            .format(java.util.Date())
}
