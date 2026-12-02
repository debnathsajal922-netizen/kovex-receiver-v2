package com.kovex.receiver.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class KovexAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: KovexAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; super.onDestroy() }

    fun performBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun performLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    }

    fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 50)).build(), null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 220L) {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build(), null, null)
    }

    fun clickFocusedOrCenter(screenW: Int, screenH: Int) {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (focused != null && focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        tapAt(screenW / 2f, screenH / 2f)
    }

    fun navigateDirection(dir: String, screenW: Int, screenH: Int) {
        // Try true Android TV focus search first, then fall back to smooth swipe gesture!
        val focusDir = when (dir) {
            "UP" -> View.FOCUS_UP
            "DOWN" -> View.FOCUS_DOWN
            "LEFT" -> View.FOCUS_LEFT
            "RIGHT" -> View.FOCUS_RIGHT
            else -> 0
        }
        if (focusDir != 0) {
            val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            val next = focused?.focusSearch(focusDir)
            if (next != null && next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return
        }
        val cx = screenW / 2f; val cy = screenH / 2f
        when (dir) {
            "UP" -> swipe(cx, cy - 100f, cx, cy + 260f, 180L)
            "DOWN" -> swipe(cx, cy + 100f, cx, cy - 260f, 180L)
            "LEFT" -> swipe(cx - 100f, cy, cx + 260f, cy, 180L)
            "RIGHT" -> swipe(cx + 100f, cy, cx - 260f, cy, 180L)
            "SWIPE_UP" -> swipe(cx, screenH * 0.74f, cx, screenH * 0.24f, 240L)
            "SWIPE_DOWN" -> swipe(cx, screenH * 0.26f, cx, screenH * 0.76f, 240L)
            "SWIPE_LEFT" -> swipe(screenW * 0.80f, cy, screenW * 0.20f, cy, 240L)
            "SWIPE_RIGHT" -> swipe(screenW * 0.20f, cy, screenW * 0.80f, cy, 240L)
        }
    }

    fun insertTextIntoFocused(text: String): Boolean {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val existing = focused.text?.toString() ?: ""
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
