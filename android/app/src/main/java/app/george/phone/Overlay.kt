package app.george.phone

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.george.phone.core.Connection
import app.george.phone.core.Guest
import app.george.phone.core.Phase
import app.george.phone.core.Question
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/**
 * George over other apps: one small pill under the middle of the status bar. At rest it's a
 * handle, to hold for talking and to tap for choices. It grows to say what he's doing, to show
 * what he says, and to ask. It's drawn by the accessibility service, so it needs no permission
 * of its own, and other apps' buttons keep working under it.
 *
 * Main thread only, except [hide], [unhide], [letThrough] and [crosses].
 */
@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class Overlay(private val service: HandsService) : GeorgeApp.Watcher {
    private val app = service.george
    private val windows = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var ui = Ui(ContextThemeWrapper(service, R.style.George))

    /** What there is to show, the first that applies. Equal ones look the same. */
    private sealed interface Face {
        data object Rest : Face
        data class Line(val words: String, val dot: Dot.Look, val lines: Int = 1, val flows: Boolean = false) : Face
        data object Deaf : Face
        data class Choices(val look: String) : Face
        class Asks(val question: Question) : Face
        class Wants(val guest: Guest) : Face
    }

    private var choosing = false
    private var notice: String? = null
    private var deaf = false
    private var lastAnswer: String? = null
    private var gone = false

    /** Not in pictures. */
    @Volatile
    private var hidden = false
    /** Not in the way of George's own presses. */
    @Volatile
    private var open = false

    // The window

    private val root = object : FrameLayout(service) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                outside(event.eventTime)
                return true
            }
            // George's own presses don't reach his own buttons, whatever else happens.
            if (app.device.isOwnPress(event.eventTime, event.rawX, event.rawY)) return false
            return super.dispatchTouchEvent(event)
        }
    }
    private val params = LayoutParams(0, 0, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, FLAGS, PixelFormat.TRANSLUCENT).apply {
        title = "George"
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }
    private var up = false
    /** Where on the screen it takes touches. */
    @Volatile
    private var bounds = Rect()
    private var shape = shape()
    private var line = line()
    private var shown: Face? = null
    private var leaving = false

    private fun shape() = PillShape(ui).apply {
        resized = ::fit
        arrived = ::arrived
        setOnTouchListener(Finger())
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (shown != Face.Rest) return
                info.className = "android.widget.Button"
                info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(host, action, args)
                tapped()
                return true
            }
        }
    }

    private fun line() = PillLine(ui, { if (app.holding.state == Holding.State.OFF) app.ears.level else app.recorder.level }, ::close)

    /** The X. */
    private fun close() {
        choosing = false
        deaf = false
        notice = null
        app.dismiss()
        changed()
    }

    private fun fit(width: Int, height: Int) {
        params.width = width + 2 * ui.dp(SIDE)
        params.height = ui.dp(ABOVE) + height + ui.dp(BELOW)
        val insets = windows.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
        // It begins in the last of the status bar, where nothing is, so that at rest it stays off what apps have at their top.
        params.y = insets.top - ui.dp(2) - ui.dp(ABOVE)
        if (up) update()
        touchable()
    }

    private fun update() {
        params.flags = if (open) flags or LayoutParams.FLAG_NOT_TOUCHABLE else flags
        if (up) windows.updateViewLayout(root, params)
    }

    private var flags = FLAGS

    /** Only the pill itself takes touches. At rest, a little more: upward, where there's only the status bar. */
    private fun touchable() {
        val middle = params.width / 2
        val (w, h) = shape.goalWidth to shape.goalHeight
        val top = ui.dp(ABOVE)
        val area = if (shown == Face.Rest) Rect(middle - w / 2 - ui.dp(16), 0, middle + w / 2 + ui.dp(16), top + h + ui.dp(4)) else Rect(middle - w / 2, top, middle + w / 2, top + h)
        if (Build.VERSION.SDK_INT >= 33) root.rootSurfaceControl?.setTouchableRegion(Region(area))
        val left = windows.currentWindowMetrics.bounds.width() / 2 - middle
        bounds = if (up) Rect(area).apply { offset(left, params.y) } else Rect()
    }

    private fun put(face: Face?) {
        if (face == null || gone) {
            if (!up || leaving && !app.device.locked && !gone) return
            leaving = true
            app.questionSeen = null
            shown = null
            // It shrinks to what it is at rest, and then it's gone.
            if (app.device.locked || gone || !movingAllowed()) take() else {
                shape.show(View(ui.context), ui.dp(REST_WIDE), true, ui.dp(REST_TALL), REST_TALL, still = false)
                root.animate().alpha(0f).setDuration(220).withEndAction { if (leaving) take() }.start()
            }
            return
        }
        if (leaving || !up) {
            leaving = false
            root.animate().cancel()
            root.alpha = if (hidden) 0f else 1f
        }
        if (face == shown && up) return
        tick?.let(main::removeCallbacks)
        tick = null
        app.questionSeen = null
        val before = shown
        shown = face
        val still = !movingAllowed()
        val screen = windows.currentWindowMetrics.bounds
        val wide = minOf(screen.width() - ui.dp(24), ui.dp(420))
        shape.contentDescription = if (face == Face.Rest) service.getString(R.string.pill_name) else null
        if (!up) {
            root.removeAllViews()
            root.setPadding(0, ui.dp(ABOVE), 0, 0)
            root.clipToPadding = false
            root.layoutDirection = service.resources.configuration.layoutDirection
            (shape.parent as? FrameLayout)?.removeView(shape)
            root.addView(shape, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            params.width = 1
            params.height = 1
            up = runCatching { windows.addView(root, params) }.isSuccess
            if (!up) return
        }
        when (face) {
            Face.Rest -> shape.show(rest(), ui.dp(REST_WIDE), true, ui.dp(REST_TALL), REST_TALL, still)
            is Face.Line, Face.Deaf -> {
                // While he works it only grows, so the shape doesn't jump with each step.
                val working = face is Face.Line && face.dot == Dot.Look.BUSY && before is Face.Line && before.dot == Dot.Look.BUSY
                line.words.minWidth = if (working) line.words.measuredWidth else 0
                if (face is Face.Line) line.say(face.words, face.dot, face.lines, face.flows, calm = working)
                else line.say(service.getString(R.string.mic_lapsed), Dot.Look.DEAF, 3, button = service.getString(R.string.mic_allow), pressed = ::allow)
                if (line.flows) {
                    tick = object : Runnable {
                        override fun run() {
                            if (app.voice.speaking) line.follow(app.voice.progress)
                            main.postDelayed(this, 120)
                        }
                    }.also(main::post)
                }
                shape.show(line, wide, false, ui.dp(200), 22, still)
            }
            else -> {
                val card = when (face) {
                    is Face.Asks -> question(face.question)
                    is Face.Wants -> guest(face.guest)
                    else -> choices()
                }
                card.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18))
                // Only what's in it changed, such as a switch: no show of it.
                card(card, still || before is Face.Choices && face is Face.Choices)
                if (face !is Face.Choices) root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            }
        }
        touchable()
        root.post { if (up) touchable() }
    }

    /** However little room there is, as on a phone on its side, all of it can be reached. */
    private fun card(view: View, still: Boolean) {
        val all = view.parent as? View ?: ScrollView(ui.context).apply {
            isVerticalScrollBarEnabled = false
            defaultFocusHighlightEnabled = false
            addView(view)
        }
        val screen = windows.currentWindowMetrics.bounds
        shape.show(all, minOf(screen.width() - ui.dp(24), ui.dp(420)), true, screen.height() - params.y - ui.dp(ABOVE) - ui.dp(12), 26, still)
    }

    private fun allow() {
        deaf = false
        changed()
        MicActivity.ask(service)
    }

    private fun take() {
        leaving = false
        if (!up) return
        up = false
        tick?.let(main::removeCallbacks)
        tick = null
        bounds = Rect()
        shape.clear()
        windows.removeView(root)
    }

    /** It has come to rest with all of it in sight, so silence may count as a yes from here on. */
    private fun arrived() {
        val face = shown
        val id = (face as? Face.Asks)?.question?.id ?: (face as? Face.Wants)?.guest?.id ?: return
        root.post { if (up && shown === face && !shape.moving) app.questionSeen = id }
    }

    private fun rest() = FrameLayout(ui.context).apply {
        val look = when {
            app.handsFree && !app.recorder.allowed || app.ears.state == Ears.State.BLOCKED -> Dot.Look.DEAF
            app.connection !is Connection.Ready -> Dot.Look.AWAY
            app.ears.state == Ears.State.WAITING -> Dot.Look.HERE
            else -> null
        }
        restLook = look
        if (look != null) addView(Dot(ui.context, 4.5f).apply { this.look = look }, FrameLayout.LayoutParams(ui.dp(6), ui.dp(6), Gravity.CENTER))
    }

    private var restLook: Dot.Look? = null

    // The user's touches

    /** Something outside the pill was touched. */
    private fun outside(at: Long) {
        if (app.device.isOwnGesture(at)) return
        app.assistant.touched(SystemClock.uptimeMillis() - at)
        if (choosing) {
            choosing = false
            main.post(::changed)
        }
    }

    private fun tapped() {
        val face = shown
        when {
            face == Face.Rest && app.handsFree && !app.recorder.allowed -> deaf()
            face == Face.Deaf -> return allow()
            face is Face.Line && face.flows -> openMain()
            face == Face.Rest || face is Face.Line -> choosing = true
        }
        changed()
    }

    /** Hold to talk, tap for choices. An answer moves with the finger. */
    private inner class Finger : View.OnTouchListener {
        private var x0 = 0f
        private var y0 = 0f
        private var last = 0f
        private var down = false
        private var moved = false
        private val slop = ViewConfiguration.get(service).scaledTouchSlop
        private val far = ui.dp(130)
        private val listen = Runnable {
            if (!down || moved) return@Runnable
            choosing = false
            deaf = false
            notice = null
            if (app.holding.start()) root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shown !is Face.Line && shown != Face.Rest && shown != Face.Deaf) return true
                    down = true
                    moved = false
                    x0 = event.rawX
                    y0 = event.rawY
                    last = y0
                    main.postDelayed(listen, 220)
                }
                MotionEvent.ACTION_MOVE -> if (down) {
                    val way = hypot(event.rawX - x0, event.rawY - y0)
                    if (app.holding.state != Holding.State.OFF) {
                        app.holding.leaving(way > far)
                    } else if (moved || way > slop) {
                        if (!moved) main.removeCallbacks(listen)
                        val first = !moved
                        moved = true
                        if (line.flows && shown is Face.Line) {
                            line.drag((last - event.rawY).toInt())
                            app.linger()
                        } else if (first && shown == Face.Rest && event.rawY - y0 > slop / 2) {
                            // What a pull from there means everywhere else.
                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                        }
                    }
                    last = event.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (down) {
                    down = false
                    main.removeCallbacks(listen)
                    val lifted = event.actionMasked == MotionEvent.ACTION_UP
                    if (app.holding.state != Holding.State.OFF) app.holding.stop(lifted) else if (lifted && !moved && event.eventTime - event.downTime < 220) tapped()
                }
            }
            return true
        }
    }

    private fun openMain() = service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    // What to show

    private var wasAwake = false
    private var tick: Runnable? = null

    private fun face(): Face? {
        if (app.device.locked || app.connection == Connection.Unpaired && app.phase == Phase.IDLE) return null
        val hold = app.holding.state
        val question = app.question
        val guest = app.guest
        val here = MainActivity.inFront
        val listening = app.ears.state == Ears.State.LISTENING
        val answer = app.answer
        fun say(id: Int) = service.getString(id)
        return when {
            hold == Holding.State.OFF && question != null -> (shown as? Face.Asks)?.takeIf { it.question === question } ?: Face.Asks(question)
            hold == Holding.State.OFF && guest != null -> (shown as? Face.Wants)?.takeIf { it.guest === guest } ?: Face.Wants(guest)
            // George's own screen has all the rest of it in its place.
            here -> null
            hold == Holding.State.LEAVING -> Face.Line(say(R.string.let_go_cancels), Dot.Look.AWAY)
            hold == Holding.State.ON -> Face.Line(say(R.string.listening), Dot.Look.LISTENING)
            choosing -> Face.Choices("${app.target}|${app.connection}|${app.handsFree}|${app.cannotListen}|${app.showRest}|${app.silent}")
            deaf -> Face.Deaf
            notice != null -> Face.Line(notice.orEmpty(), Dot.Look.AWAY, lines = 2)
            app.phase != Phase.IDLE || app.assistant.gate.working() ->
                Face.Line(app.phaseText.ifEmpty { say(if (app.phase == Phase.WORKING) R.string.working else R.string.thinking) }, Dot.Look.BUSY)
            answer != null -> Face.Line(answer, if (listening && app.ears.talk.isHearing) Dot.Look.LISTENING else Dot.Look.HERE, lines = 2, flows = true)
            listening -> Face.Line(say(R.string.free_listening), Dot.Look.LISTENING)
            app.onStage -> null
            // Without the pill at rest there has to be another way to him.
            app.showRest || !app.handsFree || !app.recorder.allowed -> Face.Rest
            else -> null
        }
    }

    override fun changed() {
        if (gone) return
        if (app.answer != lastAnswer) {
            lastAnswer = app.answer
            if (lastAnswer != null) choosing = false
        }
        if (app.question != null || app.guest != null || MainActivity.inFront) choosing = false
        if (app.recorder.allowed) deaf = false
        keepAwake(app.assistant.gate.working())
        // He heard his name: felt, for whoever isn't looking.
        val awake = app.ears.state == Ears.State.LISTENING
        val woke = awake && !wasAwake
        wasAwake = awake
        val face = face()
        if (face == Face.Rest && shown == Face.Rest) {
            val old = restLook
            val fresh = rest()
            if (old != restLook) shape.show(fresh, ui.dp(REST_WIDE), true, ui.dp(REST_TALL), REST_TALL, still = true)
        }
        put(face)
        if (woke && up) root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    override fun notice(text: String) {
        if (MainActivity.inFront) return
        notice = text
        changed()
        main.postDelayed({
            if (notice == text) {
                notice = null
                changed()
            }
        }, 4_000)
    }

    override fun deaf() {
        if (MainActivity.inFront) return
        deaf = true
        choosing = false
        changed()
        main.removeCallbacks(undeaf)
        main.postDelayed(undeaf, 12_000)
    }

    private val undeaf = Runnable {
        deaf = false
        changed()
    }

    private var awake = false

    /** The screen stays on while he works on it, and not a moment longer. */
    private fun keepAwake(on: Boolean) {
        if (on == awake) return
        awake = on
        flags = if (on) FLAGS or LayoutParams.FLAG_KEEP_SCREEN_ON else FLAGS
        update()
        // Work can also end by itself, when the time it was allowed is up.
        if (on) main.postDelayed(object : Runnable {
            override fun run() {
                if (gone || !awake) return
                if (app.assistant.gate.working()) main.postDelayed(this, 5_000) else changed()
            }
        }, 5_000)
    }

    // The cards

    private fun question(question: Question): View {
        val (view, clock) = ui.question(question) { yes -> app.assistant.confirmations.press(question.id, yes) }
        tick = object : Runnable {
            override fun run() {
                ui.countdown(clock, question, app.questionEnds)
                main.postDelayed(this, 200)
            }
        }.also { it.run() }
        return view
    }

    private fun guest(guest: Guest): View {
        val mac = (app.connection as? Connection.Ready)?.mac?.ifEmpty { null } ?: service.getString(R.string.the_mac)
        val (view, clock) = ui.guest(guest, mac) { choice -> app.assistant.guests.press(guest.id, choice) }
        tick = object : Runnable {
            override fun run() {
                val left = ((app.guestEnds - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0).toInt()
                // It's only worth a word when there isn't much of it.
                val words = if (left <= 15) service.getString(R.string.guest_left, left) else ""
                if (clock.text.toString() != words) {
                    val first = clock.visibility == View.GONE
                    clock.text = words
                    clock.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
                    if (first && view.parent != null && shape.inside === view.parent) card(view, still = false)
                }
                main.postDelayed(this, 200)
            }
        }
        clock.visibility = View.GONE
        tick?.run()
        return view
    }

    private fun forWhom(): View {
        val words = ui.text(service.getString(R.string.work_on), 14, R.color.text2)
        val targets = ui.targets(app.target) { app.target = it }
        // Big letters don't fit beside each other.
        if (service.resources.configuration.run { fontScale > 1.15f || screenWidthDp < 350 }) {
            return ui.column(words, targets.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) } })
        }
        return ui.row(words.apply { layoutParams = ui.rest() }, targets)
    }

    private fun choices(): View {
        fun done(then: () -> Unit) {
            choosing = false
            changed()
            then()
        }
        val connected = app.connection is Connection.Ready
        return ui.column(
            ui.row(
                ui.text(service.getString(R.string.app_name), 17, bold = true).apply { layoutParams = ui.rest() },
                ui.icon(R.drawable.ic_close, service.getString(R.string.close), R.color.text2, pad = 14) { done {} }.apply { layoutParams = ui.square(44).apply { marginEnd = -ui.dp(12) } },
            ).apply { layoutParams = ui.wide(-8) },
            forWhom().apply { layoutParams = ui.wide(8) },
            ui.row(
                ui.text(service.getString(R.string.free_title), 16).apply { layoutParams = ui.rest() },
                ui.switch(service.getString(R.string.free_title), app.handsFree) { on ->
                    app.handsFree = on
                    if (on && !app.recorder.allowed) done { MicActivity.ask(service) }
                },
            ).apply { layoutParams = ui.wide(16) },
            ui.text(service.getString(if (app.cannotListen) R.string.free_cannot else R.string.free_why), 13, R.color.text2).apply { layoutParams = ui.wide(4) },
            ui.row(
                ui.text(service.getString(R.string.aloud_title), 16).apply { layoutParams = ui.rest() },
                ui.switch(service.getString(R.string.aloud_title), !app.silent) { on -> app.silent = !on },
            ).apply { layoutParams = ui.wide(16) },
            // It's the first thing to know about the pill, and nothing on screen gives it away.
            ui.text(service.getString(R.string.hold_hint), 13, R.color.text2).apply { layoutParams = ui.wide(12) },
            ui.text(connectionWords(service, app.connection), 13, R.color.text2).apply {
                layoutParams = ui.wide(12)
                visibility = if (connected) View.GONE else View.VISIBLE
            },
            ui.row(
                ui.button(service.getString(R.string.open_george)) { done(::openMain) }.apply { layoutParams = ui.rest() },
                ui.button(service.getString(R.string.new_chat)) {
                    done {
                        app.chats.begin()
                        app.notice(service.getString(R.string.new_chat_ready))
                    }
                }.apply { layoutParams = ui.rest(10) },
            ).apply { layoutParams = ui.wide(16) },
        )
    }

    /** The screen turned, or day became night. */
    fun rebuild() {
        take()
        shown = null
        ui = Ui(ContextThemeWrapper(service, R.style.George))
        shape = shape()
        line = line()
        changed()
    }

    fun remove() {
        gone = true
        app.questionSeen = null
        main.removeCallbacks(undeaf)
        take()
    }

    // For the command thread

    /** Out of sight for a picture. The X still works: the window is there, only not drawn. */
    fun hide() {
        val done = CountDownLatch(1)
        main.post {
            hidden = true
            if (!up) return@post done.countDown()
            root.animate().cancel()
            root.alpha = 0f
            root.viewTreeObserver.registerFrameCommitCallback { main.post(done::countDown) }
            root.invalidate()
        }
        if (done.await(400, TimeUnit.MILLISECONDS)) SystemClock.sleep(50)
    }

    fun unhide() {
        main.post {
            hidden = false
            if (leaving) take() else root.alpha = 1f
        }
    }

    fun crosses(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val box = bounds
        return !box.isEmpty && (0..40).any { i -> box.contains((x1 + (x2 - x1) * i / 40).toInt(), (y1 + (y2 - y1) * i / 40).toInt()) }
    }

    /** Lets presses through to the app below. A finger still ends the gesture, so it's no harder to stop. */
    fun letThrough(on: Boolean) {
        val done = CountDownLatch(1)
        main.post {
            open = on
            update()
            root.post(done::countDown)
        }
        if (on) {
            done.await(400, TimeUnit.MILLISECONDS)
            // Until the system's own list of windows has caught up.
            SystemClock.sleep(80)
        }
    }

    private companion object {
        const val FLAGS = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_HARDWARE_ACCELERATED or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        /** Around the pill in its window, for its shadow, and above it for the finger. */
        const val SIDE = 18
        const val ABOVE = 24
        const val BELOW = 16
        const val REST_WIDE = 40
        const val REST_TALL = 9
    }
}
