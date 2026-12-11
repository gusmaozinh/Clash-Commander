package com.yoyostudios.clashcompanion.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent

class ClashCompanionAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "ClashCompanion"
        var instance: ClashCompanionAccessibilityService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isTouchActive = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                isTouchActive = true
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                handler.postDelayed({ isTouchActive = false }, 100) // 100ms cooldown
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        Log.i(TAG, "AccessibilityService destroyed")
    }

    /**
     * Safe tap that avoids the Android 15/16 dispatchGesture freeze bug.
     * Won't fire if user is currently touching the screen.
     */
    fun safeTap(x: Float, y: Float, callback: GestureResultCallback? = null): Boolean {
        if (isTouchActive) {
            Log.w(TAG, "Touch active — skipping gesture (freeze prevention)")
            return false
        }
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        return dispatchGesture(gesture, callback, null)
    }

    /**
     * Safe drag from one point to another.
     */
    fun safeDrag(
        fromX: Float, fromY: Float,
        toX: Float, toY: Float,
        durationMs: Long = 200,
        callback: GestureResultCallback? = null
    ): Boolean {
        if (isTouchActive) {
            Log.w(TAG, "Touch active — skipping drag (freeze prevention)")
            return false
        }
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, callback, null)
    }

    /**
     * Retry a tap when Android reports an active touch or rejects/cancels a gesture.
     * Never overrides the touch-active safety check.
     */
    private fun safeTapWithRetry(
        x: Float,
        y: Float,
        label: String,
        attemptsRemaining: Int,
        onCompleted: () -> Unit = {}
    ) {
        if (isTouchActive) {
            if (attemptsRemaining <= 0) {
                Log.w(TAG, "$label tap abandoned — touch remained active")
                return
            }
            handler.postDelayed({
                safeTapWithRetry(x, y, label, attemptsRemaining - 1, onCompleted)
            }, 120)
            return
        }

        val accepted = safeTap(x, y, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Log.i(TAG, "$label tap completed")
                onCompleted()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "$label tap cancelled")
                if (attemptsRemaining > 0) {
                    handler.postDelayed({
                        safeTapWithRetry(x, y, label, attemptsRemaining - 1, onCompleted)
                    }, 120)
                }
            }
        })

        if (!accepted) {
            Log.w(TAG, "$label tap was not accepted")
            if (attemptsRemaining > 0) {
                handler.postDelayed({
                    safeTapWithRetry(x, y, label, attemptsRemaining - 1, onCompleted)
                }, 120)
            }
        }
    }

    /**
     * Play a card: tap the card slot, then tap the target zone after the
     * touch-interaction cooldown has had time to clear.
     */
    fun playCard(slotX: Float, slotY: Float, zoneX: Float, zoneY: Float) {
        safeTapWithRetry(slotX, slotY, "Card slot", 3) {
            // The touch-end guard has a 100ms cooldown; leave additional margin.
            handler.postDelayed({
                safeTapWithRetry(zoneX, zoneY, "Arena target", 3)
            }, 180)
        }
    }
}
