package app.george.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** A page, and a panel that slides in over it from the side that lines start at. */
@SuppressLint("ViewConstructor")
class Drawer(context: Context, private val page: View, private val panel: View, private val changed: (open: Boolean) -> Unit) : ViewGroup(context) {
    private val shade = View(context).apply {
        setBackgroundColor(Color.BLACK)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val dp = resources.displayMetrics.density
    /** From 0, away, to 1. */
    private var out = 0f
    private var motion: ValueAnimator? = null
    private var x0 = 0f
    private var y0 = 0f
    private var outThen = 0f
    private var dragging = false
    private var speed: VelocityTracker? = null

    var open = false
        private set

    init {
        addView(page)
        addView(shade)
        addView(panel)
        place()
    }

    fun open(on: Boolean, still: Boolean = false) {
        val told = open != on
        open = on
        motion?.cancel()
        val to = if (on) 1f else 0f
        if (still || !movingAllowed()) {
            out = to
            place()
        } else {
            motion = ValueAnimator.ofFloat(out, to).apply {
                duration = (90 + 190 * abs(to - out)).toLong()
                interpolator = PillLine.SMOOTH
                addUpdateListener {
                    out = it.animatedValue as Float
                    place()
                }
                start()
            }
        }
        page.importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (told) changed(on)
    }

    private val away get() = if (layoutDirection == LAYOUT_DIRECTION_RTL) 1 else -1

    private fun place() {
        panel.translationX = away * panel.width * (1 - out)
        panel.visibility = if (out == 0f && !dragging) INVISIBLE else VISIBLE
        shade.alpha = 0.42f * out
        shade.visibility = if (out == 0f) GONE else VISIBLE
    }

    override fun onMeasure(width: Int, height: Int) {
        val (w, h) = MeasureSpec.getSize(width) to MeasureSpec.getSize(height)
        setMeasuredDimension(w, h)
        val tall = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (view in arrayOf(page, shade)) view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), tall)
        panel.measure(MeasureSpec.makeMeasureSpec(min(w - (56 * dp).toInt(), (360 * dp).toInt()), MeasureSpec.EXACTLY), tall)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        page.layout(0, 0, r - l, b - t)
        shade.layout(0, 0, r - l, b - t)
        val left = if (away > 0) r - l - panel.measuredWidth else 0
        panel.layout(left, 0, left + panel.measuredWidth, b - t)
        place()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.x
                y0 = event.y
                dragging = false
                outThen = out
                // Beside the panel there's only the way back.
                if (out > 0f && !within(event)) return true
            }
            MotionEvent.ACTION_MOVE -> if (sideways(event)) {
                start(event)
                return true
            }
        }
        return false
    }

    private fun within(event: MotionEvent) = event.x - panel.translationX >= panel.left && event.x - panel.translationX <= panel.right

    /** Toward where the panel isn't yet, or back, and more sideways than up and down. */
    private fun sideways(event: MotionEvent): Boolean {
        val (dx, dy) = (event.x - x0) to (event.y - y0)
        val right = if (out > 0f) abs(dx) > slop else dx * -away > slop
        return right && abs(dx) > 1.6f * abs(dy)
    }

    private fun start(event: MotionEvent) {
        dragging = true
        motion?.cancel()
        x0 = event.x
        outThen = out
        speed = VelocityTracker.obtain()
        parent?.requestDisallowInterceptTouchEvent(true)
        if (!open) changed(true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        speed?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && sideways(event)) start(event)
                if (dragging) {
                    out = (outThen + (event.x - x0) * -away / panel.width).coerceIn(0f, 1f)
                    place()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    speed?.computeCurrentVelocity(1000)
                    val v = (speed?.xVelocity ?: 0f) * -away
                    dragging = false
                    open(if (abs(v) > 400 * dp) v > 0 else out > 0.5f)
                } else if (open && !within(event) && hypot(event.x - x0, event.y - y0) < slop) {
                    open(false)
                }
                speed?.recycle()
                speed = null
            }
        }
        return true
    }
}
