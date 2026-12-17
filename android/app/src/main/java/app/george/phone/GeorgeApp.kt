package app.george.phone

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import app.george.phone.core.Assistant
import app.george.phone.core.Chats
import app.george.phone.core.Connection
import app.george.phone.core.Confirmations
import app.george.phone.core.Face
import app.george.phone.core.Gate
import app.george.phone.core.Guest
import app.george.phone.core.Guests
import app.george.phone.core.HostPolicy
import app.george.phone.core.Invitation
import app.george.phone.core.Paired
import app.george.phone.core.Phase
import app.george.phone.core.Question
import app.george.phone.core.Say
import app.george.phone.core.Target
import app.george.phone.core.Trouble
import app.george.phone.core.Updates
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

val Context.george: GeorgeApp get() = applicationContext as GeorgeApp

/**
 * Holds the one [Assistant] and what there is to show. Everything shown is read and
 * changed on the main thread.
 */
/** How long a step's words stay up while he thinks after it. */
private const val STEP_STAYS_MS = 2_500L

class GeorgeApp : Application() {
    interface Watcher {
        fun changed()
        /** Something to tell the user for a moment. */
        fun notice(text: String) {}
        /** He was held or called, and may not hear. */
        fun deaf() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val watchers = CopyOnWriteArraySet<Watcher>()

    lateinit var assistant: Assistant
        private set
    lateinit var device: PhoneDevice
        private set
    lateinit var voice: Voice
        private set
    lateinit var recorder: Recorder
        private set
    lateinit var ears: Ears
        private set
    val holding by lazy { Holding(this) }

    val routes by lazy { Routes(this) }
    val policy = HostPolicy(loopback = BuildConfig.LOOPBACK)

    var connection: Connection = Connection.Unpaired
        private set
    @Volatile
    var phase = Phase.IDLE
        private set
    var phaseText = ""
        private set
    /** When the last step was told of. */
    private var stepAt = 0L
    var answer: String? = null
        private set
    @Volatile
    var question: Question? = null
        private set
    /** When the question runs out, by elapsedRealtime. */
    var questionEnds = 0L
        private set
    /** What somebody at the computer wants done here, while it waits to be allowed. */
    var guest: Guest? = null
        private set
    var guestEnds = 0L
        private set

    val chats = Chats(
        send = { assistant.client.send(it) },
        later = { ms, then -> main.postDelayed(then, ms) },
        watched = { MainActivity.inFront },
        changed = ::changed,
    )

    /** Main thread only. */
    val updates by lazy { Updates(BuildConfig.VERSION_CODE, Update.memory(this)) }

    /** Getting to know a computer. It goes on while the screen turns, or while it's not looked at. */
    sealed interface Meeting {
        data object None : Meeting
        data object Trying : Meeting
        data object Met : Meeting
        /** What was wrong, and what the phone knew about its own networks just then. */
        data class Missed(val why: Trouble, val vpn: Boolean, val lan: Boolean) : Meeting
    }

    var meeting: Meeting = Meeting.None
        private set
    private var meetings = 0

    fun meet(invitation: Invitation) {
        val mine = ++meetings
        update { meeting = Meeting.Trying }
        val name = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL
        assistant.client.start()
        assistant.client.pair(invitation, name) { result ->
            val how = when (result) {
                Paired.Yes -> Meeting.Met
                is Paired.No -> Meeting.Missed(result.trouble, routes.vpnIsOn(), routes.lanIsOn())
            }
            main.post {
                if (mine != meetings) return@post
                meeting = how
                if (how == Meeting.Met) {
                    if (!welcomed) newcomer = true
                    LinkService.start(this)
                }
                changed()
            }
        }
    }

    fun forgetMeeting() {
        if (meeting == Meeting.Trying) assistant.client.cancelPairing()
        meetings++
        meeting = Meeting.None
    }

    /** Whether there's a computer to talk to. */
    fun paired() = KeyStorePairing(this).load() != null

    /** The first steps and the settings fill the screen: at rest, the pill stays out of the way. */
    var onStage = false
        set(value) {
            if (field == value) return
            field = value
            changed()
        }

    /** When he was sent to the accessibility page, by elapsedRealtime, to be fetched back from there. */
    var awaitingHands = 0L

    /** Met the computer in these first steps, and hasn't been told yet how to call him. */
    var newcomer: Boolean
        get() = prefs.getBoolean("newcomer", false)
        set(value) = prefs.edit().putBoolean("newcomer", value).apply()

    /** The user has been through the first steps. */
    var welcomed: Boolean
        get() = prefs.getBoolean("welcomed", false)
        set(value) = prefs.edit().putBoolean("welcomed", value).apply()

