package com.redautostart

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import kotlin.math.hypot

/**
 * One grid of cards: the launch queue first, then all other apps. Whenever the order
 * changes the cards slide to their new places; a queue card can be picked up with a long
 * press and moved in any direction while the others make room.
 */
class AppBoard(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    /** Called when the user has moved a card: the queue in its new order. */
    var onReorder: (List<View>) -> Unit = {}

    private var queue = listOf<View>()
    private var others = listOf<View>()

    private val density = resources.displayMetrics.density
    private val gapX = dp(16)
    private val gapY = dp(8)
    private val cardHeight = dp(72)
    private var columns = 3
    private var cardWidth = 0

    private var dragged: View? = null
    private var touchX = 0f
    private var touchY = 0f
    private var grabX = 0f
    private var grabY = 0f

    fun setCards(newQueue: List<View>, newOthers: List<View>) {
        val wanted = (newQueue + newOthers).toSet()
        (queue + others).filter { it !in wanted }.forEach(::removeView)
        wanted.filter { it.parent == null }.forEach(::addView)
        queue = newQueue
        others = newOthers
        requestLayout()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        columns = (width / dp(280)).coerceAtLeast(1)
        cardWidth = (width - gapX * (columns - 1)) / columns
        val w = MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY)
        val h = MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.EXACTLY)
        (queue + others).forEach { it.measure(w, h) }
        val rows = (queue.size + others.size + columns - 1) / columns
        setMeasuredDimension(width, rows * (cardHeight + gapY))
    }

    private fun slotX(index: Int) = index % columns * (cardWidth + gapX)
    private fun slotY(index: Int) = index / columns * (cardHeight + gapY)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        (queue + others).forEachIndexed { i, card -> place(card, slotX(i), slotY(i)) }
    }

    /** Lays the view out at its final place and lets it slide there from where it is now. */
    private fun place(view: View, x: Int, y: Int) {
        val first = !view.isLaidOut
        val fromX = view.x
        val fromY = view.y
        val moved = view.left != x || view.top != y
        view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        if (view === dragged) {
            followFinger()
        } else if (!first && moved) {
            view.translationX = fromX - x
            view.translationY = fromY - y
            view.animate().translationX(0f).translationY(0f).setDuration(300).setInterpolator(EASE).start()
        }
    }

    // --- Moving a card -------------------------------------------------------------------

    /** Picks the card up; the finger is already on it. */
    fun startDrag(card: View): Boolean {
        if (card !in queue || dragged != null) return false
        dragged = card
        grabX = touchX - card.x
        grabY = touchY - card.y
        // Take the touch away from the card, so that letting go does not count as a tap.
        val cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, touchX, touchY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        parent.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        card.animate().cancel()
        card.stateListAnimator = null // would fight with the scale below
        card.translationZ = dp(12).toFloat()
        card.animate().scaleX(1.05f).scaleY(1.05f).setDuration(150).start()
        postOnAnimation(edgeScroll)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touchX = event.x
        touchY = event.y
        if (dragged == null) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop()
        }
        return true
    }

    private fun followFinger() {
        val card = dragged ?: return
        card.translationX = touchX - grabX - card.left
        card.translationY = touchY - grabY - card.top
    }

    private fun drag() {
        val card = dragged ?: return
        followFinger()
        val target = queue.indices.minBy { hypot(slotX(it) - card.x, slotY(it) - card.y) }
        if (target == queue.indexOf(card)) return
        queue = (queue - card).toMutableList().apply { add(target, card) }
        requestLayout()
        onReorder(queue)
    }

    private fun drop() {
        val card = dragged ?: return
        dragged = null
        removeCallbacks(edgeScroll)
        card.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(250).setInterpolator(EASE)
            .withEndAction {
                if (dragged !== card) {
                    card.translationZ = 0f
                    card.stateListAnimator = pressAnimator(context)
                }
            }.start()
    }

    /** Scrolls the page while a card is held near its top or bottom edge. */
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (dragged == null) return
            var scroll: View = this@AppBoard
            var y = touchY
            while (scroll !is ScrollView) {
                y += scroll.top
                scroll = scroll.parent as? View ?: return
            }
            y -= scroll.scrollY
            val step = when {
                y < dp(56) -> -dp(5)
                y > scroll.height - dp(56) -> dp(5)
                else -> 0
            }
            val before = scroll.scrollY
            if (step != 0) scroll.scrollBy(0, step)
            if (scroll.scrollY != before) {
                touchY += scroll.scrollY - before
                drag()
            }
            postOnAnimation(this)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(edgeScroll)
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        val EASE = PathInterpolator(0.2f, 0f, 0.2f, 1f)
    }
}
