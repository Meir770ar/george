package app.george.phone

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Insets
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.george.phone.GeorgeApp.Meeting
import app.george.phone.core.Connection
import app.george.phone.core.DEFAULT_PORT
import app.george.phone.core.HostPolicy
import app.george.phone.core.Invitation
import app.george.phone.core.Trouble

/**
 * The first steps, one thing on each screen: who he is, the computer, what he needs on this
 * phone, and how to call him. A pairing link from the phone's camera comes in here as well.
 */
class WelcomeActivity : Activity(), GeorgeApp.Watcher {
    enum class Step { HELLO, CONNECT, NO_CAMERA, SCAN, TYPE, CONFIRM, LINK, MISSED, HANDS, FREE, MIC, NOTES, BATTERY, DONE }

    private val ui by lazy { Ui(this) }
    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var star: GeorgeView
    private var insets: Insets = Insets.NONE
    private var page: Page? = null

    // What's kept when the screen turns, or when Android takes the app away for a while.
    private var step = Step.HELLO
    private var host = ""
    private var port = "$DEFAULT_PORT"
    private var code = ""
    private var typed = false
    private var advanced = false
    private var invitation: Invitation? = null
    private var badLink = false
    private var cameraBroke = false
    /** He was told about "Restricted setting". */
    private var blocked = false
    private var skipped = HashSet<Need>()
    /** Only what's missing is asked for, and then it's over. */
    private var onlyNeeds = false
    private var asked: Need? = null
    /** Whether he's to be called by name was settled, one way or the other. */
    private var offered = false

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        stage = FrameLayout(this)
        star = GeorgeView(this)
        root = FrameLayout(this).apply {
            setBackgroundColor(ui.color(R.color.bg))
            addView(stage, full())
            addView(star, FrameLayout.LayoutParams(ui.dp(200), ui.dp(200), Gravity.TOP or Gravity.LEFT))
            clipChildren = false
        }
        root.setOnApplyWindowInsetsListener { _, all ->
            insets = all.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            page?.inset(insets)
            WindowInsets.CONSUMED
        }
        root.viewTreeObserver.addOnPreDrawListener(follow)
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, OnBackInvokedCallback(::back))
        if (state == null) begin(intent) else restore(state)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_VIEW) link(intent) else begin(intent)
    }

    private fun begin(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) return link(intent)
        // Others can open this screen, but only the app itself says where in it.
        if (intent.getStringExtra(MINE) != mine) intent.replaceExtras(Bundle())
        val wanted = intent.getStringExtra(STEP)?.let(Step::valueOf)
        val one = intent.getStringExtra(ONLY)
        when {
            wanted != null -> {
                if (wanted == Step.FREE) onlyNeeds = true
                go(wanted)
            }
            one != null -> {
                onlyNeeds = true
                if (one.isEmpty()) needs() else go(stepOf(Need.valueOf(one)))
            }
            // Fetched back from the settings: the screen knows by itself what to do next.
            page != null -> {}
            !george.paired() -> go(if (george.welcomed) Step.CONNECT else Step.HELLO)
            else -> {
                onlyNeeds = !george.newcomer
                needs()
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        page?.leaving()
        out.putString(STEP, step.name)
        out.putStringArray("typed", arrayOf(host, port, code))
        out.putBooleanArray("flags", booleanArrayOf(typed, advanced, badLink, cameraBroke, blocked, onlyNeeds, offered))
        out.putStringArray("skipped", skipped.map { it.name }.toTypedArray())
        // It's good for five minutes and one use, so there's no harm in Android holding on to it.
        invitation?.let {
            out.putStringArray("hosts", it.hosts.toTypedArray())
            out.putInt("port", it.port)
            out.putString("code", it.code)
        }
    }

    private fun restore(state: Bundle) {
        state.getStringArray("typed")?.let { (a, b, c) ->
            host = a
            port = b
            code = c
        }
        state.getBooleanArray("flags")?.let {
            typed = it[0]
            advanced = it[1]
            badLink = it[2]
            cameraBroke = it[3]
            blocked = it[4]
            onlyNeeds = it[5]
            offered = it[6]
        }
        state.getStringArray("skipped")?.mapTo(skipped, Need::valueOf)
        state.getStringArray("hosts")?.let { invitation = Invitation(it.toList(), state.getInt("port"), state.getString("code").orEmpty()) }
        var at = Step.valueOf(state.getString(STEP) ?: Step.HELLO.name)
        if (at in listOf(Step.LINK, Step.MISSED) && !badLink && george.meeting == Meeting.None) {
            // The app was gone in the middle of it.
            at = if (at == Step.LINK && george.paired()) Step.HANDS else if (invitation != null) Step.CONFIRM else Step.CONNECT
        }
        go(at, still = true)
    }

    override fun onResume() {
        super.onResume()
        star.wake()
        george.onStage = step != Step.DONE
        if (george.paired()) LinkService.start(this) else george.assistant.client.start()
        george.watch(this)
        returned()
    }

    override fun onPause() {
        page?.scanner?.close()
        star.rest()
        george.unwatch(this)
        super.onPause()
    }

    override fun onStop() {
        // Not under the system's own questions, nor on the pages he sends to: his pill would be in the way.
        if (!isChangingConfigurations && asked == null) george.onStage = false
        super.onStop()
    }

    override fun onDestroy() {
        root.viewTreeObserver.removeOnPreDrawListener(follow)
        page?.scanner?.close()
        super.onDestroy()
    }

    // From one step to the next

    /** One screen. */
    private inner class Page(val view: View, val title: CharSequence, val scene: Scene? = null, val scanner: Scanner? = null) {
        var inset: (Insets) -> Unit = { view.setPadding(it.left, it.top, it.right, it.bottom) }
        /** Takes down what was typed. */
        var leaving: () -> Unit = {}
        var changed: () -> Unit = {}
    }

    private fun full() = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)

    private fun go(to: Step, still: Boolean = false) {
        val old = page
        old?.leaving?.invoke()
        old?.scanner?.close()
        val forward = to.ordinal >= step.ordinal
        step = to
        currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        val fresh = when (to) {
            Step.HELLO -> hello()
            Step.CONNECT -> connect()
            Step.NO_CAMERA -> noCamera()
            Step.SCAN -> scan()
            Step.TYPE -> type()
            Step.CONFIRM -> confirm()
            Step.LINK -> linking()
            Step.MISSED -> missed()
            Step.HANDS -> hands()
            Step.FREE -> free()
            Step.MIC -> mic()
            Step.NOTES -> notes()
            Step.BATTERY -> battery()
            Step.DONE -> done()
        }
        page = fresh
        george.onStage = to != Step.DONE
        // Over the camera the bars are always light on dark.
        val light = resources.getBoolean(R.bool.light) && to != Step.SCAN
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (light) bars else 0, bars)
        fresh.inset(insets)
        stage.addView(fresh.view, full())
        if (to != Step.LINK) star.lookAt(0f, 0f)
        star.calmDown()
        moveStar()
        val moves = movingAllowed() && !still && old != null
        // Last, so that a screen reader starts from the new one.
        fresh.view.accessibilityPaneTitle = fresh.title
        if (old != null) {
            old.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (moves) old.view.animate().alpha(0f).setDuration(110).withEndAction { stage.removeView(old.view) }.start() else stage.removeView(old.view)
        }
        if (moves) {
            val side = if (forward == (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)) -1 else 1
            fresh.view.alpha = 0f
            fresh.view.translationX = side * ui.dp(28).toFloat()
            fresh.view.animate().alpha(1f).translationX(0f).setStartDelay(70).setDuration(340).setInterpolator(GeorgeView.SMOOTH).start()
        }
    }

    private fun back() {
        when (step) {
            Step.HELLO -> finish()
            Step.CONNECT -> if (george.paired()) home() else if (george.welcomed) finish() else go(Step.HELLO)
            Step.NO_CAMERA, Step.SCAN, Step.TYPE -> go(Step.CONNECT)
            Step.CONFIRM -> go(if (typed) Step.TYPE else Step.CONNECT)
            Step.LINK -> if (george.meeting == Meeting.Trying) {
                george.forgetMeeting()
                go(Step.CONFIRM)
            } else {
                moveTaskToBack(true)
            }
            Step.MISSED -> again()
            Step.HANDS, Step.FREE, Step.MIC, Step.NOTES, Step.BATTERY, Step.DONE -> if (onlyNeeds) home() else moveTaskToBack(true)
        }
    }

    /** Before Android 13; after that it's the callback above. */
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    /** To the main screen, and these steps are over. */
    private fun home() {
        if (george.paired()) george.welcomed = true
        george.forgetMeeting()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // George, who is the same one on every screen, and walks from place to place

    private val from = RectF()
    private var walk = 1f
    private var walking: ValueAnimator? = null
    private val place = IntArray(2)
    private val corner = IntArray(2)

    private val follow = ViewTreeObserver.OnPreDrawListener {
        val to = spot()
        if (to == null) {
            if (star.alpha > 0f) star.alpha = if (movingAllowed()) (star.alpha - 0.15f).coerceAtLeast(0f) else 0f
        } else {
            val now = if (walk >= 1f || from.isEmpty) to else RectF(mix(from.left, to.left), mix(from.top, to.top), mix(from.right, to.right), mix(from.bottom, to.bottom))
            star.alpha = 1f
            val size = star.layoutParams.width.toFloat()
            star.pivotX = 0f
            star.pivotY = 0f
            star.scaleX = now.width() / size
            star.scaleY = now.height() / size
            star.x = now.left
            star.y = now.top
        }
        true
    }

    private fun mix(a: Float, b: Float) = a + (b - a) * walk

    /** Where the picture on this screen has a place for him. */
    private fun spot(): RectF? {
        val scene = page?.scene ?: return null
        val here = scene.georgeHere() ?: return null
        if (scene.width == 0) return if (from.isEmpty) null else from
        scene.getLocationInWindow(place)
        root.getLocationInWindow(corner)
        // Without the page's own slide, or he'd go twice.
        val slide = page?.view?.translationX ?: 0f
        here.offset(place[0] - corner[0] - slide, (place[1] - corner[1]).toFloat())
        return here
    }

    private fun moveStar() {
        walking?.cancel()
        if (star.alpha == 0f || !movingAllowed()) {
            walk = 1f
            return
        }
        from.set(star.x, star.y, star.x + star.width * star.scaleX, star.y + star.height * star.scaleY)
        walk = 0f
        walking = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = GeorgeView.SMOOTH
            addUpdateListener {
                walk = it.animatedValue as Float
                root.invalidate()
            }
            start()
        }
    }

    // The shape that all of them share

    private val lying get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.screenHeightDp < 520

    private fun heading(words: CharSequence, big: Boolean = false) = ui.text(words, if (big) 36 else 30, bold = true).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setLineSpacing(0f, 1.05f)
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        isAccessibilityHeading = true
    }

    private fun saying(words: CharSequence) = ui.text(words, 17, R.color.text2).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setLineSpacing(0f, 1.22f)
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
    }

    /**
     * A picture with room around it, words under it, and what to do at the bottom, where a
     * thumb is. What doesn't fit can be scrolled to; the buttons stay.
     */
    private fun screen(scene: Scene?, words: List<View>, buttons: List<View>, title: CharSequence, skip: (() -> Unit)? = null, canGoBack: Boolean = true, art: Int = 200): Page {
        val top = ui.row().apply {
            minimumHeight = ui.dp(56)
            setPadding(ui.dp(8), ui.dp(4), ui.dp(12), 0)
            if (canGoBack) addView(ui.icon(R.drawable.ic_back, getString(R.string.back)) { back() }.apply { layoutParams = ui.square(48) })
            addView(View(this@WelcomeActivity), LinearLayout.LayoutParams(0, 1, 1f))
            if (skip != null) addView(ui.quiet(getString(R.string.skip), skip).apply { setPadding(ui.dp(14), 0, ui.dp(14), 0) })
        }
        val wide = ui.dp(440)
        val text = ui.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            words.forEach { addView(it, (it.layoutParams as? LinearLayout.LayoutParams) ?: ui.wide()) }
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16))
        }
        val bottom = if (lying && buttons.size > 1) {
            // Side by side, so that the words keep what height there is.
            ui.row().apply {
                buttons.forEachIndexed { i, button -> addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, if (i == 0) 1.6f else 1f)) }
                setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(12))
            }
        } else ui.column().apply {
            buttons.forEachIndexed { i, button -> addView(button, ui.wide(if (i == 0) 0 else 6)) }
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(if (buttons.size > 1) 8 else 20))
        }
        fun narrow(view: View) = Narrow(wide).apply { addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)) }
        fun scroll(inside: View) = ScrollView(this).apply {
            isFillViewport = true
            defaultFocusHighlightEnabled = false
            isVerticalScrollBarEnabled = false
            // What goes on below fades out, so that it's seen to go on.
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(ui.dp(36))
            addView(inside)
        }
        val all = if (lying) {
            // On its side there's width to spare and no height: the picture goes beside the words.
            val right = ui.column(
                scroll(ui.column(narrow(text)).apply { gravity = Gravity.CENTER_VERTICAL }).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) },
                narrow(bottom).apply { layoutParams = ui.wide() },
            )
            val body = ui.row()
            if (scene != null) body.addView(scene, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.8f).apply { setMargins(ui.dp(24), 0, 0, ui.dp(16)) })
            body.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            ui.column(top, body.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) })
        } else {
            val inside = ui.column()
            if (scene != null) {
                // On a short screen, or with large letters, the words come before the picture.
                val setup = resources.configuration
                val room = ((setup.screenHeightDp / setup.fontScale - 460) / 300f).coerceIn(0.3f, 1f)
                inside.addView(Room(ui.dp((art * room).toInt())).apply { addView(scene, full()) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(20)) })
            }
            inside.addView(narrow(text), ui.wide())
            ui.column(
                top,
                scroll(inside).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) },
                narrow(bottom).apply { layoutParams = ui.wide() },
            )
        }
        return Page(all, title, scene)
    }

    /** Not wider than a hand, in the middle. */
    private inner class Narrow(private val most: Int) : FrameLayout(this) {
        override fun onMeasure(width: Int, height: Int) {
            super.onMeasure(width, height)
            val child = getChildAt(0) ?: return
            if (measuredWidth > most) {
                child.measure(MeasureSpec.makeMeasureSpec(most, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                setMeasuredDimension(measuredWidth, child.measuredHeight)
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val child = getChildAt(0) ?: return
            val x = (r - l - child.measuredWidth) / 2
            child.layout(x, 0, x + child.measuredWidth, child.measuredHeight)
        }
    }

    /** Takes what room is left, but never less than a picture needs. */
    private inner class Room(private val least: Int) : FrameLayout(this) {
        override fun onMeasure(width: Int, height: Int) {
            val given = MeasureSpec.getSize(height)
            val tall = if (MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED) least else maxOf(given, least)
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(tall, MeasureSpec.EXACTLY))
        }
    }

    // Hello

    private fun hello(): Page {
        val title = getString(R.string.hello_title)
        return screen(
            Alone(this, 190f),
            listOf(heading(title, big = true), saying(getString(R.string.hello_text)).apply { layoutParams = ui.wide(12) }),
            listOf(
                ui.main(getString(R.string.start)) { go(Step.CONNECT) },
                // The other language, named in itself, for whoever can't read this one.
                ui.quiet(if (Lang.now(this) == Lang.HEBREW) "English" else "עברית") {
                    Lang.choose(this, if (Lang.now(this) == Lang.HEBREW) Lang.ENGLISH else Lang.HEBREW)
                }.apply { contentDescription = getString(R.string.language) },
            ),
            title, canGoBack = false,
        )
    }

    // The computer

    private fun connect(): Page {
        val title = getString(R.string.connect_title)
        return screen(
            WhereScene(this),
            listOf(
                heading(title),
                saying(getString(R.string.connect_text)).apply { layoutParams = ui.wide(12) },
                saying(getString(R.string.connect_wifi)).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(ui.color(R.color.text3))
                    layoutParams = ui.wide(12)
                },
            ),
            listOf(ui.main(getString(R.string.scan)) { wantCamera() }, ui.quiet(getString(R.string.type_instead)) { go(Step.TYPE) }),
            title,
        )
    }

    private fun wantCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) go(Step.SCAN) else requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA)
    }

    private fun noCamera(): Page {
        val title = getString(R.string.camera_title)
        return screen(
            Alone(this, 130f),
            listOf(heading(title), saying(getString(if (cameraBroke) R.string.camera_failed else R.string.camera_text)).apply { layoutParams = ui.wide(12) }),
            if (cameraBroke) {
                listOf(ui.main(getString(R.string.type_instead)) { go(Step.TYPE) }, ui.quiet(getString(R.string.try_again)) { wantCamera() })
            } else {
                listOf(ui.main(getString(R.string.type_instead)) { go(Step.TYPE) }, ui.quiet(getString(R.string.open_settings)) { Pages.app(this) })
            },
            title,
        )
    }

    private fun scan(): Page {
        cameraBroke = false
        val finder = Viewfinder(this)
        val hint = ui.text(getString(R.string.scan_hint), 18, bold = true).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        var over = false
        val scanner = Scanner(this, found = { words ->
            val seen = Invitation.parse(words, george.policy)
            when {
                over -> {}
                seen == null -> {
                    hint.setText(R.string.scan_other)
                    hint.removeCallbacks(null)
                    hint.postDelayed({ if (!over) hint.setText(R.string.scan_hint) }, 3_000)
                }
                else -> {
                    over = true
                    finder.found()
                    finder.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    typed = false
                    invitation = seen
                    finder.postDelayed({ if (step == Step.SCAN) go(Step.CONFIRM) }, 420)
                }
            }
        }, failed = {
            if (step == Step.SCAN) {
                cameraBroke = true
                go(Step.NO_CAMERA)
            }
        })
        var lit = false
        val white = { button: android.widget.ImageView -> button.apply { imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) } }
        val light = white(ui.icon(R.drawable.ic_light, getString(R.string.scan_light), fill = 0x33FFFFFF)).apply {
            ui.asButton(this)
            setOnClickListener {
                lit = !lit
                isSelected = lit
                scanner.light(lit)
                background = ui.pressable(ui.shape(if (lit) 0x99FFFFFF.toInt() else 0x33FFFFFF, 30), 30)
            }
        }
        val close = white(ui.icon(R.drawable.ic_close, getString(R.string.close), fill = 0x33FFFFFF) { back() })
        val top = ui.row(close.apply { layoutParams = ui.square(48) }, View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }, light.apply { layoutParams = ui.square(48) }).apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), 0) }
        val instead = ui.quiet(getString(R.string.type_instead)) { go(Step.TYPE) }.apply {
            setTextColor(Color.WHITE)
            background = ui.pressable(ui.shape(0x33FFFFFF, 26), 26)
        }
        val all = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(scanner, full())
            addView(finder, full())
            addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(instead, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        val put = Runnable {
            // Under the window, or beside it when the phone is on its side.
            if (lying) {
                val side = finder.window.left.toInt() - ui.dp(40)
                hint.layoutParams = FrameLayout.LayoutParams(side, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = ui.dp(20) }
            } else {
                hint.setPadding(ui.dp(32), finder.window.bottom.toInt() + ui.dp(28), ui.dp(32), 0)
            }
        }
        finder.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> finder.post(put) }
        return Page(all, getString(R.string.scan), scanner = scanner).apply {
            inset = {
                top.setPadding(ui.dp(16) + it.left, ui.dp(8) + it.top, ui.dp(16) + it.right, 0)
                (instead.layoutParams as FrameLayout.LayoutParams).bottomMargin = it.bottom + ui.dp(20)
                instead.requestLayout()
            }
        }
    }

    private fun field(name: Int, type: Int, most: Int, words: String, example: String) = EditText(this).apply {
        setText(words)
        hint = example
        contentDescription = null
        inputType = type
        filters = arrayOf(InputFilter.LengthFilter(most))
        imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        typeface = Typeface.MONOSPACE
        setTextColor(ui.color(R.color.text))
        setHintTextColor(ui.color(R.color.hint))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        background = ui.shape(ui.color(R.color.surface), 16)
        minHeight = ui.dp(58)
        setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14))
        // Numbers and addresses run left to right in any language.
        textDirection = View.TEXT_DIRECTION_LTR
        textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
        id = name
    }

    private fun type(): Page {
        val title = getString(R.string.type_title)
        val address = field(R.string.host, InputType.TYPE_CLASS_PHONE, 140, host, "192.168.1.20")
        // Letters and digits, which the keyboard shouldn't correct or remember.
        val letters = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        val secret = field(R.string.code, letters, 40, Invitation.shownCode(code), "ABCD-2345-EFGH-6789").apply {
            addTextChangedListener(Fours(this))
            typeface = Typeface.MONOSPACE
        }
        val number = field(R.string.port, InputType.TYPE_CLASS_NUMBER, 5, port, "$DEFAULT_PORT")
        fun label(words: Int, of: View) = ui.text(getString(words), 14, R.color.text2).apply {
            labelFor = of.id
            setPadding(ui.dp(4), 0, ui.dp(4), 0)
        }
        fun wrong() = ui.text("", 14, R.color.danger).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(ui.dp(4), ui.dp(6), ui.dp(4), 0)
        }
        val (badHost, badCode, badPort) = List(3) { wrong() }
        // A port other than the usual one has to be in sight.
        if (port.trim() != "$DEFAULT_PORT") advanced = true
        val behind = ui.column(label(R.string.port, number), number.apply { layoutParams = ui.wide(6) }, badPort).apply { visibility = if (advanced) View.VISIBLE else View.GONE }
        lateinit var more: TextView
        more = ui.quiet(getString(R.string.advanced)) {
            advanced = true
            behind.visibility = View.VISIBLE
            more.visibility = View.GONE
            number.requestFocus()
        }.apply {
            setPadding(ui.dp(4), 0, ui.dp(4), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            visibility = if (advanced) View.GONE else View.VISIBLE
        }
        fun tell(where: TextView, words: String?) {
            where.text = words.orEmpty()
            where.visibility = if (words == null) View.GONE else View.VISIBLE
        }
        fun take() {
            host = address.text.toString()
            port = number.text.toString()
            code = secret.text.toString()
            val hosts = host.split(',', ' ', '\n').filter { it.isNotBlank() }
            val plain = Invitation.plainCode(code)
            tell(badHost, if (hosts.isEmpty() || !hosts.all(george.policy::allows)) getString(R.string.bad_host) else null)
            tell(
                badCode,
                when {
                    plain.length != Invitation.CODE_LENGTH -> getString(R.string.bad_code, plain.length)
                    plain.any { it !in Invitation.CODE_LETTERS } -> getString(R.string.bad_letter)
                    else -> null
                },
            )
            tell(badPort, if (port.trim().toIntOrNull()?.let { it in 1..65535 } == true) null else getString(R.string.bad_port))
            if (badPort.visibility == View.VISIBLE) more.callOnClick()
            val told = Invitation.of(host, port, code, george.policy)
            if (told == null) {
                (if (badHost.visibility == View.VISIBLE) address else if (badCode.visibility == View.VISIBLE) secret else number).requestFocus()
                return
            }
            typed = true
            invitation = told
            go(Step.CONFIRM)
        }
        secret.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        secret.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) take()
            action == EditorInfo.IME_ACTION_DONE
        }
        return screen(
            null,
            listOf(
                heading(title),
                saying(getString(R.string.type_text)).apply { layoutParams = ui.wide(10) },
                label(R.string.host, address).apply { layoutParams = ui.wide(28) }, address.apply { layoutParams = ui.wide(6) }, badHost,
                label(R.string.code, secret).apply { layoutParams = ui.wide(18) }, secret.apply { layoutParams = ui.wide(6) }, badCode,
                behind.apply { layoutParams = ui.wide(18) },
                more.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) } },
            ),
            listOf(ui.main(getString(R.string.next), ::take)),
            title,
        ).apply {
            leaving = {
                host = address.text.toString()
                port = number.text.toString()
                code = secret.text.toString()
            }
        }
    }

    /** A pairing link, from the camera or from anywhere else: it only gets as far as the question. */
    private fun link(intent: Intent) {
        val link = intent.dataString.orEmpty()
        // Not again when the screen turns.
        setIntent(Intent(this, WelcomeActivity::class.java))
        george.forgetMeeting()
        val told = Invitation.parse(link, george.policy)
        badLink = told == null
        typed = false
        invitation = told
        go(if (told == null) Step.MISSED else Step.CONFIRM)
    }

    /** The safety check: what's on the computer has to be what's here. */
    private fun confirm(): Page {
        val told = invitation ?: return connect().also { step = Step.CONNECT }
        val title = getString(R.string.ask_title)
        val numbers = ui.column().apply {
            background = ui.shape(ui.color(R.color.surface), 20)
            setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16))
            for (host in told.hosts) {
                addView(ui.text(host, if (told.hosts.size > 3) 17 else 21).apply {
                    typeface = Typeface.MONOSPACE
                    textDirection = View.TEXT_DIRECTION_LTR
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                    gravity = Gravity.CENTER
                }, ui.wide())
            }
            addView(ui.text(getString(R.string.ask_port, told.port), 14, R.color.text2).apply {
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                gravity = Gravity.CENTER
            }, ui.wide(4))
        }
        val yes = ui.main(getString(R.string.ask_yes)) { pair(told) }
        // Not through something drawn over it, and not by a finger that was already on its way down.
        yes.filterTouchesWhenObscured = true
        yes.isEnabled = false
        yes.postDelayed({ yes.isEnabled = true }, 500)
        val words = arrayListOf<View>(heading(title), numbers.apply { layoutParams = ui.wide(18) }, saying(getString(R.string.ask_text)).apply { layoutParams = ui.wide(18) })
        if (george.paired()) words.add(saying(getString(R.string.ask_replaces)).apply { layoutParams = ui.wide(8) })
        return screen(ComputerScene(this), words, listOf(yes, ui.quiet(getString(R.string.ask_no)) { back() }), title, art = 120)
    }

    private fun pair(told: Invitation) {
        george.forgetMeeting()
        george.meet(told)
        go(Step.LINK)
    }

    private fun linking(): Page {
        val scene = LinkScene(this)
        // How it stood when the screen was made: something else when it only turned.
        val came = george.meeting
        val title = heading(getString(R.string.linking_title)).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val words = saying(getString(R.string.linking_text)).apply { layoutParams = ui.wide(12) }
        val on = ui.main(getString(R.string.next)) { needs() }.apply { visibility = View.INVISIBLE }
        val side = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f
        val made = screen(scene, listOf(title, words), listOf(on), title.text, canGoBack = false)
        star.post { if (step == Step.LINK && george.meeting == Meeting.Trying) star.lookAt(side, -0.1f) }
        var met = false
        val began = SystemClock.uptimeMillis()
        /** A moment to see them looking, even when the answer is there at once. */
        fun early(least: Long) = movingAllowed() && george.meeting != came && SystemClock.uptimeMillis() - began < least
        made.changed = changed@{
            when (val how = george.meeting) {
                Meeting.Met -> {
                    if (early(1_300)) {
                        star.postDelayed({ if (page === made) made.changed() }, 1_310 - (SystemClock.uptimeMillis() - began))
                        return@changed
                    }
                    words.text = getString(R.string.linked_text, (george.connection as? Connection.Ready)?.mac?.ifEmpty { null } ?: getString(R.string.the_mac))
                    if (met) return@changed
                    met = true
                    val first = movingAllowed() && george.meeting != came
                    scene.meet(atOnce = !first)
                    title.text = getString(R.string.linked_title)
                    on.visibility = View.VISIBLE
                    if (first) {
                        star.lookAt(0f, 0f)
                        star.postDelayed({ if (step == Step.LINK) star.rejoice(stays = true) }, 380)
                        star.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        for (view in listOf(title, words, on)) {
                            view.alpha = 0f
                            view.animate().alpha(1f).setStartDelay(if (view === on) 700 else 120).setDuration(360).start()
                        }
                    } else {
                        star.post { star.rejoice(stays = true) }
                    }
                }
                is Meeting.Missed -> star.postDelayed({ if (step == Step.LINK && george.meeting === how) go(Step.MISSED) }, (900 - (SystemClock.uptimeMillis() - began)).coerceAtLeast(0))
                else -> {}
            }
        }
        // Whoever comes back to it finds it as it is.
        star.post { if (page === made) made.changed() }
        return made
    }

    // When it didn't work

    private class Cause(val title: Int, val words: String)

    private fun missed(): Page {
        val how = george.meeting as? Meeting.Missed
        val number = invitation?.port ?: DEFAULT_PORT
        val filter = Cause(R.string.cause_filter, getString(R.string.cause_filter_text, number))
        val closed = Cause(R.string.cause_closed, getString(R.string.cause_closed_text))
        val vpn = Cause(R.string.cause_vpn, getString(R.string.cause_vpn_text)).takeIf { how?.vpn == true && invitation?.hosts?.all(HostPolicy::isTailnet) != true }
        val wifi = if (how?.lan == false) Cause(R.string.cause_no_wifi, getString(R.string.cause_no_wifi_text)) else Cause(R.string.cause_wifi, getString(R.string.cause_wifi_text))
        val scanning = { if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && !typed) Step.SCAN else if (typed) Step.TYPE else Step.CONNECT }
        val fresh = getString(R.string.new_code)
        return when {
            badLink -> trouble(R.string.link_title, R.string.link_text, emptyList(), fresh, { go(Step.CONNECT) })
            how?.why == Trouble.SILENT -> trouble(R.string.silent_title, R.string.silent_text, listOfNotNull(filter, vpn, closed), getString(R.string.try_again), ::retry, fresh) { go(scanning()) }
            how?.why == Trouble.NOT_OUR_MAC -> trouble(R.string.wrong_title, R.string.wrong_text, emptyList(), getString(R.string.try_again), { go(scanning()) })
            how?.why == Trouble.REFUSED || how?.why == Trouble.NOT_KNOWN_THERE -> trouble(R.string.old_title, R.string.old_text, emptyList(), fresh, {
                code = ""
                go(scanning())
            })
            else -> trouble(R.string.reach_title, R.string.reach_text, if (how?.lan == false) listOfNotNull(wifi, vpn, closed) else listOfNotNull(vpn, wifi, filter, closed), getString(R.string.try_again), ::retry, fresh) { go(scanning()) }
        }
    }

    private fun retry() {
        // The code may still be good: it's for five minutes, and it hasn't been used.
        invitation?.let(::pair) ?: go(Step.CONNECT)
    }

    /** Back to where a computer is chosen. */
    private fun again() {
        badLink = false
        george.forgetMeeting()
        go(if (typed) Step.TYPE else Step.CONNECT)
    }

    private fun trouble(title: Int, words: Int, causes: List<Cause>, button: String, pressed: () -> Unit, other: String? = null, otherwise: () -> Unit = {}): Page {
        val list = ui.column().apply {
            for ((i, cause) in causes.withIndex()) {
                val row = ui.row(
                    ui.text("${i + 1}", 15, R.color.text2, bold = true).apply {
                        gravity = Gravity.CENTER
                        textAlignment = View.TEXT_ALIGNMENT_CENTER
                        background = ui.shape(ui.color(R.color.surface), 16)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = LinearLayout.LayoutParams(ui.dp(32), ui.dp(32))
                    },
                    ui.column(ui.text(getString(cause.title), 17, bold = true), ui.text(cause.words, 15, R.color.text2).apply { layoutParams = ui.wide(2) }).apply { layoutParams = ui.rest(14) },
                )
                row.gravity = Gravity.TOP
                // Read as one thing.
                row.isFocusable = true
                addView(row, ui.wide(if (i == 0) 0 else 18))
            }
        }
        val said = getString(title)
        val all = arrayListOf<View>(heading(said), saying(getString(words)).apply { layoutParams = ui.wide(10) })
        if (causes.isNotEmpty()) all.add(list.apply { layoutParams = ui.wide(26) })
        val buttons = arrayListOf<View>(ui.main(button) {
            badLink = false
            pressed()
        })
        if (other != null) buttons.add(ui.quiet(other) { otherwise() })
        return screen(if (causes.isEmpty()) Alone(this, 130f) else null, all, buttons, said)
    }

    // What he needs on this phone

    /** To the next thing that's missing, or to the end. */
    private fun needs() {
        val next = Need.missing(this).firstOrNull { it !in skipped }
        when {
            // Before the microphone, which is asked for with what it's for.
            !offered && !onlyNeeds && !george.handsFree && next != Need.HANDS -> go(Step.FREE)
            next != null -> go(stepOf(next))
            onlyNeeds -> home()
            else -> go(Step.DONE)
        }
    }

    private fun stepOf(need: Need) = when (need) {
        Need.HANDS -> Step.HANDS
        Need.MIC -> Step.MIC
        Need.NOTES -> Step.NOTES
        Need.BATTERY -> Step.BATTERY
    }

    private fun needOf(step: Step) = Need.entries.firstOrNull { stepOf(it) == step }

    private fun skip(need: Need): () -> Unit = {
        skipped.add(need)
        needs()
    }

    private fun need(need: Need, scene: Scene, title: Int, words: List<Int>, button: Int, pressed: () -> Unit, extra: View? = null): Page {
        val all = arrayListOf<View>(heading(getString(title)))
        words.forEachIndexed { i, it ->
            all.add(
                saying(getString(it)).apply {
                    // Why first, and then what to do there.
                    if (i > 0) setTextColor(ui.color(R.color.text))
                    layoutParams = ui.wide(if (i == 0) 12 else 14)
                },
            )
        }
        return screen(scene, all, listOfNotNull(ui.main(getString(button), pressed), extra), getString(title), skip = skip(need), canGoBack = false)
    }

    private fun hands() = if (blocked) {
        need(Need.HANDS, SwitchScene(this, blocked = true), R.string.blocked_title, listOf(R.string.blocked_text), R.string.blocked_open, {
            asked = Need.HANDS
            toAppInfo = true
            Pages.app(this)
        }, ui.quiet(getString(R.string.blocked_back)) {
            blocked = false
            go(Step.HANDS)
        })
    } else {
        need(Need.HANDS, SwitchScene(this, blocked = false), R.string.hands_title, listOf(R.string.hands_text, R.string.hands_path), R.string.hands_open, {
            asked = Need.HANDS
            toAppInfo = false
            george.awaitingHands = SystemClock.elapsedRealtime()
            Pages.hands(this)
        })
    }

    /** The main way to call him, and a choice: it isn't on by itself. */
    private fun free(): Page {
        fun chosen(yes: Boolean) {
            offered = true
            if (yes) george.handsFree = true
            needs()
        }
        val title = getString(R.string.free_step_title)
        return screen(
            SayScene(this, getString(R.string.free_example)),
            listOf(heading(title), saying(getString(R.string.free_step_text)).apply { layoutParams = ui.wide(12) }),
            listOf(ui.main(getString(R.string.free_yes)) { chosen(true) }, ui.quiet(getString(R.string.free_no)) { chosen(false) }),
            title, canGoBack = false,
        )
    }

    private var toAppInfo = false
    private var refused = false

    private fun mic() = permission(Need.MIC, VoiceScene(this), R.string.mic_title, if (george.handsFree) R.string.mic_text_free else R.string.mic_text, R.string.mic_open)
    private fun notes() = permission(Need.NOTES, NoteScene(this), R.string.notes_title, R.string.notes_text, R.string.notes_open)

    private fun permission(need: Need, scene: Scene, title: Int, words: Int, button: Int): Page {
        val no = refused
        refused = false
        return need(need, scene, title, listOf(if (no) R.string.refused_text else words), if (no) R.string.open_settings else button, {
            asked = need
            if (no) Pages.app(this) else need.permission?.let { requestPermissions(arrayOf(it), need.ordinal) }
        })
    }

    private fun battery() = need(Need.BATTERY, NightScene(this), R.string.battery_title, listOf(R.string.battery_text), R.string.battery_open, {
        asked = Need.BATTERY
        Pages.battery(this)
    })

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) {
        // Turned away with nothing said, as when the screen turned meanwhile: the question stands.
        if (results.isEmpty()) return
        val yes = results[0] == PackageManager.PERMISSION_GRANTED
        if (request == CAMERA) {
            if (yes) go(Step.SCAN) else if (!shouldShowRequestPermissionRationale(permissions[0])) go(Step.NO_CAMERA)
            return
        }
        val need = Need.entries.getOrNull(request) ?: return
        asked = null
        if (yes) return granted()
        // Android won't ask again, so only its settings are left.
        if (!shouldShowRequestPermissionRationale(permissions[0])) {
            refused = true
            go(stepOf(need))
        }
    }

    /** A nod, and on to the next. */
    private fun granted() {
        star.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        needs()
        star.rejoice()
    }

    /** Back from the phone's settings, or from anywhere. */
    private fun returned() {
        page?.scanner?.open()
        if (step == Step.NO_CAMERA && !cameraBroke && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return go(Step.SCAN)
        if (step == Step.SCAN && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return go(Step.CONNECT)
        val need = needOf(step) ?: return
        val sent = asked == need
        asked = null
        if (need.met(this)) {
            if (sent || need == Need.HANDS) george.awaitingHands = 0
            return granted()
        }
        if (need != Need.HANDS || !sent) return
        // Not on yet. The likeliest reason is that Android held it back; and after that was
        // seen to, it's the same list again.
        blocked = !toAppInfo && Build.VERSION.SDK_INT >= 33
        if (blocked || toAppInfo) go(Step.HANDS)
    }

    // And how to call him

    private fun done(): Page {
        george.welcomed = true
        george.newcomer = false
        george.forgetMeeting()
        val able = Need.HANDS.met(this)
        val free = george.handsFree && Need.MIC.met(this)
        val title = getString(if (able) R.string.done_title else R.string.done_title_no_hands)
        return screen(
            SayScene(this, getString(if (!able) R.string.done_example_no_hands else if (free) R.string.done_example_free else R.string.done_example)),
            listOf(heading(title), saying(getString(if (!able) R.string.done_text_no_hands else if (free) R.string.done_text_free else R.string.done_text)).apply { layoutParams = ui.wide(12) }),
            listOf(ui.main(getString(R.string.done_go)) { home() }),
            title, canGoBack = false,
        )
    }

    // From the app

    override fun changed() {
        page?.changed?.invoke()
        val need = needOf(step)
        // The accessibility service may come up a moment after the screen is back.
        if (need == Need.HANDS && hasWindowFocus() && need.met(this)) granted()
    }

    override fun notice(text: String) {}

    companion object {
        private const val STEP = "step"
        private const val ONLY = "only"
        private const val CAMERA = 100

        private const val MINE = "mine"
        private val mine = java.util.UUID.randomUUID().toString()

        /** Straight to one of the steps. */
        fun at(activity: Activity, step: Step): Intent = Intent(activity, WelcomeActivity::class.java).putExtra(STEP, step.name).putExtra(MINE, mine)

        /** To what he still needs, and back. */
        fun next(activity: android.content.Context, need: Need? = null): Intent = Intent(activity, WelcomeActivity::class.java).putExtra(ONLY, need?.name ?: "").putExtra(MINE, mine)
    }
}
