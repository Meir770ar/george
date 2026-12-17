package app.george.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Whether the phone's owner lets things move. */
fun movingAllowed() = ValueAnimator.areAnimatorsEnabled()

/** George's drawing, in a square of 100, as in the computer's brand/george.svg. */
class GeorgeDrawing(private val ink: Int, private val hole: Int) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
    private val eye = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hole }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val feeler = Path().apply {
        moveTo(50f, 32f)
        cubicTo(49f, 22f, 51f, 15f, 58f, 10f)
    }
    private val body = Path().apply {
        moveTo(50f, 26f)
        cubicTo(75f, 26f, 91f, 41f, 91f, 61f)
        cubicTo(91f, 81f, 76f, 89f, 50f, 89f)
        cubicTo(24f, 89f, 9f, 81f, 9f, 61f)
        cubicTo(9f, 41f, 25f, 26f, 50f, 26f)
        close()
    }
    private val smile = Path()

    /**
     * `lids` is 1 with his eyes open and 0 with them shut, and `joy` turns them into the
     * two arcs of somebody pleased.
     */
    fun draw(canvas: Canvas, sway: Float = 0f, lids: Float = 1f, lookX: Float = 0f, lookY: Float = 0f, joy: Float = 0f) {
        canvas.save()
        canvas.rotate(sway, 50f, 32f)
        line.color = ink
        line.strokeWidth = 6f
        canvas.drawPath(feeler, line)
        canvas.drawCircle(61f, 10f, 7f, fill)
        canvas.restore()
        canvas.drawPath(body, fill)
        eyes(canvas, 42f + lookX, 65f + lookX, 57f + lookY, lids, joy)
    }

    /** The eyes alone, for a face on something else. */
    fun eyes(canvas: Canvas, left: Float, right: Float, y: Float, lids: Float, joy: Float, color: Int = hole) {
        for (x in floatArrayOf(left, right)) {
            if (joy < 0.5f) {
                eye.color = color
                val tall = (9f * lids * (1f - 1.8f * joy)).coerceAtLeast(0.75f)
                canvas.save()
                canvas.rotate(6f, x, y)
                canvas.drawOval(x - 5.4f, y - tall, x + 5.4f, y + tall, eye)
                canvas.restore()
            } else {
                val bend = (joy - 0.5f) * 2f
                line.color = color
                line.strokeWidth = 3.8f
                smile.rewind()
                smile.moveTo(x - 6.2f, y + 3f * bend)
                smile.quadTo(x, y - 11f * bend, x + 6.2f, y + 3f * bend)
                canvas.drawPath(smile, line)
            }
        }
    }
}

/**
 * George himself. He blinks, looks about and sways his feeler, looks where he's told to, and
 * hops when he's pleased. All of it is off when the phone's animations are.
 */
@SuppressLint("ViewConstructor")
class GeorgeView(context: Context, ink: Int = context.getColor(R.color.text), hole: Int = context.getColor(R.color.bg)) : View(context) {
    private val drawing = GeorgeDrawing(ink, hole)
    private var began = 0L
    private var awake = false
    private var joy = 0f
    private var hop = 0f
    private var gazeX = 0f
    private var gazeY = 0f
    private var mood: ValueAnimator? = null
    private var gaze: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun wake() {
        awake = true
        if (began == 0L) began = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Nobody's looking. */
    fun rest() {
        awake = false
    }

    /** Where he looks, from -1 to 1 each way. Nowhere in particular is 0, 0. */
    fun lookAt(x: Float, y: Float) {
        gaze?.cancel()
        if (!movingAllowed()) {
            gazeX = x
            gazeY = y
            return invalidate()
        }
        val (x0, y0) = gazeX to gazeY
        gaze = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = SMOOTH
            addUpdateListener {
                gazeX = x0 + (x - x0) * it.animatedFraction
                gazeY = y0 + (y - y0) * it.animatedFraction
                invalidate()
            }
            start()
        }
    }