    private val prefs by lazy { getSharedPreferences("choices", MODE_PRIVATE) }

    var target: Target
        get() = if (prefs.getString("target", null) == Target.MAC.wire) Target.MAC else Target.PHONE
        set(value) {
            prefs.edit().putString("target", value.wire).apply()
            changed()
        }
    /** The pill at rest. Only who calls him by name can do without it: nothing else leads to him over other apps. */
    var showRest: Boolean
        get() = prefs.getBoolean("rest", true)
        set(value) {
            prefs.edit().putBoolean("rest", value).apply()
            changed()
        }

    /** Listening with no button held. Off until the user turns it on. */
    /** He answers in writing only. */
    var silent: Boolean
        get() = prefs.getBoolean("silent", false)
        set(value) {
            prefs.edit().putBoolean("silent", value).apply()
            if (value) voice.stop()
            changed()
        }

    var handsFree: Boolean
        get() = prefs.getBoolean("free", false)
        set(value) {
            prefs.edit().putBoolean("free", value).apply()
            if (value) cannotListen = false
            LinkService.refresh(this)
            changed()
        }

    /** The computer said that it has nothing to listen with. */
    var cannotListen = false

    private val words = Lang.Words { baseContext }

    /** George's own words in the language chosen, also when it's chosen while this is running. */
    override fun getResources(): android.content.res.Resources = words.resources(super.getResources())

    /** The language was changed: what's up over other apps and in the notification is said again. */
    fun languageChanged() {
        changed()
        overlayRebuild?.invoke()
    }

    /** Set by the pill over other apps, so it can be made again in another language. */
    @Volatile
    var overlayRebuild: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        Lang.settle(this)
        device = PhoneDevice(this)
        voice = Voice(this) {
            if (!voice.speaking) main.post(::linger)
            changed()
        }
        recorder = Recorder(this, ::changed)
        val loop = Executors.newSingleThreadScheduledExecutor { Thread(it, "george-link") }
        assistant = Assistant(
            gate = Gate(SystemClock::elapsedRealtime),
            store = pairing,
            policy = policy,
            loop = loop,
            worker = Executors.newSingleThreadExecutor { Thread(it, "george-hands") },
            device = device,
            questions = questions,
            guestScreen = guests,
            face = face,
            words = ::words,
            finder = LanFinder(this),
            sockets = { routes.waysTo(it) },
        )
        ears = Ears(this)
        assistant.made = ears.talk::made
        watch(ears)
        // One that was told of and is installed by now leaves nothing behind.
        if (updates.release == null) Update.note(this, updates)
    }

    fun watch(watcher: Watcher) {
        watchers.add(watcher)
        watcher.changed()
    }

    fun unwatch(watcher: Watcher) {
        watchers.remove(watcher)
    }

    fun changed() {
        main.post { watchers.forEach { it.changed() } }
    }

    fun notice(text: String) {
        main.post { watchers.forEach { it.notice(text) } }
    }

    /** Something to read, and not only to glance at. It isn't said aloud. */
    fun explain(text: String) {
        if (MainActivity.inFront) notice(text) else update {
            answer = text
            answeredAt = SystemClock.elapsedRealtime()
            linger()
        }
    }

    private fun update(what: () -> Unit) {
        main.post {
            what()
            watchers.forEach { it.changed() }
        }
    }

    /** Main thread, as all that has to do with the chats. */
    fun say(text: String): Boolean = asked(assistant.say(text, target, chats.tag(MainActivity.inFront)), text)

    fun say(wav: ByteArray): Boolean = asked(assistant.audio(wav, target, chats.tag(MainActivity.inFront)), "")

    private fun asked(request: String?, text: String): Boolean {
        if (request == null) {
            notice(getString(R.string.no_mac))
            return false
        }
        voice.stop()
        answer = null
        chats.asked(request, text)
        return true
    }

    private var answeredAt = 0L
    private var dismissedAt = 0L
    private val fade = Runnable { if (!voice.speaking) update { answer = null } }

    /** A finished answer stays a few seconds, and one that wasn't read out long enough to be read. */
    fun linger() {
        main.removeCallbacks(fade)
        val words = answer ?: return
        if (voice.speaking) return
        val read = answeredAt + 2_500 + words.length * 55L - SystemClock.elapsedRealtime()
        main.postDelayed(fade, if (MainActivity.inFront) 0 else read.coerceIn(LINGER_MS, 45_000))
    }

