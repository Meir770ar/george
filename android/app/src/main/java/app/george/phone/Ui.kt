package app.george.phone

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import app.george.phone.core.Guest
import app.george.phone.core.Question
import app.george.phone.core.Target
import app.george.phone.core.Welcome

/** The few pieces every screen of the app is made of. */
class Ui(val context: Context) {
    fun dp(n: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, n.toFloat(), context.resources.displayMetrics).toInt()
    fun color(id: Int) = context.getColor(id)

    fun shape(fill: Int, radius: Int, line: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (line != 0) setStroke(dp(1), line)
    }

    fun pressable(under: Drawable, radius: Int): Drawable = RippleDrawable(ColorStateList.valueOf(color(R.color.press)), under, shape(Color.WHITE, radius))

    fun text(words: CharSequence, size: Int = 16, tint: Int = R.color.text, bold: Boolean = false) = TextView(context).apply {
        text = words
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color(tint))
        setLineSpacing(0f, 1.15f)
        // By the language of the screen, not of the first word: "Android ישאל" is still Hebrew.
        textDirection = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        if (bold) typeface = if (size >= 24) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** Words from the user or from George, which run in their own direction whatever the phone's is. */
    fun content(words: CharSequence, size: Int = 16) = text(words, size).apply {
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        textAlignment = View.TEXT_ALIGNMENT_TEXT_START
    }

