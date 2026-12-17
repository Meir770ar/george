package app.george.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * A small picture above the words of a step, drawn in dp on a sheet of `w` by `h` that
 * grows and shrinks to the room there is. George isn't part of it: he's one and the same
 * all the way through, and each picture only says where he stands.
 */
@SuppressLint("ViewConstructor")
abstract class Scene(context: Context, protected val w: Float, protected val h: Float, private val still: Float) : View(context) {
    protected val text = context.getColor(R.color.text)
    protected val dim = context.getColor(R.color.text3)
    protected val faint = context.getColor(R.color.faint)
    protected val card = context.getColor(R.color.raised)
    protected val back = context.getColor(R.color.bg)
    protected val solid = context.getColor(R.color.solid)
    protected val onSolid = context.getColor(R.color.on_solid)
    protected val rtl get() = layoutDirection == LAYOUT_DIRECTION_RTL

    private val began = SystemClock.uptimeMillis()
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val letters = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var scale = 1f
    private var left = 0f
    private var top = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Where George stands, on the sheet. */
    open val george: RectF? = null

    /** The same in the view's own points. */
    fun georgeHere(): RectF? = george?.let { RectF(left + it.left * scale, top + it.top * scale, left + it.right * scale, top + it.bottom * scale) }

    /** `t`: seconds since it appeared, or the moment that says it all if nothing may move. */
    protected abstract fun draw(canvas: Canvas, t: Float)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fit()

    private fun fit() {
        scale = min(min(width / w, height / h), resources.displayMetrics.density * 1.3f)
        left = (width - w * scale) / 2
        top = (height - h * scale) / 2
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        val moves = movingAllowed()
        draw(canvas, if (moves) (SystemClock.uptimeMillis() - began) / 1000f else still)
        if (moves) postInvalidateOnAnimation()
    }

    protected fun box(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int, line: Int = 0) {
        paint.color = color
        canvas.drawRoundRect(l, t, r, b, radius, radius, paint)
        if (line == 0) return
        pen.color = line
        pen.strokeWidth = 1f
        canvas.drawRoundRect(l, t, r, b, radius, radius, pen)
    }

    /** One line of words, from the side that lines start at, or around the middle. */
    protected fun words(canvas: Canvas, words: String, x: Float, y: Float, size: Float, color: Int, room: Float, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) {
        letters.textSize = size
        letters.color = color
        letters.textAlign = align
        letters.typeface = if (bold) medium else Typeface.DEFAULT
        while (letters.textSize > size * 0.7f && letters.measureText(words) > room) letters.textSize -= 0.5f
        canvas.drawText(TextUtils.ellipsize(words, letters, room, TextUtils.TruncateAt.END).toString(), x, y, letters)
    }

    /** A finger's press at a moment: 0 before and after, up to 1. */
    protected fun press(t: Float, at: Float) = if (t < at - 0.12f || t > at + 0.35f) 0f else sin(((t - at + 0.12f) / 0.47f) * PI).toFloat()

    protected fun ramp(t: Float, from: Float, over: Float) = GeorgeView.SMOOTH.getInterpolation(((t - from) / over).coerceIn(0f, 1f))

    protected fun withAlpha(color: Int, alpha: Float) = (color and 0xffffff) or (((color ushr 24) * alpha.coerceIn(0f, 1f)).toInt() shl 24)
}

/** George, and nothing else. */
class Alone(context: Context, size: Float = 168f) : Scene(context, size, size, 0f) {
    override val george = RectF(0f, 0f, size, size)
    override fun draw(canvas: Canvas, t: Float) {}
}