    /** Two hops and a pleased face. Without animations, only the face. */
    fun rejoice(stays: Boolean = false) {
        mood?.cancel()
        if (!movingAllowed()) {
            joy = if (stays) 1f else 0f
            return invalidate()
        }
        mood = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_900
            interpolator = null
            addUpdateListener {
                val t = it.animatedFraction
                joy = when {
                    t < 0.1f -> t / 0.1f
                    t < 0.85f || stays -> 1f
                    else -> (1f - t) / 0.15f
                }
                hop = when {
                    t < 0.28f -> sin(t / 0.28f * PI).toFloat()
                    t in 0.32f..0.54f -> 0.55f * sin((t - 0.32f) / 0.22f * PI).toFloat()
                    else -> 0f
                }
                invalidate()
            }
            start()
        }
    }

    fun calmDown() {
        mood?.cancel()
        joy = 0f
        hop = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val alive = awake && movingAllowed()
        val t = if (alive) (SystemClock.uptimeMillis() - began) / 1000f else 0f
        val scale = min(width, height) / 100f
        canvas.translate((width - 100 * scale) / 2, (height - 100 * scale) / 2)
        canvas.scale(scale, scale)
        // Off the ground he's a little taller, on it a little flatter.
        canvas.translate(0f, -14f * hop)
        val stretch = 1f + 0.05f * hop
        canvas.scale(2f - stretch, stretch, 50f, 89f)
        // He doesn't wander off while he's looking at something.
        val idle = if (gazeX == 0f && gazeY == 0f && joy == 0f) 1f else 0f
        drawing.draw(
            canvas,
            sway = if (alive) sway(t) else 0f,
            lids = if (alive && joy == 0f) lids(t) else 1f,
            lookX = gazeX * 11f + idle * if (alive) glance(t, SIDE) else 0f,
            lookY = gazeY * 8f + idle * if (alive) glance(t, UP) else 0f,
            joy = joy,
        )
        if (alive) postInvalidateOnAnimation()
    }

    companion object {
        val SMOOTH = PathInterpolator(0.2f, 0f, 0f, 1f)
        private val IN_OUT = PathInterpolator(0.42f, 0f, 0.58f, 1f)

        /** The feeler, between -7 and 8 degrees. */
        fun sway(t: Float): Float {
            val there = (t / 3.4f) % 2f
            return -7f + 15f * IN_OUT.getInterpolation(if (there < 1f) there else 2f - there)
        }

        /** A blink every 4.6 seconds. */
        fun lids(t: Float): Float {
            if (t < 1.2f) return 1f
            val at = ((t - 1.2f) % 4.6f) / 4.6f
            return when {
                at < 0.94f -> 1f
                at < 0.97f -> 1f - 0.92f * (at - 0.94f) / 0.03f
                else -> 0.08f + 0.92f * (at - 0.97f) / 0.03f
            }
        }

        private val SIDE = floatArrayOf(0f, 0f, 0.3f, 0f, 0.34f, -12f, 0.5f, -12f, 0.54f, 0f, 0.72f, 0f, 0.76f, 3f, 0.88f, 3f, 0.92f, 0f, 1f, 0f)
        private val UP = floatArrayOf(0f, 0f, 0.72f, 0f, 0.76f, -6f, 0.88f, -6f, 0.92f, 0f, 1f, 0f)

        /** A glance to the left, back, then up, every 11 seconds. */
        private fun glance(t: Float, keys: FloatArray): Float {
            if (t < 2f) return 0f
            val at = ((t - 2f) % 11f) / 11f
            for (i in 0 until keys.size - 2 step 2) {
                if (at <= keys[i + 2]) return keys[i + 1] + (keys[i + 3] - keys[i + 1]) * IN_OUT.getInterpolation((at - keys[i]) / (keys[i + 2] - keys[i]))
            }
            return 0f
        }
    }
}
