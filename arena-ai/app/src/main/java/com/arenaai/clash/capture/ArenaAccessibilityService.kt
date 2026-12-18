package com.arenaai.clash.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.util.Log

/**
 * Executes one deliberate card drag only while Clash Royale is the foreground app.
 * The user must explicitly enable this Android accessibility service and the in-app toggle.
 */
class ArenaAccessibilityService : AccessibilityService() {
    @Volatile private var clashIsForeground = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString().orEmpty()
        clashIsForeground = packageName == CLASH_PACKAGE
    }

    override fun onInterrupt() {
        clashIsForeground = false
    }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }

    private fun dragCard(slot: Int, lane: String, defense: Boolean): Boolean {
        if (slot !in 0..3) return false
        // Verify the live foreground window at dispatch time. Accessibility events
        // can be delayed or absent, so the cached event flag alone is not reliable.
        val foregroundPackage = rootInActiveWindow?.packageName?.toString()
        // rootInActiveWindow is the live foreground-window check. Requiring a
        // previously cached accessibility event as well caused false negatives
        // on devices that omit/delay window-content events during gameplay.
        if (foregroundPackage != CLASH_PACKAGE) return false
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        val cardX = floatArrayOf(0.311f, 0.500f, 0.687f, 0.876f)[slot] * width
        val cardY = 0.91f * height
        val targetX = when (lane) {
            "LEFT" -> 0.28f * width
            "RIGHT" -> 0.72f * width
            else -> 0.50f * width
        }
        val targetY = (if (defense) 0.69f else 0.585f) * height
        val path = Path().apply {
            moveTo(cardX, cardY)
            lineTo(targetX, targetY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 280L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        private const val TAG = "ArenaAutoPlayer"
        private const val CLASH_PACKAGE = "com.supercell.clashroyale"
        @Volatile private var active: ArenaAccessibilityService? = null

        fun playCard(slot: Int, lane: String, defense: Boolean): Boolean {
            return try {
                active?.dragCard(slot, lane, defense) ?: false
            } catch (error: Exception) {
                Log.e(TAG, "Could not dispatch card gesture", error)
                false
            }
        }
    }
}