/** Where the code is, on the computer: Settings, Phone, Pair a phone. In English, as it is there. */
class WhereScene(context: Context) : Scene(context, 300f, 236f, still = 5f) {
    override val george get() = if (rtl) RectF(24f, -2f, 84f, 58f) else RectF(216f, -2f, 276f, 58f)
    private val arrow = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 15f)
        lineTo(4.1f, 11.6f)
        lineTo(6.8f, 17.6f)
        lineTo(9.6f, 16.4f)
        lineTo(6.9f, 10.5f)
        lineTo(12f, 10f)
        close()
    }

    override fun draw(canvas: Canvas, t: Float) {
        // Once through, a while to look at the code, and again.
        val now = t % 8f
        val over = 1f - ramp(now, 7.4f, 0.5f)
        // The window, which George sits on the edge of.
        box(canvas, 0f, 50f, 300f, 236f, 16f, card, faint)
        for (i in 0..2) {
            paint.color = faint
            canvas.drawCircle(17f + 13f * i, 67f, 4f, paint)
        }
        words(canvas, "Settings", 150f, 71f, 11f, dim, 90f, Paint.Align.CENTER)
        val phone = ramp(now, 1.35f, 0.25f) * over
        for ((i, y) in floatArrayOf(100f, 124f, 172f, 196f).withIndex()) {
            paint.color = faint
            canvas.drawRoundRect(26f, y - 3.5f, 26f + floatArrayOf(44f, 36f, 48f, 40f)[i], y + 3.5f, 3.5f, 3.5f, paint)
        }
        box(canvas, 14f, 136f, 98f, 160f, 8f, withAlpha(solid, phone))
        words(canvas, "Phone", 26f, 152.5f, 12.5f, if (phone > 0.5f) onSolid else text, 66f, bold = true)
        pen.color = faint
        pen.strokeWidth = 1f
        canvas.drawLine(112f, 86f, 112f, 236f, pen)
        val code = ramp(now, 3.3f, 0.45f) * over
        if (code < 1f && phone > 0f) {
            val push = 1f - 0.05f * press(now, 2.9f)
            canvas.save()
            canvas.scale(push, push, 206f, 160f)
            val seen = phone * (1f - code)
            box(canvas, 152f, 143f, 260f, 177f, 17f, withAlpha(solid, seen))
            words(canvas, "Pair a phone", 206f, 164.5f, 12.5f, withAlpha(onSolid, seen), 100f, Paint.Align.CENTER, bold = true)
            canvas.restore()
        }
        if (code > 0f) {
            canvas.save()
            canvas.scale(0.9f + 0.1f * code, 0.9f + 0.1f * code, 206f, 160f)
            qr(canvas, 150f, 104f, 112f, code)
            canvas.restore()
        }
        // The pointer goes to each, and presses.
        val (x, y) = when {
            now < 2f -> point(now, 0.4f, 190f, 205f, 62f, 150f)
            else -> point(now, 2.05f, 62f, 150f, 214f, 163f)
        }
        val there = (1f - ramp(now, 3.5f, 0.3f)) * ramp(now, 0.1f, 0.3f)
        if (there > 0f) {
            canvas.save()
            canvas.translate(x, y)
            val push = 1f - 0.15f * (press(now, 1.3f) + press(now, 2.9f))
            canvas.scale(push, push)
            paint.color = withAlpha(text, there)
            canvas.drawPath(arrow, paint)
            pen.color = withAlpha(back, there)
            pen.strokeWidth = 1.2f
            canvas.drawPath(arrow, pen)
            canvas.restore()
        }
    }

    private fun point(t: Float, from: Float, x0: Float, y0: Float, x1: Float, y1: Float): Pair<Float, Float> {
        val f = ramp(t, from, 0.75f)
        return x0 + (x1 - x0) * f to y0 + (y1 - y0) * f
    }

    /** It only looks like a code. */
    private fun qr(canvas: Canvas, x: Float, y: Float, size: Float, seen: Float) {
        box(canvas, x, y, x + size, y + size, 10f, withAlpha(0xffffffff.toInt(), seen))
        val n = 21
        val one = (size - 18f) / n
        paint.color = withAlpha(0xff111111.toInt(), seen)
        val at = { i: Int -> 9f + i * one }
        for (row in 0 until n) for (column in 0 until n) {
            val corner = (row < 8 && (column < 8 || column > n - 9)) || (row > n - 9 && column < 8)
            if (corner || (row * 7 + column * 13 + row * column * 5 + (row xor column) * 3) % 7 > 2) continue
            canvas.drawRect(x + at(column), y + at(row), x + at(column) + one + 0.15f, y + at(row) + one + 0.15f, paint)
        }
        for ((row, column) in listOf(0 to 0, 0 to n - 7, n - 7 to 0)) {
            val (cx, cy) = x + at(column) to y + at(row)
            paint.color = withAlpha(0xff111111.toInt(), seen)
            canvas.drawRoundRect(cx, cy, cx + 7 * one, cy + 7 * one, 3f, 3f, paint)
            paint.color = withAlpha(0xffffffff.toInt(), seen)
            canvas.drawRoundRect(cx + one, cy + one, cx + 6 * one, cy + 6 * one, 2f, 2f, paint)
            paint.color = withAlpha(0xff111111.toInt(), seen)
            canvas.drawRoundRect(cx + 2 * one, cy + 2 * one, cx + 5 * one, cy + 5 * one, 1.5f, 1.5f, paint)
        }
    }
}

