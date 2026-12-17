package app.george.phone

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/** The one dot that says what he's at: green for here, red for listening, violet for busy. */
@SuppressLint("ViewConstructor")
class Dot(context: Context, private val size: Float, private val level: () -> Float = { 0f }) : View(context) {
    enum class Look(val color: Int) { HERE(R.color.ok), LISTENING(R.color.danger), BUSY(R.color.busy), AWAY(R.color.text3), DEAF(R.color.danger) }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var loud = 0f

    var look = Look.HERE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val moves = movingAllowed() && (look == Look.LISTENING || look == Look.BUSY)
        val t = SystemClock.uptimeMillis() / 1000.0
        paint.color = context.getColor(look.color)
        var grown = 1f
        if (look == Look.LISTENING) {
            // It comes up with the voice at once, and goes down slowly.
            loud = maxOf(level(), loud * 0.88f)
            grown = if (moves) 0.82f + 0.06f * cos(t * 2 * PI).toFloat() + 0.5f * loud else 1f
        } else if (moves) {
            paint.alpha = (255 * (0.68 + 0.32 * cos(t * 2 * PI / 1.1))).toInt()
            grown = 0.9f + 0.1f * cos(t * 2 * PI / 1.1).toFloat()
        }
        canvas.drawCircle(width / 2f, height / 2f, min(size / 2 * grown * resources.displayMetrics.density, height / 2f), paint)
        if (moves) postInvalidateOnAnimation()
    }
}

/**
 * What the pill says: the dot, a line of words, and the X. Of an answer there are two lines at
 * a time, which go along with his voice, or with a finger.
 */
@SuppressLint("ViewConstructor")
class PillLine(private val ui: Ui, level: () -> Float, closed: () -> Unit) : LinearLayout(ui.context) {
    val dot = Dot(ui.context, 9f, level)
    val words: TextView = ui.content("", 15).apply {
        setLineSpacing(0f, 1.1f)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, ui.dp(11), 0, ui.dp(11))
    }
    private val act = ui.button("", solid = true) { pressed() }.apply {
        minHeight = ui.dp(34)
        setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4))
        background = ui.pressable(ui.shape(ui.color(R.color.solid), 17), 17)
        visibility = GONE
    }
    private var pressed: () -> Unit = {}
    private var turning: ObjectAnimator? = null
    /** A finger took over. */
    private var byHand = false

    var flows = false
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // Wide enough to be the room on both its sides as well.
        addView(dot, LayoutParams(ui.dp(36), ui.dp(16)))
        addView(words, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0f))
        addView(act, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(10), 0, ui.dp(10), 0) })
        val x = ui.icon(R.drawable.ic_close, ui.context.getString(R.string.stop_close), R.color.text2, pad = 14) { closed() }
        // As the finger comes down, not once it's lifted: it's the stop as well.
        x.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) closed()
            true
        }
        addView(x, LayoutParams(ui.dp(44), ui.dp(44)))
    }

    /** The rest goes by what's left beside the words, so they get it last. */
    override fun onMeasure(width: Int, height: Int) {
        val others = (0 until childCount).map(::getChildAt).filter { it !== words && it.visibility != GONE }
        var taken = 0
        for (view in others) {
            val at = view.layoutParams as LayoutParams
            measureChildWithMargins(view, width, 0, height, 0)
            taken += view.measuredWidth + at.leftMargin + at.rightMargin
        }
        val room = (MeasureSpec.getSize(width) - taken).coerceAtLeast(0)
        if (words.maxWidth != room) words.maxWidth = room
        super.onMeasure(width, height)
    }

    fun say(text: String, look: Dot.Look, lines: Int = 1, flows: Boolean = false, button: String? = null, calm: Boolean = false, pressed: () -> Unit = {}) {
        dot.look = look
        this.pressed = pressed
        act.text = button.orEmpty()
        act.visibility = if (button == null) GONE else VISIBLE
        if (words.text.toString() == text && this.flows == flows && words.maxLines == lines) return
        val fresh = !this.flows || !flows || !text.startsWith(words.text)
        this.flows = flows
        turning?.cancel()
        words.maxLines = lines
        // What doesn't fit of an answer comes later, rather than never.
        words.ellipsize = if (flows) null else TextUtils.TruncateAt.END
        words.text = text
        if (fresh) {
            byHand = false
            words.scrollTo(0, 0)
            // One step after another: the words are only swapped, without coming in again.
            if (movingAllowed() && !calm) {
                words.alpha = 0f
                words.translationY = ui.dp(3).toFloat()
                words.animate().alpha(1f).translationY(0f).setDuration(260).start()
            }
        }
    }

    private fun most(): Int {
        val lines = words.layout ?: return 0
        return (lines.height - (words.height - words.compoundPaddingTop - words.compoundPaddingBottom)).coerceAtLeast(0)
    }

    /** He has come this far, from 0 to 1. */
    fun follow(progress: Float) {
        val lines = words.layout ?: return
        if (!flows || byHand || lines.lineCount <= 2) return
        val line = lines.getLineForOffset((progress * words.length()).toInt().coerceIn(0, words.length()))
        // The line being said is the first of the two, so that the next is there to be read.
        val to = (lines.getLineTop(line) - lines.getLineTop(0)).coerceIn(0, most())
        if (turning?.isRunning == true || to == words.scrollY) return
        if (!movingAllowed()) return words.scrollTo(0, to)
        turning = ObjectAnimator.ofInt(words, "scrollY", to).apply {
            duration = 320
            interpolator = SMOOTH
            start()
        }
    }

    fun drag(by: Int) {
        byHand = true
        turning?.cancel()
        words.scrollTo(0, (words.scrollY + by).coerceIn(0, most()))
    }

    companion object {
        val SMOOTH = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}

