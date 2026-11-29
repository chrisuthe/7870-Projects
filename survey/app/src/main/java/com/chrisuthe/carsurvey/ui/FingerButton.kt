package com.chrisuthe.carsurvey.ui

import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.TextView
import com.chrisuthe.carsurvey.flow.Finger

/**
 * A button that only a finger on the screen can use: it takes no focus, so no key reaches it, and no click, whoever
 * makes it. [seen] is what is on the screen when the finger comes down, and goes to [onEnd] with how it ended, or to
 * [onLost] if Android took the finger away. [many] is whether more than one is on the window, wherever.
 */
internal class FingerButton(
    context: Context,
    private val ready: () -> Boolean,
    private val many: () -> Boolean,
    private val seen: () -> Any,
    private val onEnd: (Finger.End, Any) -> Unit,
    private val onLost: (Any) -> Unit,
) : TextView(context) {
    private val finger = Finger()
    private var down: Any? = null

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        isLongClickable = false
        filterTouchesWhenObscured = false // They come here, so that the page can say why they do not count.
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (ready()) {
                down = seen()
                finger.down(contact(e))
                isPressed = true
            } else {
                forget()
            }
            MotionEvent.ACTION_UP -> {
                val at = down
                val end = finger.up(contact(e))
                forget()
                if (at != null && end != null) onEnd(end, at)
            }
            MotionEvent.ACTION_CANCEL -> {
                val at = down
                forget()
                if (at != null) onLost(at)
            }
            else -> finger.move(contact(e))
        }
        return true
    }

    private fun forget() {
        down = null
        finger.cancel()
        isPressed = false
    }

    override fun performClick(): Boolean = false
    override fun performLongClick(): Boolean = false
    override fun performLongClick(x: Float, y: Float): Boolean = false

    private fun contact(e: MotionEvent) = Finger.Contact(
        finger = e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
            e.flags and BY_ACCESSIBILITY == 0,
        covered = e.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0,
        inside = e.x >= 0 && e.y >= 0 && e.x < width && e.y < height,
        fingers = if (many()) 2 else e.pointerCount,
        atMs = e.eventTime,
    )

    private companion object {
        /** AMOTION_EVENT_FLAG_IS_ACCESSIBILITY_EVENT, which the SDK does not name. */
        const val BY_ACCESSIBILITY = 0x800
    }
}
