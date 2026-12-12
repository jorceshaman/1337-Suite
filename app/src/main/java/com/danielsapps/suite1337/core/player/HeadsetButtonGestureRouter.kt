package com.danielsapps.suite1337.core.player

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R

enum class HeadsetButtonAction(@param:StringRes @get:StringRes val labelRes: Int) {
    NEXT_TRACK(R.string.music_headset_act_next),
    PREVIOUS_TRACK(R.string.music_headset_act_prev),
    FAST_FORWARD_30S(R.string.music_headset_act_ff30),
    REWIND_15S(R.string.music_headset_act_rw15),
    TOGGLE_FAVORITE(R.string.music_headset_act_favorite),
    ADD_BOOKMARK(R.string.music_headset_act_bookmark),
    CYCLE_REPEAT(R.string.music_headset_act_repeat),
    TOGGLE_SHUFFLE(R.string.music_headset_act_shuffle),
    CYCLE_EQ_PRESET(R.string.music_headset_act_eq_preset),
    NONE(R.string.music_headset_act_none);

    companion object {
        fun fromName(raw: String?, fallback: HeadsetButtonAction): HeadsetButtonAction =
            entries.firstOrNull { it.name == raw } ?: fallback
    }
}

data class HeadsetButtonMapping(
    val doublePress: HeadsetButtonAction = HeadsetButtonAction.NEXT_TRACK,
    val triplePress: HeadsetButtonAction = HeadsetButtonAction.PREVIOUS_TRACK,
    val longPress: HeadsetButtonAction = HeadsetButtonAction.TOGGLE_FAVORITE
)

/**
 * Multi-click (`380ms` window) and long-press state machine for wired inline headset buttons and
 * Bluetooth play/pause media keys (`KEYCODE_HEADSETHOOK` / `KEYCODE_MEDIA_PLAY_PAUSE`).
 */
class HeadsetButtonGestureRouter(
    private val onSinglePress: () -> Unit,
    private val onAction: (HeadsetButtonAction) -> Unit,
    private val mappingProvider: () -> HeadsetButtonMapping
) {
    private val handler = Handler(Looper.getMainLooper())
    private var clickCount = 0
    private var longPressHandled = false

    private val flushClicks = Runnable {
        val count = clickCount
        clickCount = 0
        val mapping = mappingProvider()
        when (count) {
            1 -> onSinglePress()
            2 -> onAction(mapping.doublePress)
            else -> if (count >= 3) onAction(mapping.triplePress)
        }
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_HEADSETHOOK && code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            return false
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    longPressHandled = false
                } else if (!longPressHandled &&
                    ((event.flags and KeyEvent.FLAG_LONG_PRESS) != 0 || event.isLongPress || event.repeatCount == 1)
                ) {
                    longPressHandled = true
                    handler.removeCallbacks(flushClicks)
                    clickCount = 0
                    onAction(mappingProvider().longPress)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (longPressHandled) {
                    longPressHandled = false
                    return true
                }
                clickCount++
                handler.removeCallbacks(flushClicks)
                if (clickCount >= 3) {
                    flushClicks.run()
                } else {
                    handler.postDelayed(flushClicks, MULTI_CLICK_WINDOW_MS)
                }
                return true
            }
            else -> return false
        }
    }

    fun release() {
        handler.removeCallbacks(flushClicks)
        clickCount = 0
    }

    companion object {
        const val MULTI_CLICK_WINDOW_MS = 380L
    }
}