/** A computer with a face, who may be asleep or awake. */
private fun Scene.computer(canvas: Canvas, drawing: GeorgeDrawing, pen: Paint, paint: Paint, x: Float, y: Float, line: Int, fill: Int, face: Int, lids: Float, joy: Float, lookX: Float) {
    // x, y: the top left of a lid 108 by 74, on its base.
    paint.color = fill
    canvas.drawRoundRect(x, y, x + 108f, y + 74f, 12f, 12f, paint)
    pen.color = line
    pen.strokeWidth = 5f
    canvas.drawRoundRect(x, y, x + 108f, y + 74f, 12f, 12f, pen)
    canvas.drawLine(x - 12f, y + 86f, x + 120f, y + 86f, pen)
    drawing.eyes(canvas, x + 42f + lookX, x + 66f + lookX, y + 37f, lids, joy, face)
}

/** The phone's George looking for the computer, and finding it. */
class LinkScene(context: Context) : Scene(context, 320f, 170f, still = 0f) {
    private val eyes = GeorgeDrawing(text, back)
    private var met = 0f
    private var metAt = 0L

    /** How far each comes toward the other once they've met. */
    private val nearer get() = 33f * met
    override val george
        get() = if (rtl) RectF(206f - nearer, 34f, 312f - nearer, 140f) else RectF(8f + nearer, 34f, 114f + nearer, 140f)

