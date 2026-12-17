package app.george.phone

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.george.phone.core.Chats
import app.george.phone.core.Connection
import app.george.phone.core.Phase
import app.george.phone.core.Question
import app.george.phone.core.Trouble
import java.util.Date
import kotlin.math.hypot

/** The conversation with George, with the other chats behind a panel at the side. The rest is in the settings. */
class MainActivity : Activity(), GeorgeApp.Watcher {
    private val ui by lazy { Ui(this) }
    private val chats get() = george.chats
    private lateinit var drawer: Drawer
    private lateinit var page: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var asking: FrameLayout
    private lateinit var missing: FrameLayout
    private lateinit var newer: FrameLayout
    private lateinit var live: LinearLayout
    private lateinit var ask: EditText
    private lateinit var heading: TextView
    private lateinit var state: TextView
    private lateinit var list: LinearLayout
    private lateinit var foot: TextView
    private lateinit var footDot: Dot
    private val face by lazy { GeorgeView(this) }
    private val main = Handler(Looper.getMainLooper())

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (!welcomed()) return
        page = ui.column().apply { setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(20)) }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            defaultFocusHighlightEnabled = false
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            addView(page)
            // What was above the keyboard's place stays in sight above the keyboard.
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val less = (oldBottom - oldTop) - (bottom - top)
                if (less > 0 && oldBottom > 0) post { scrollBy(0, less) }
            }
        }
        asking = FrameLayout(this).apply { visibility = View.GONE }
        missing = FrameLayout(this)
        newer = FrameLayout(this)
        val all = ui.column(
            top().apply { layoutParams = ui.wide() },
            scroll.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) },
            asking.apply { layoutParams = ui.wide() },
            newer.apply { layoutParams = ui.wide() },
            missing.apply { layoutParams = ui.wide() },
            live().apply { layoutParams = ui.wide() },
            composer().apply { layoutParams = ui.wide() },
        )
        val side = side()
        drawer = Drawer(this, all, side) { open ->
            hideKeys()
            if (open && chats.rows == null || open && george.connection is Connection.Ready) chats.refresh()
            back(open)
            changed()
        }
        drawer.setOnApplyWindowInsetsListener { _, insets ->
            val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            all.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            side.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(drawer)
        saved?.getString("ask")?.let(ask::setText)
        if (saved?.getBoolean("side") == true) drawer.open(true, still = true)
    }

    /** True if there's a computer, and the first steps are behind him. Otherwise they come first. */
    private fun welcomed(): Boolean {
        val paired = george.paired()
        if (paired && (george.welcomed || Need.missing(this).isEmpty())) {
            george.welcomed = true
            return true
        }
        startActivity(Intent(this, WelcomeActivity::class.java))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        return false
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (!::ask.isInitialized) return
        out.putString("ask", ask.text.toString())
        out.putBoolean("side", drawer.open)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        if (!george.paired()) {
            welcomed()
            return
        }
        face.wake()
        inFront = true
        pageLook = ""
        sideLook = ""
        needsLook = ""
        george.watch(this)
        LinkService.start(this)
        if (george.connection is Connection.Ready) chats.refresh()
        main.postDelayed(again, AGAIN_MS)
    }

    override fun onPause() {
        inFront = false
        main.removeCallbacks(again)
        face.rest()
        george.unwatch(this)
        george.changed()
        super.onPause()
    }

    /** What's at work at the computer goes on there without a word to here. */
    private val again = object : Runnable {
        override fun run() {
            val busy = chats.busy || drawer.open && chats.rows.orEmpty().any { it.busy }
            if (busy && george.connection is Connection.Ready && !chats.rowsWait && !chats.reads) chats.refresh()
            main.postDelayed(this, AGAIN_MS)
        }
    }

    // Back closes the panel first

    private val closing = if (Build.VERSION.SDK_INT >= 33) OnBackInvokedCallback { drawer.open(false) } else null

    private fun back(open: Boolean) {
        if (Build.VERSION.SDK_INT < 33 || closing == null) return
        if (open) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, closing) else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closing)
    }

    @Deprecated("Deprecated in Java")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (drawer.open) return drawer.open(false)
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // Drawing

    private fun one(size: Int, tint: Int = R.color.text, bold: Boolean = false) = ui.text("", size, tint, bold).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** Whether he answers aloud: pressed, it's the other way. */
    private val aloud by lazy {
        ui.icon(R.drawable.ic_speaker, "") {
            george.silent = !george.silent
            showAloud()
            george.notice(getString(if (george.silent) R.string.silent_on else R.string.silent_off))
        }.apply { layoutParams = ui.square(48) }
    }

    private fun showAloud() {
        val silent = george.silent
        aloud.setImageResource(if (silent) R.drawable.ic_speaker_off else R.drawable.ic_speaker)
        aloud.contentDescription = getString(if (silent) R.string.aloud_on else R.string.aloud_off)
        aloud.alpha = if (silent) 0.55f else 1f
    }

    private fun top(): View {
        heading = one(17, bold = true).apply { isAccessibilityHeading = true }
        heading.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        state = one(13, R.color.text2).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        return ui.row(
            ui.icon(R.drawable.ic_menu, getString(R.string.chats)) { drawer.open(true) }.apply { layoutParams = ui.square(48) },
            ui.column(heading.apply { layoutParams = ui.wide() }, state.apply { layoutParams = ui.wide() }).apply { layoutParams = ui.rest(6) },
            aloud,
            ui.icon(R.drawable.ic_new, getString(R.string.new_chat)) { fresh() }.apply { layoutParams = ui.square(48) },
        ).apply {
            minimumHeight = ui.dp(56)
            setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(2))
        }
    }

    private fun fresh() {
        chats.begin()
        drawer.open(false)
        changed()
    }

    override fun changed() {
        showAloud()
        val connection = george.connection
        // The computer let this phone go, so it's back to finding one.
        if (connection == Connection.Unpaired && !george.paired()) {
            welcomed()
            return
        }
        drawQuestion()
        drawBar()
        drawLive()
        heading.text = chats.title.ifEmpty { getString(if (chats.lines.isEmpty() && chats.open == null) R.string.app_name else R.string.new_chat) }
        state.visibility = if (connection is Connection.Ready) View.GONE else View.VISIBLE
        state.text = getString(if (connection is Connection.Waiting) R.string.no_mac else R.string.connecting)
        drawNewer()
        drawMissing()
        drawPage(connection)
        drawSide(connection)
        // The screen stays on while he works on it, also when he begins from here.
        val on = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (george.assistant.gate.working()) window.addFlags(on) else window.clearFlags(on)
    }

    override fun notice(text: String) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
    }

    override fun deaf() = MicActivity.ask(this)

    private fun middle(view: TextView) = view.apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
    }

    private fun busyDot(size: Float) = Dot(this, size).also { it.look = Dot.Look.BUSY }

    private fun around() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) }

    // The conversation

    private var pageLook = ""
    private var told: List<Chats.Line> = emptyList()

    private fun drawPage(connection: Connection) {
        val lines = chats.lines
        val look = "$connection|${chats.open}|${chats.gone}|${chats.reads && lines.isEmpty()}|${chats.readSilent}|${Need.HANDS.met(this)}|${george.handsFree}|${lines.isEmpty()}"
        val same = look == pageLook
        if (same && lines == told) return
        val was = told
        told = lines
        pageLook = look
        if (lines.isEmpty()) {
            page.removeAllViews()
            page.gravity = Gravity.CENTER
            return empty(connection)
        }
        page.gravity = Gravity.TOP
        // What stays the same stays in place, down to a selection in it.
        val kept = if (same) lines.zip(was).takeWhile { (a, b) -> a.copy(id = "") == b.copy(id = "") }.size else 0
        if (same) while (page.childCount > kept) page.removeViewAt(page.childCount - 1) else page.removeAllViews()
        for (line in lines.drop(kept)) page.addView(view(line))
        trouble(connection)?.let { page.addView(it, ui.wide(28)) }
        if (connection is Connection.Ready && chats.readSilent) page.addView(silent(), ui.wide(28))
        val moved = !same && was.map { it.copy(id = "") } != lines.map { it.copy(id = "") }
        if (kept < lines.size || moved) scroll.post {
            val last = page.getChildAt(lines.size - 1) ?: return@post
            // To the end; of a long answer, to where it begins.
            val end = (page.height - scroll.height).coerceAtLeast(0)
            val to = if (same && !lines.last().mine) minOf(end, last.top - ui.dp(12)) else end
            if (same && movingAllowed()) scroll.smoothScrollTo(0, to) else scroll.scrollTo(0, to)
        }
    }

    private fun view(line: Chats.Line): View {
        val rest = LinearLayout.LayoutParams.WRAP_CONTENT
        if (line.mine) return ui.content(line.text.ifEmpty { "…" }, 17).apply {
            setTextIsSelectable(true)
            background = ui.shape(ui.color(R.color.surface), 22)
            setPadding(ui.dp(18), ui.dp(11), ui.dp(18), ui.dp(11))
            maxWidth = minOf(resources.displayMetrics.widthPixels, ui.dp(600)) * 3 / 4
            layoutParams = LinearLayout.LayoutParams(rest, rest).apply {
                topMargin = ui.dp(20)
                gravity = Gravity.END
            }
        }
        return ui.column().apply {
            layoutParams = ui.wide(20)
            if (line.text.isNotEmpty()) addView(ui.content(line.text, 17).apply { setTextIsSelectable(true) }, ui.wide())
            if (line.error.isNotEmpty()) addView(ui.content(line.error, 15).apply { setTextColor(ui.color(R.color.danger)) }, ui.wide(if (line.text.isEmpty()) 0 else 6))
            if (line.steps > 0) addView(ui.text(if (line.steps == 1) getString(R.string.step_one) else getString(R.string.step_many, line.steps), 13, R.color.text3), ui.wide(6))
        }
    }

    /** Nothing in it: new, still on its way, or not to be had. */
    private fun empty(connection: Connection) {
        if (chats.open != null) {
            when {
                connection !is Connection.Ready -> trouble(connection)?.let { page.addView(it, ui.wide()) }
                chats.readSilent -> page.addView(silent(), ui.wide())
                chats.reads -> page.addView(busyDot(10f), ui.square(16))
                else -> page.addView(middle(ui.text(getString(R.string.chat_empty), 15, R.color.text2)), ui.wide())
            }
            return
        }
        (face.parent as? ViewGroup)?.removeView(face)
        page.addView(face, ui.square(112))
        page.addView(middle(ui.text(getString(if (chats.gone) R.string.chat_gone else R.string.empty_title), if (chats.gone) 20 else 28, bold = true)).apply { isAccessibilityHeading = true }, ui.wide(14))
        if (chats.gone) return page.addView(middle(ui.text(getString(R.string.chat_gone_text), 15, R.color.text2)), ui.wide(8))
        val words = trouble(connection)
        if (words != null) return page.addView(words, ui.wide(10))
        // How to talk to him: nothing else on the screen says it.
        page.addView(middle(ui.text(getString(if (george.handsFree) R.string.free_hint else if (Need.HANDS.met(this)) R.string.hold_hint_main else R.string.hold_hint_here), 15, R.color.text2)), ui.wide(10))
        if (!george.handsFree) page.addView(ui.button(getString(R.string.free_turn_on)) { startActivity(WelcomeActivity.at(this, WelcomeActivity.Step.FREE)) }, around().apply { topMargin = ui.dp(18) })
    }

    /** A computer that says nothing about its chats. */
    private fun silent() = ui.column(
        middle(ui.text(getString(R.string.chats_old), 15, R.color.text2)),
        ui.button(getString(R.string.try_again)) { chats.refresh() }.apply { layoutParams = around() },
    ).apply { gravity = Gravity.CENTER_HORIZONTAL }

    /** What's wrong with the connection, in a few words, with a way out if there is one. */
    private fun trouble(connection: Connection): View? {
        if (connection !is Connection.Waiting) return null
        val words = middle(ui.text(connectionWords(this, connection), 15, R.color.text2))
        if (connection.why != Trouble.NOT_KNOWN_THERE) return words
        val again = ui.button(getString(R.string.other_computer)) { startActivity(WelcomeActivity.at(this, WelcomeActivity.Step.CONNECT)) }
        return ui.column(words, again.apply { layoutParams = around() }).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    // The chats

    private var sideLook = ""

    private fun side(): View {
        list = ui.column().apply { setPadding(ui.dp(10), 0, ui.dp(10), ui.dp(12)) }
        foot = one(15, R.color.text2)
        footDot = Dot(this, 8f)
        val new = ui.row(
            ui.icon(R.drawable.ic_new, "", pad = 12).apply {
                background = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = ui.square(48)
            },
            ui.text(getString(R.string.new_chat), 16, bold = true).apply { layoutParams = ui.rest(2) },
        ).apply {
            background = ui.pressable(ui.shape(0, 16), 16)
            ui.asButton(this)
            setOnClickListener { fresh() }
        }
        return ui.column(
            new.apply { layoutParams = ui.wide(8).apply { setMargins(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(4)) } },
            ScrollView(this).apply {
                defaultFocusHighlightEnabled = false
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                addView(list)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            },
            ui.row(
                footDot.apply { layoutParams = ui.square(12) },
                foot.apply { layoutParams = ui.rest(10) },
                ui.icon(R.drawable.ic_settings, getString(R.string.settings)) { startActivity(Intent(this, SettingsActivity::class.java)) }.apply { layoutParams = ui.square(48) },
            ).apply {
                layoutParams = ui.wide()
                setPadding(ui.dp(24), ui.dp(6), ui.dp(12), ui.dp(8))
            },
        ).apply {
            setBackgroundColor(ui.color(R.color.side))
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun drawSide(connection: Connection) {
        footDot.look = if (connection is Connection.Ready) Dot.Look.HERE else Dot.Look.AWAY
        foot.text = when (connection) {
            is Connection.Ready -> connection.mac.ifEmpty { getString(R.string.the_mac) }
            is Connection.Waiting -> getString(R.string.no_mac)
            else -> getString(R.string.connecting)
        }
        val rows = chats.rows
        // The day is in it as well: "yesterday" is true for one day.
        val look = "$connection|${chats.open}|$rows|${chats.rowsWait && rows == null}|${chats.rowsSilent}|${System.currentTimeMillis() / DateUtils.DAY_IN_MILLIS}"
        if (look == sideLook) return
        sideLook = look
        list.removeAllViews()
        fun say(words: Int, button: Boolean = false) {
            list.gravity = Gravity.CENTER_VERTICAL
            list.addView(middle(ui.text(getString(words), 15, R.color.text2)).apply { setPadding(ui.dp(18), 0, ui.dp(18), 0) }, ui.wide())
            if (button) list.addView(ui.button(getString(R.string.try_again)) { chats.refresh() }, around().apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        list.gravity = Gravity.TOP
        when {
            rows == null && connection !is Connection.Ready -> return say(if (connection is Connection.Waiting) R.string.chats_away else R.string.connecting)
            chats.rowsSilent -> return say(R.string.chats_old, button = true)
            rows == null -> {
                list.gravity = Gravity.CENTER
                return list.addView(busyDot(10f), ui.square(16))
            }
            rows.isEmpty() -> return say(R.string.chats_none)
        }
        for (row in rows.orEmpty()) list.addView(view(row))
    }

    private fun view(row: Chats.Row): View {
        val title = one(16, bold = row.id == chats.open).apply {
            text = row.title.ifEmpty { getString(R.string.new_chat) }
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        val whenAt = one(12, R.color.text3).apply { text = time(row.at) }
        val last = one(14, R.color.text2).apply {
            text = row.last.replace('\n', ' ')
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        return ui.column(
            ui.row(title.apply { layoutParams = ui.rest() }, whenAt.apply { layoutParams = LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = ui.dp(10) } }).apply { layoutParams = ui.wide() },
            ui.row(last.apply { layoutParams = ui.rest() }).apply {
                layoutParams = ui.wide(1)
                if (row.busy) addView(busyDot(8f), ui.square(12).apply { marginStart = ui.dp(10) })
            },
        ).apply {
            layoutParams = ui.wide(2)
            background = ui.pressable(ui.shape(if (row.id == chats.open) ui.color(R.color.chosen) else 0, 16), 16)
            setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
            ui.asButton(this)
            contentDescription = listOfNotNull(title.text, if (row.busy) getString(R.string.chat_busy) else null, last.text, whenAt.text).joinToString(". ")
            isSelected = row.id == chats.open
            setOnClickListener {
                chats.show(row.id)
                drawer.open(false)
            }
        }
    }

    private fun time(at: Long): String {
        if (at <= 0) return ""
        val (date, now) = Date(at) to System.currentTimeMillis()
        val locale = resources.configuration.locales[0]
        return when {
            DateUtils.isToday(at) -> DateFormat.getTimeFormat(this).format(date)
            DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS) -> getString(R.string.yesterday)
            now - at < 6 * DateUtils.DAY_IN_MILLIS -> DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEE"), date).toString()
            else -> DateFormat.format(DateFormat.getBestDateTimePattern(locale, if (now - at < 300 * DateUtils.DAY_IN_MILLIS) "d MMM" else "d MMM yyyy"), date).toString()
        }
    }

    private fun drawNewer() {
        val release = george.updates.release
        if (newer.tag == release) return
        newer.tag = release
        newer.removeAllViews()
        if (release == null) return
        newer.addView(Update.line(ui, release), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(6)) })
    }

    /** One quiet line about what he still needs, which leads to it. */
    private var needsLook = ""

    private fun drawMissing() {
        val needs = Need.missing(this)
        if ("$needs" == needsLook) return
        needsLook = "$needs"
        missing.removeAllViews()
        missing.visibility = if (needs.isEmpty()) View.GONE else View.VISIBLE
        if (needs.isEmpty()) return
        val title = if (needs.size == 1) getString(R.string.missing_one) else getString(R.string.missing_many, needs.size)
        val row = ui.row(
            ui.column(ui.text(title, 15, bold = true), ui.text(needs.joinToString(" · ") { getString(it.title) }, 14, R.color.text2).apply { layoutParams = ui.wide(1) }).apply { layoutParams = ui.rest() },
            ui.icon(R.drawable.ic_next, "", R.color.text3, pad = 8).apply {
                background = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = ui.square(36)
            },
        ).apply {
            background = ui.pressable(ui.shape(ui.color(R.color.surface), 20), 20)
            setPadding(ui.dp(18), ui.dp(12), ui.dp(10), ui.dp(12))
            ui.asButton(this)
            setOnClickListener { startActivity(WelcomeActivity.next(this@MainActivity)) }
        }
        missing.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(6)) })
    }

    private fun drawQuestion() {
        // Over other apps and over this screen the pill asks, if it's there.
        val question = george.question?.takeIf { george.device.service?.overlay == null }
        if (asking.tag === question) return
        asking.tag = question
        asking.removeAllViews()
        asking.visibility = if (question == null) View.GONE else View.VISIBLE
        if (question == null) return
        val (view, clock) = ui.question(question) { yes -> george.assistant.confirmations.press(question.id, yes) }
        view.background = ui.shape(ui.color(R.color.raised), 24, ui.color(R.color.line))
        view.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18))
        asking.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)) })
        count(clock, question)
    }

    private fun count(clock: TextView, question: Question) {
        if (asking.tag !== question) return
        val here = inFront && hasWindowFocus()
        if (here) george.questionSeen = question.id else if (george.questionSeen == question.id) george.questionSeen = null
        ui.countdown(clock, question, george.questionEnds)
        clock.postDelayed({ count(clock, question) }, 200)
    }

    // What he's at

    private lateinit var liveDot: Dot
    private lateinit var liveWords: TextView

    private fun live(): View {
        liveDot = Dot(this, 9f) { if (george.holding.state == Holding.State.OFF) george.ears.level else george.recorder.level }
        liveWords = one(15, R.color.text2).apply {
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        live = ui.row(liveDot.apply { layoutParams = ui.square(16) }, liveWords.apply { layoutParams = ui.rest(8) }).apply {
            setPadding(ui.dp(24), ui.dp(6), ui.dp(24), ui.dp(8))
            visibility = View.GONE
        }
        return live
    }

    private fun drawLive() {
        val (look, words) = when {
            george.holding.state == Holding.State.ON -> Dot.Look.LISTENING to getString(R.string.listening)
            george.holding.state == Holding.State.LEAVING -> Dot.Look.AWAY to getString(R.string.let_go_cancels)
            george.phase != Phase.IDLE -> Dot.Look.BUSY to george.phaseText.ifEmpty { getString(if (george.phase == Phase.WORKING) R.string.working else R.string.thinking) }
            george.ears.state == Ears.State.LISTENING -> Dot.Look.LISTENING to getString(R.string.free_listening)
            chats.busy -> Dot.Look.BUSY to getString(R.string.chat_busy)
            else -> null to ""
        }
        live.visibility = if (look == null) View.GONE else View.VISIBLE
        look?.let { liveDot.look = it }
        if (liveWords.text.toString() != words) liveWords.text = words
    }

    // Writing and talking to him

    private lateinit var targets: FrameLayout
    private lateinit var go: FrameLayout

    private fun composer(): LinearLayout {
        ask = EditText(this).apply {
            hint = getString(R.string.ask_hint)
            background = null
            setTextColor(ui.color(R.color.text))
            setHintTextColor(ui.color(R.color.text3))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(8_000))
            setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = drawBar()
            })
        }
        targets = FrameLayout(this)
        go = FrameLayout(this)
        val box = ui.column(
            ask.apply { layoutParams = ui.wide() },
            ui.row(targets.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT) }, View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }, go).apply { layoutParams = ui.wide(4) },
        ).apply {
            background = ui.shape(ui.color(R.color.raised), 26, ui.color(R.color.line))
            setPadding(ui.dp(12), ui.dp(6), ui.dp(8), ui.dp(8))
        }
        return ui.column(box.apply { layoutParams = ui.wide() }).apply { setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(10)) }
    }

    private var barLook = ""

    private fun drawBar() {
        val busy = george.phase != Phase.IDLE || george.voice.speaking
        val typed = ask.text.isNotBlank()
        val held = george.holding.state
        val look = "${george.target}|$busy|$typed|$held"
        // Not from under the finger that's holding it.
        if (look == barLook || held != Holding.State.OFF && barLook.isNotEmpty()) return
        barLook = look
        targets.removeAllViews()
        targets.addView(ui.targets(george.target) { george.target = it })
        go.removeAllViews()
        // While it works, there's a stop next to the arrow: adding to the request is still possible.
        val row = ui.row()
        if (busy) row.addView(ui.icon(R.drawable.ic_stop, getString(R.string.stop), R.color.on_solid, ui.color(R.color.danger), pad = 11) { george.dismiss() }.apply { layoutParams = ui.square(48).apply { marginEnd = ui.dp(8) } })
        val end = if (typed) ui.icon(R.drawable.ic_send, getString(R.string.send), R.color.on_solid, ui.color(R.color.solid), pad = 11) { send() } else mic()
        row.addView(end.apply { layoutParams = ui.square(48) })
        go.addView(row)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun mic() = ui.icon(R.drawable.ic_mic, getString(R.string.hold_hint_here), R.color.on_solid, ui.color(R.color.solid), pad = 12).apply {
        ui.asButton(this)
        var (x0, y0) = 0f to 0f
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = event.rawX
                    y0 = event.rawY
                    parent.requestDisallowInterceptTouchEvent(true)
                    if (george.holding.start()) {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        background = ui.pressable(ui.shape(ui.color(R.color.danger), 30), 30)
                    }
                }
                MotionEvent.ACTION_MOVE -> george.holding.leaving(hypot(event.rawX - x0, event.rawY - y0) > ui.dp(130))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    george.holding.stop(event.actionMasked == MotionEvent.ACTION_UP)
                    barLook = ""
                    drawBar()
                }
            }
            true
        }
    }

    private fun hideKeys() = getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(ask.windowToken, 0)

    private fun send() {
        val text = ask.text.toString().trim()
        if (text.isEmpty()) return
        if (george.say(text)) {
            ask.setText("")
            hideKeys()
        }
    }

    companion object {
        private const val AGAIN_MS = 4_000L

        /** It's on screen, and shows answers itself. Main thread only. */
        var inFront = false
            private set
    }
}