    fun button(words: CharSequence, solid: Boolean = false, pressed: () -> Unit) = TextView(context).apply {
        text = words
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(color(if (solid) R.color.on_solid else R.color.text))
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(20), dp(10), dp(20), dp(10))
        background = pressable(if (solid) shape(color(R.color.solid), 24) else shape(Color.TRANSPARENT, 24, color(R.color.line)), 24)
        asButton(this)
        setOnClickListener { pressed() }
    }

    /** The one thing to do on a screen. */
    fun main(words: CharSequence, pressed: () -> Unit) = button(words, solid = true, pressed).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        minHeight = dp(56)
        background = pressable(shape(color(R.color.solid), 28), 28)
    }

    /** What else there is to do, said quietly. */
    fun quiet(words: CharSequence, pressed: () -> Unit) = button(words, solid = false, pressed).apply {
        setTextColor(color(R.color.text2))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        minHeight = dp(52)
        background = pressable(shape(Color.TRANSPARENT, 26), 26)
    }

    fun icon(id: Int, name: String, tint: Int = R.color.text, fill: Int = Color.TRANSPARENT, pad: Int = 12, pressed: (() -> Unit)? = null) = ImageView(context).apply {
        setImageResource(id)
        imageTintList = ColorStateList.valueOf(color(tint))
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        contentDescription = name
        background = pressable(shape(fill, 30), 30)
        if (pressed != null) {
            asButton(this)
            setOnClickListener { pressed() }
        }
    }

    fun asButton(view: View) {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
    }

    fun switch(name: String, now: Boolean, changed: (Boolean) -> Unit) = Switch(context).apply {
        isChecked = now
        contentDescription = name
        // The phone's own look is in a color of its own, and pale.
        fun both(on: Drawable, off: Drawable) = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), on)
            addState(intArrayOf(), off)
        }
        fun pill(fill: Int) = shape(color(fill), 16).apply { setSize(dp(52), dp(32)) }
        // Not as an InsetDrawable: the switch would take that for a shadow, and shrink what's under it instead.
        fun knob(fill: Int) = LayerDrawable(arrayOf(shape(color(fill), 12).apply { setSize(dp(24), dp(24)) })).apply { setLayerInset(0, dp(4), dp(4), dp(4), dp(4)) }
        trackTintList = null
        thumbTintList = null
        trackDrawable = both(pill(R.color.solid), pill(R.color.faint))
        thumbDrawable = both(knob(R.color.on_solid), knob(R.color.text2))
        switchMinWidth = dp(52)
        showText = false
        background = null
        setOnCheckedChangeListener { _, on -> changed(on) }
    }

    fun column(vararg views: View) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it) }
    }

    fun row(vararg views: View) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    fun gap(height: Int) = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

    fun wide(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    fun rest(start: Int = 0) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(start) }

    fun square(size: Int) = LinearLayout.LayoutParams(dp(size), dp(size))

    /** This phone, or the Mac. */
    fun targets(now: Target, chosen: (Target) -> Unit) = row().apply {
        background = shape(color(R.color.surface), 20)
        setPadding(dp(3), dp(3), dp(3), dp(3))
        for ((which, name) in listOf(Target.PHONE to R.string.target_phone, Target.MAC to R.string.target_mac)) {
            val on = which == now
            addView(
                TextView(context).apply {
                    setText(name)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(color(if (on) R.color.on_solid else R.color.text2))
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    setPadding(dp(16), 0, dp(16), 0)
                    background = pressable(shape(if (on) color(R.color.solid) else Color.TRANSPARENT, 18), 18)
                    isSelected = on
                    asButton(this)
                    setOnClickListener { chosen(which) }
                },
            )
        }
    }

    /** However long the words are, the buttons under them stay in sight. */
    private fun short(words: View) = object : android.widget.ScrollView(context) {
        override fun onMeasure(width: Int, height: Int) = super.onMeasure(width, MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels / 4, MeasureSpec.AT_MOST))
    }.apply {
        defaultFocusHighlightEnabled = false
        addView(words)
    }

    /** A question with its buttons. The text view is for the countdown. */
    fun question(question: Question, pressed: (Boolean) -> Unit): Pair<View, TextView> {
        val clock = text("", 13, R.color.text2)
        val yes = button(context.getString(R.string.confirm_yes), solid = true) { pressed(true) }
        val no = button(context.getString(R.string.confirm_no)) { pressed(false) }
        // Not through something drawn over it, and not by a finger that was already on its way down.
        yes.filterTouchesWhenObscured = true
        yes.isEnabled = false
        yes.postDelayed({ yes.isEnabled = true }, 500)
        val what = short(content(question.what, 17))
        val card = column(
            text(context.getString(R.string.confirm_title), 13, R.color.text2, bold = true),
            what.apply { layoutParams = wide(6) },
            clock.apply { layoutParams = wide(8) },
            row(no.apply { layoutParams = rest() }, yes.apply { layoutParams = rest(10) }).apply { layoutParams = wide(16) },
        )
        return card to clock
    }

    /** May the computer do this here? The text view is for the countdown. */
    fun guest(guest: Guest, mac: String, pressed: (Welcome) -> Unit): Pair<View, TextView> {
        val clock = text("", 13, R.color.text2).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER }
        val once = button(context.getString(R.string.guest_once), solid = true) { pressed(Welcome.ONCE) }
        val always = button(context.getString(R.string.guest_always)) { pressed(Welcome.ALWAYS) }
        val no = quiet(context.getString(R.string.guest_no)) { pressed(Welcome.NO) }
        for (yes in listOf(once, always)) {
            yes.filterTouchesWhenObscured = true
            yes.isEnabled = false
            yes.postDelayed({ yes.isEnabled = true }, 550)
        }
        val what = short(content(guest.text, 18))
        val card = column(
            text(context.getString(R.string.guest_title, mac), 15, R.color.text2),
            what.apply { layoutParams = wide(8) },
            once.apply { layoutParams = wide(18) },
            always.apply { layoutParams = wide(8) },
            no.apply { layoutParams = wide(2) },
            clock.apply { layoutParams = wide(0) },
        )
        return card to clock
    }

    fun countdown(clock: TextView, question: Question, ends: Long) {
        val left = ((ends - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0).toInt()
        val words = context.getString(if (question.strict) R.string.confirm_strict else R.string.confirm_soon, left)
        if (clock.text.toString() != words) clock.text = words
    }
}
