package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Detects secondary pointer clicks (USB/Bluetooth mouse right-click, trackpad two-finger/right
 * button, Chromebook, Samsung DeX) on [PointerEventPass.Main] without interfering with touch
 * scrolling or primary tap/long-press gestures.
 */
fun Modifier.onSecondaryClick(
    enabled: Boolean = true,
    onRightClick: () -> Unit
): Modifier {
    if (!enabled) return this
    return this.pointerInput(enabled, onRightClick) {
        awaitEachGesture {
            val press = awaitPointerEvent(PointerEventPass.Main)
            if (press.type == PointerEventType.Press && press.buttons.isSecondaryPressed) {
                press.changes.forEach { it.consume() }
                var stillPressed = true
                while (stillPressed) {
                    val next = awaitPointerEvent(PointerEventPass.Main)
                    next.changes.forEach { it.consume() }
                    stillPressed = next.changes.any { it.pressed }
                }
                onRightClick()
            }
        }
    }
}