    fun meet(atOnce: Boolean) {
        if (metAt != 0L) return
        metAt = SystemClock.uptimeMillis()
        if (atOnce || !movingAllowed()) {
            met = 1f
            return invalidate()
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650
            interpolator = GeorgeView.SMOOTH
            addUpdateListener {
                met = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun draw(canvas: Canvas, t: Float) {
        val x = if (rtl) 20f + nearer else 192f - nearer
        // Between them, a thought on its way. Once they're together there's no need for it.
        val (from, to) = if (rtl) 202f - nearer to 148f + nearer else 118f + nearer to 172f - nearer
        for (i in 0..4) {
            val f = i / 4f
            val wave = if (movingAllowed()) (0.5f + 0.5f * sin((t * 1.5f - f * 0.8f) * 2 * PI)).toFloat() else 0.5f
            val seen = 0.18f + 0.82f * wave * wave
            paint.color = withAlpha(text, seen * (1f - 2f * met))
            canvas.drawCircle(from + (to - from) * f, 96f, 3f, paint)
        }
        // It sleeps until it's found, and stirs a little now and then.
        val stir = if (t % 3f > 2.7f) 0.25f else 0f
        computer(canvas, eyes, pen, paint, x, 46f, text, card, text, lids = maxOf(stir, met), joy = ((met - 0.6f) / 0.4f).coerceIn(0f, 1f), lookX = 0f)
    }
}

/** One computer, looking back at you: is it yours? */
class ComputerScene(context: Context, private val tired: Boolean = false) : Scene(context, 150f, 104f, still = 0f) {
    private val eyes = GeorgeDrawing(text, back)
    override fun draw(canvas: Canvas, t: Float) {
        computer(canvas, eyes, pen, paint, 21f, 8f, text, card, text, lids = if (tired) 0f else GeorgeView.lids(t + 1f), joy = 0f, lookX = 0f)
    }
}

/** The way through the phone's settings, as it looks there. */
class SwitchScene(context: Context, private val blocked: Boolean) : Scene(context, 300f, 210f, still = 4f) {
    private val face = GeorgeDrawing(context.getColor(R.color.paper), context.getColor(R.color.ink))
    private val installed = context.getString(R.string.mock_installed)
    private val allow = context.getString(R.string.mock_allow)
    private val name = context.getString(R.string.app_name)

    /** From the side that lines start at. */
    private fun x(at: Float) = if (rtl) w - at else at
    private val start get() = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT

    private fun span(canvas: Canvas, from: Float, t: Float, to: Float, b: Float, r: Float, color: Int, line: Int = 0) = box(canvas, min(x(from), x(to)), t, maxOf(x(from), x(to)), b, r, color, line)

    override fun draw(canvas: Canvas, t: Float) {
        val now = t % 6f
        span(canvas, 0f, 0f, 300f, 210f, 22f, card, faint)
        if (blocked) info(canvas, now) else list(canvas, now)
    }

    private fun icon(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        paint.color = context.getColor(R.color.ink)
        canvas.drawRoundRect(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2, size * 0.3f, size * 0.3f, paint)
        pen.color = faint
        pen.strokeWidth = 1f
        canvas.drawRoundRect(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2, size * 0.3f, size * 0.3f, pen)
        canvas.save()
        canvas.translate(cx - size * 0.33f, cy - size * 0.32f)
        canvas.scale(size * 0.0066f, size * 0.0066f)
        face.draw(canvas)
        canvas.restore()
    }

    private fun list(canvas: Canvas, now: Float) {
        // First the list of everything, then what's behind "Installed apps".
        val inside = ramp(now, 1.5f, 0.45f)
        canvas.save()
        canvas.clipRect(1f, 1f, 299f, 209f)
        val slide = if (rtl) 1f else -1f
        canvas.translate(slide * 80f * inside, 0f)
        for ((i, y) in floatArrayOf(34f, 78f, 166f).withIndex()) {
            paint.color = withAlpha(faint, 1f - inside)
            canvas.drawCircle(x(34f), y, 11f, paint)
            val long = floatArrayOf(92f, 124f, 104f)[i]
            span(canvas, 58f, y - 4f, 58f + long, y + 4f, 4f, withAlpha(faint, 1f - inside))
        }
        val push = press(now, 1.2f)
        span(canvas, 10f, 100f, 290f, 144f, 14f, withAlpha(faint, push * (1f - inside)))
        paint.color = withAlpha(text, 1f - inside)
        canvas.drawCircle(x(34f), 122f, 11f, paint)
        words(canvas, installed, x(58f), 127f, 15f, withAlpha(text, 1f - inside), 196f, start, bold = true)
        chevron(canvas, 274f, 122f, withAlpha(dim, 1f - inside))
        finger(canvas, x(180f), 124f, now, 1.2f, 0.5f)
        canvas.restore()
        if (inside == 0f) return
        canvas.save()
        canvas.translate(-slide * 60f * (1f - inside), 0f)
        words(canvas, installed, x(24f), 40f, 14f, withAlpha(dim, inside), 240f, start)
        canvas.saveLayerAlpha(0f, 0f, 300f, 210f, (255 * inside).toInt())
        icon(canvas, x(46f), 105f, 44f)
        words(canvas, name, x(82f), 111f, 18f, text, 130f, start, bold = true)
        val on = ramp(now, 3.2f, 0.3f)
        span(canvas, 228f, 90f, 278f, 120f, 15f, if (on > 0.5f) solid else faint)
        paint.color = if (on > 0.5f) onSolid else dim
        canvas.drawCircle(x(243f + 20f * on), 105f, 11f, paint)
        canvas.restore()
        finger(canvas, x(252f), 108f, now, 3.1f, 2.4f)
        canvas.restore()
    }

    private fun info(canvas: Canvas, now: Float) {
        icon(canvas, 150f, 92f, 58f)
        words(canvas, name, 150f, 146f, 18f, text, 200f, Paint.Align.CENTER, bold = true)
        for ((i, from) in floatArrayOf(36f, 120f, 204f).withIndex()) span(canvas, from, 172f, from + 60f, 180f, 4f, withAlpha(faint, 1f - 0.15f * i))
        paint.color = text
        for (i in -1..1) canvas.drawCircle(x(272f), 30f + i * 6.5f, 2.2f, paint)
        pen.color = withAlpha(text, 0.35f)
        pen.strokeWidth = 1.6f
        canvas.drawCircle(x(272f), 30f, 17f + 3f * press(now, 1.2f), pen)
        finger(canvas, x(270f), 33f, now, 1.2f, 0.5f)
        val open = ramp(now, 1.4f, 0.3f)
        if (open == 0f) return
        canvas.save()
        canvas.scale(0.9f + 0.1f * open, 0.9f + 0.1f * open, x(280f), 40f)
        span(canvas, 62f, 54f, 284f, 102f, 14f, withAlpha(solid, open))
        words(canvas, allow, x(80f), 83f, 14.5f, withAlpha(onSolid, open), 186f, start, bold = true)
        canvas.restore()
        finger(canvas, x(170f), 86f, now, 3f, 2.3f)
    }

    private fun chevron(canvas: Canvas, at: Float, y: Float, color: Int) {
        pen.color = color
        pen.strokeWidth = 2f
        val d = if (rtl) -4f else 4f
        canvas.drawLine(x(at) - d / 2, y - 5f, x(at) + d / 2, y, pen)
        canvas.drawLine(x(at) + d / 2, y, x(at) - d / 2, y + 5f, pen)
    }

    /** Where to press. */
    private fun finger(canvas: Canvas, x: Float, y: Float, now: Float, at: Float, from: Float) {
        val seen = ramp(now, from, 0.25f) * (1f - ramp(now, at + 0.25f, 0.2f))
        if (seen == 0f) return
        val push = press(now, at)
        paint.color = withAlpha(dim, 0.55f * seen)
        canvas.drawCircle(x, y, 15f - 3f * push, paint)
        pen.color = withAlpha(text, 0.7f * seen)
        pen.strokeWidth = 1.5f
        canvas.drawCircle(x, y, 15f - 3f * push, pen)
    }
}

/** George listening: a voice on both sides of him. */
class VoiceScene(context: Context) : Scene(context, 300f, 150f, still = 0.4f) {
    override val george = RectF(85f, 10f, 215f, 140f)
    override fun draw(canvas: Canvas, t: Float) {
        pen.strokeWidth = 5f
        for (side in intArrayOf(-1, 1)) for (i in 0..4) {
            val loud = (0.5f + 0.5f * sin(t * 5.2f - i * 0.9f)) * (0.5f + 0.5f * sin(t * 1.7f + i))
            val tall = (6f + 25f * loud) * (1f - i * 0.12f)
            pen.color = withAlpha(text, 1f - i * 0.2f)
            val x = 150f + side * (84f + i * 14f)
            canvas.drawLine(x, 88f - tall, x, 88f + tall, pen)
        }
    }
}

/** The notification he'll leave, under him. */
class NoteScene(context: Context) : Scene(context, 300f, 206f, still = 3f) {
    override val george = RectF(95f, 7f, 205f, 117f)
    private val name = context.getString(R.string.app_name)
    private val state = context.getString(R.string.connected_to, context.getString(R.string.the_mac))
    private val stop = context.getString(R.string.stop)
    private val small = GeorgeDrawing(context.getColor(R.color.on_solid), context.getColor(R.color.solid))

    override fun draw(canvas: Canvas, t: Float) {
        val there = ramp(t, 0.35f, 0.5f)
        canvas.translate(0f, 18f * (1f - there))
        canvas.saveLayerAlpha(-10f, 90f, 310f, 230f, (255 * there).toInt())
        box(canvas, 0f, 104f, 300f, 204f, 22f, card, faint)
        val (icon, words, align) = if (rtl) Triple(268f, 240f, Paint.Align.RIGHT) else Triple(32f, 60f, Paint.Align.LEFT)
        paint.color = solid
        canvas.drawCircle(icon, 136f, 14f, paint)
        canvas.save()
        canvas.translate(icon - 9.5f, 126f)
        canvas.scale(0.19f, 0.19f)
        small.draw(canvas)
        canvas.restore()
        words(canvas, name, words, 133f, 14f, text, 220f, align, bold = true)
        words(canvas, state, words, 152f, 13f, dim, 220f, align)
        words(canvas, stop, words, 185f, 14f, text, 120f, align, bold = true)
        canvas.restore()
    }
}

/** Night, and George is up. */
class NightScene(context: Context) : Scene(context, 260f, 180f, still = 1f) {
    override val george = RectF(65f, 46f, 195f, 176f)
    private val moon = Path()
    private val bite = Path()

    init {
        moon.addCircle(206f, 34f, 22f, Path.Direction.CW)
        bite.addCircle(196f, 27f, 19f, Path.Direction.CW)
        moon.op(bite, Path.Op.DIFFERENCE)
    }

    override fun draw(canvas: Canvas, t: Float) {
        canvas.save()
        if (rtl) canvas.scale(-1f, 1f, w / 2, 0f)
        paint.color = text
        canvas.drawPath(moon, paint)
        for ((i, star) in listOf(40f to 30f, 84f to 14f, 24f to 78f, 236f to 92f, 140f to 22f).withIndex()) {
            paint.color = withAlpha(text, 0.3f + 0.5f * (0.5f + 0.5f * sin(t * 1.3f + i * 2.1f)))
            canvas.drawCircle(star.first, star.second, if (i % 2 == 0) 2.2f else 1.6f, paint)
        }
        canvas.restore()
    }
}

/** What to say, for a first try. */
class SayScene(context: Context, private val example: String) : Scene(context, 300f, 214f, still = 1f) {
    override val george = RectF(80f, 84f, 220f, 224f)
    override fun draw(canvas: Canvas, t: Float) {
        val there = ramp(t, 0.5f, 0.45f)
        canvas.scale(0.94f + 0.06f * there, 0.94f + 0.06f * there, 150f, 78f)
        box(canvas, 0f, 6f, 300f, 58f, 26f, withAlpha(card, there), withAlpha(faint, there))
        words(canvas, example, 150f, 37.5f, 15.5f, withAlpha(text, there), 268f, Paint.Align.CENTER)
        // From the one who talks, toward the one who listens.
        paint.color = withAlpha(faint, there)
        canvas.drawCircle(150f, 68f, 4.5f, paint)
        canvas.drawCircle(150f, 80f, 2.8f, paint)
    }
}
