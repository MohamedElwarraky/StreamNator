package com.streamnator.app.ui.player

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.streamnator.app.ui.main.dp
import kotlin.math.abs
import kotlin.math.max

/** Swipe sideways to seek, up or down for volume (right half) and brightness (left half). */
class PlayerGestures(context: Context, private val listener: Listener) : View.OnTouchListener {

    enum class Swipe { SEEK, VOLUME, BRIGHTNESS }

    interface Listener {
        fun onSwipeStart(swipe: Swipe)
        /** [amount] is the share of the screen covered; right and up are positive. */
        fun onSwipe(swipe: Swipe, amount: Float)
        fun onSwipeEnd(swipe: Swipe, cancelled: Boolean)
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 2
    private val edge = context.dp(32) // Left to the system gestures
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var swipe: Swipe? = null

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                moved = false
                swipe = null
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!moved && max(abs(dx), abs(dy)) > slop) {
                    moved = true
                    val inside = downX > edge && downX < view.width - edge &&
                        downY > edge && downY < view.height - edge
                    if (inside) {
                        swipe = when {
                            abs(dx) > abs(dy) -> Swipe.SEEK
                            downX > view.width / 2 -> Swipe.VOLUME
                            else -> Swipe.BRIGHTNESS
                        }.also { listener.onSwipeStart(it) }
                    }
                }
                swipe?.let {
                    listener.onSwipe(it, if (it == Swipe.SEEK) dx / view.width else -dy / view.height)
                }
            }
            MotionEvent.ACTION_UP -> if (moved) end(false) else view.performClick()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                moved = true
                end(true)
            }
        }
        return true
    }

    private fun end(cancelled: Boolean) {
        swipe?.let { listener.onSwipeEnd(it, cancelled) }
        swipe = null
    }
}
