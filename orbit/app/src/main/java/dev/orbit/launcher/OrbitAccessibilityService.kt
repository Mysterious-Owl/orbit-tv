package dev.orbit.launcher

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lets the phone remote act on the TV. Android 9 does not let normal apps send
 * key presses, so this uses accessibility instead:
 *  - Back / Home / Recents through global actions
 *  - arrow keys by moving input focus to the neighbouring element
 *  - OK by clicking the focused element
 *  - typing by setting the text of the focused text field
 * It does nothing on its own; it only acts on requests from the remote page.
 */
class OrbitAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun global(action: String): Boolean {
        val id = when (action) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return performGlobalAction(id)
    }

    fun dpad(dir: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

        if (dir == "ok") {
            var n: AccessibilityNodeInfo? = focused ?: return false
            while (n != null && !n.isClickable) n = n.parent
            return (n ?: focused).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        if (focused == null) {
            // Nothing focused yet: focus the first focusable element on screen.
            return firstFocusable(root)?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ?: false
        }
        val direction = when (dir) {
            "up" -> View.FOCUS_UP
            "down" -> View.FOCUS_DOWN
            "left" -> View.FOCUS_LEFT
            "right" -> View.FOCUS_RIGHT
            else -> return false
        }
        val next = focused.focusSearch(direction) ?: return false
        return next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    /** Puts text into the focused text field. Returns false when no text field is focused. */
    fun typeText(text: String, append: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!f.isEditable) return false
        val current = if (f.isShowingHintText) "" else f.text?.toString().orEmpty()
        val value = if (append) current + text else text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun firstFocusable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isFocusable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            firstFocusable(child)?.let { return it }
        }
        return null
    }

    companion object {
        @Volatile
        var instance: OrbitAccessibilityService? = null
    }
}
