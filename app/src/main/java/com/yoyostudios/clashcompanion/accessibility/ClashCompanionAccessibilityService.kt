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
    @Volatile private var isTouchActive = false
    private val touchFailsafe = Runnable {
        // Some Android/Xiaomi builds can miss TOUCH_INTERACTION_END.
        // Do not leave automation permanently blocked in that case.
        isTouchActive = false
        Log.w(TAG, "Touch interaction watchdog cleared stale touch state")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                isTouchActive = true
                handler.removeCallbacks(touchFailsafe)
                // A real held touch normally ends quickly. If the END event is
                // lost by the device firmware, release the stale guard.
                handler.postDelayed(touchFailsafe, 900)
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                handler.removeCallbacks(touchFailsafe)
                handler.postDelayed({ isTouchActive = false }, 100)
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
        instance = null
        Log.i(TAG, "AccessibilityService destroyed")
    }

    /**
     * Safe tap that avoids dispatching while a touch interaction is active.
     */
    fun safeTap(x: Float, y: Float, callback: GestureResultCallback? = null): Boolean {
        if (isTouchActive) {
            Log.w(TAG, "Touch active — delaying gesture")
            return false
        }
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val accepted = dispatchGesture(gesture, callback, null)
        Log.i(TAG, "Tap dispatch accepted=$accepted at ($x,$y)")
        return accepted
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
            Log.w(TAG, "Touch active — skipping drag")
            return false
        }
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val accepted = dispatchGesture(gesture, callback, null)
        Log.i(TAG, "Drag dispatch accepted=$accepted")
        return accepted
    }

    /**
     * Retry a tap when Android reports an active touch or rejects/cancels a gesture.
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
                Log.e(TAG, "$label tap abandoned — touch remained active")
                return
            }
            handler.postDelayed({
                safeTapWithRetry(x, y, label, attemptsRemaining - 1, onCompleted)
            }, 180)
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
                    }, 180)
                }
            }
        })

        if (!accepted) {
            Log.w(TAG, "$label tap was not accepted")
            if (attemptsRemaining > 0) {
                handler.postDelayed({
                    safeTapWithRetry(x, y, label, attemptsRemaining - 1, onCompleted)
                }, 180)
            }
        }
    }

    /**
     * Play a card: tap the card slot, then tap the target zone after
     * Android has completed the first gesture and its touch cooldown.
     */
    fun playCard(slotX: Float, slotY: Float, zoneX: Float, zoneY: Float) {
        Log.i(TAG, "playCard requested: slot=($slotX,$slotY), target=($zoneX,$zoneY)")
        safeTapWithRetry(slotX, slotY, "Card slot", 8) {
            handler.postDelayed({
                safeTapWithRetry(zoneX, zoneY, "Arena target", 8)
            }, 220)
        }
    }
}