/**
 * The shape at the top of the screen: it grows and shrinks smoothly around its middle to fit
 * what's in it, and draws nothing but itself.
 */
@SuppressLint("ViewConstructor")
class PillShape(private val ui: Ui) : FrameLayout(ui.context) {
    /** The shape now, and where it's going, in this view. */
    private val now = RectF()
    private val from = RectF()
    private val goal = RectF()
    private var radius = 0f
    private var radiusFrom = 0f
    private var radiusTo = 0f
    private var motion: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var inside: View? = null
        private set

    /** The window has to be at least this big. */
    var resized: (width: Int, height: Int) -> Unit = { _, _ -> }
    /** It's at rest in its new shape, and all of it can be seen. */
    var arrived: () -> Unit = {}

    val goalWidth get() = goal.width().toInt()
    val goalHeight get() = goal.height().toInt()
    val moving get() = motion?.isRunning == true

    init {
        setWillNotDraw(false)
        elevation = ui.dp(5).toFloat()
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(now.left.toInt(), now.top.toInt(), now.right.toInt(), now.bottom.toInt(), radius)
        }
    }

    /** `width`: how wide it may be; it takes all of it if `fill`. */
    fun show(view: View, width: Int, fill: Boolean, height: Int, corner: Int, still: Boolean) {
        val old = inside
        if (old !== view) {
            inside = view
            // It may still be on its way out.
            if (view.parent === this) removeView(view)
            view.animate().cancel()
            addView(view, LayoutParams(if (fill) width else LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            if (old != null) {
                old.animate().cancel()
                if (still) removeView(old) else old.animate().alpha(0f).setDuration(90).withEndAction { removeView(old) }.start()
            }
            if (still) view.alpha = 1f else {
                view.alpha = 0f
                view.animate().alpha(1f).setStartDelay(70).setDuration(170).start()
            }
        }
        view.measure(
            MeasureSpec.makeMeasureSpec(width, if (fill) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
        )
        view.layoutParams = (view.layoutParams as LayoutParams).apply {
            this.width = view.measuredWidth
            this.height = view.measuredHeight
        }
        go(view.measuredWidth.toFloat(), view.measuredHeight.toFloat(), min(ui.dp(corner).toFloat(), view.measuredHeight / 2f), still)
    }

    private fun go(w: Float, h: Float, r: Float, still: Boolean) {
        if (w == goal.width() && h == goal.height() && r == radiusTo) {
            if (!moving) arrived()
            return
        }
        motion?.cancel()
        goal.set(0f, 0f, w, h)
        radiusTo = r
        radiusFrom = radius
        from.set(0f, 0f, now.width(), now.height())
        // Out of nothing it grows from what it is at rest.
        if (from.isEmpty) from.set(0f, 0f, min(w, ui.dp(40).toFloat()), min(h, ui.dp(10).toFloat()))
        resized(maxOf(w, from.width()).toInt(), maxOf(h, from.height()).toInt())
        if (still) {
            place(1f)
            resized(w.toInt(), h.toInt())
            return arrived()
        }
        motion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (h > from.height() || w > from.width()) 300 else 240
            interpolator = PillLine.SMOOTH
            addUpdateListener { place(it.animatedFraction) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cut = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cut = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cut) return
                    motion = null
                    resized(w.toInt(), h.toInt())
                    arrived()
                }
            })
            start()
        }
    }

    private fun place(f: Float) {
        val w = from.width() + (goal.width() - from.width()) * f
        val h = from.height() + (goal.height() - from.height()) * f
        radius = min(radiusFrom + (radiusTo - radiusFrom) * f, h / 2)
        val left = (width - w) / 2
        now.set(left, 0f, left + w, h)
        invalidateOutline()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val left = (w - now.width()) / 2
        now.offsetTo(left, 0f)
        invalidateOutline()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = ui.color(R.color.raised)
        canvas.drawRoundRect(now, radius, radius, paint)
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        line.color = ui.color(R.color.line)
        line.strokeWidth = ui.dp(1).toFloat()
        val half = line.strokeWidth / 2
        canvas.drawRoundRect(now.left + half, now.top + half, now.right - half, now.bottom - half, radius - half, radius - half, line)
    }

    /** Nothing is left of it: what comes next starts from nothing. */
    fun clear() {
        motion?.cancel()
        motion = null
        removeAllViews()
        inside = null
        now.setEmpty()
        goal.setEmpty()
        radius = 0f
        radiusTo = 0f
    }
}