    /** The X: the work, the voice and the conversation are over, and whatever was still being said. */
    fun dismiss() {
        dismissedAt = SystemClock.elapsedRealtime()
        ears.dismiss()
        holding.stop(false)
        val working = phase != Phase.IDLE || assistant.gate.working() || chats.waits
        voice.stop()
        answer = null
        if (working) {
            assistant.stop()
            phase = Phase.IDLE
            phaseText = ""
        }
        changed()
    }

    /** He was held or called, but the microphone isn't his to use, perhaps not any more. */
    fun deaf() {
        main.post { watchers.forEach { it.deaf() } }
    }

    private val face = object : Face {
        override fun connection(state: Connection) = update {
            val was = connection is Connection.Ready
            connection = state
            if (state == Connection.Unpaired) {
                chats.forget()
                answer = null
            } else if (was != state is Connection.Ready) {
                chats.connected(state is Connection.Ready)
            }
        }

        override fun heard(request: String, text: String) = update { chats.heard(request, text) }

        override fun chats(message: JSONObject) = update { chats.come(message) }

        override fun newest(message: JSONObject) = update {
            updates.come(message)
            Update.note(this@GeorgeApp, updates)
        }

        override fun phase(phase: Phase, text: String) = update {
            this@GeorgeApp.phase = phase
            // Between two steps he thinks for a moment. The step before stays up meanwhile,
            // or the words would flash back and forth several times a second.
            val now = SystemClock.elapsedRealtime()
            if (text.isNotEmpty()) {
                phaseText = text
                stepAt = now
            } else if (phase != Phase.THINKING || now - stepAt > STEP_STAYS_MS) {
                phaseText = ""
            }
            if (phase == Phase.IDLE) phaseText = ""
        }

        override fun answer(request: String, text: String, wav: ByteArray?) {
            val came = SystemClock.elapsedRealtime()
            update {
                chats.answered(request, text)
                // Closed while it was on its way from there to here.
                if (text.isBlank() && wav == null || dismissedAt >= came) return@update
                answer = text
                answeredAt = came
                if (!silent) voice.say(text, wav)
            }
        }

        override fun quiet() {
            voice.stop()
            recorder.cancel()
            update {
                answer = null
                holding.stop(false)
                chats.stopped()
            }
        }
    }

    private val questions = object : Confirmations.Screen {
        override fun show(question: Question) = update {
            this@GeorgeApp.question = question
            questionEnds = SystemClock.elapsedRealtime() + question.ms
        }

        override fun hide(id: String) = update { if (question?.id == id) question = null }

        override fun inSight(id: String) = questionSeen == id && !device.locked
    }

    private val guests = object : Guests.Screen {
        override fun ask(guest: Guest) = update {
            this@GeorgeApp.guest = guest
            guestEnds = SystemClock.elapsedRealtime() + 60_000
        }

        override fun knock(guest: Guest) = Knock.show(this@GeorgeApp, guest)

        override fun hide(id: String) {
            Knock.hide(this@GeorgeApp)
            update { if (guest?.id == id) guest = null }
        }

        override fun inSight(id: String) = questionSeen == id && !device.locked
    }

    private val pairing by lazy { KeyStorePairing(this) }

    /** What's begun at the computer goes on here without asking. */
    var always: Boolean
        get() = pairing.always
        set(value) {
            pairing.always = value
            changed()
        }

    /** The question that's drawn in front of the user, as told by whoever drew it. */
    @Volatile
    var questionSeen: String? = null

    private fun words(say: Say, detail: String): String {
        val id = when (say) {
            Say.LOCKED -> R.string.say_locked
            Say.SECURE -> R.string.say_secure
            Say.PRIVATE -> R.string.say_private
            Say.OWN_SCREEN -> R.string.say_own_screen
            Say.PASSWORD -> R.string.say_password
            Say.NEEDS_YES -> return getString(R.string.say_needs_yes, detail)
            Say.TOUCHED -> R.string.say_touched
            Say.STOPPED -> R.string.say_stopped
            Say.NOT_ASKED -> R.string.say_not_asked
            Say.NO_FIELD -> R.string.say_no_field
            Say.NO_APP -> return getString(R.string.say_no_app, detail)
            Say.MANY_APPS -> return getString(R.string.say_many_apps, detail)
            Say.BAD_LINK -> R.string.say_bad_link
            Say.NO_ACCESS -> R.string.say_no_access
            Say.OUTSIDE -> R.string.say_outside
            Say.UNKNOWN_COMMAND -> R.string.say_unknown_command
            Say.FAILED -> R.string.say_failed
            Say.GUEST_REFUSED -> R.string.say_guest_refused
            Say.BUSY -> R.string.say_busy
        }
        return getString(id)
    }

    private companion object {
        const val LINGER_MS = 5_000L
    }
}
