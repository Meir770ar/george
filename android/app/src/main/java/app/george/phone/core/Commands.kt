package app.george.phone.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

/** What Enter does in the focused field, as the app declared it to the keyboard. */
enum class Enter { SENDS, SEARCHES, MOVES_ON, UNKNOWN }

class Picture(val jpeg: ByteArray, val width: Int, val height: Int, val screenWidth: Int, val screenHeight: Int)

/** How a gesture ended. */
enum class Moved { DONE, INTERRUPTED, FAILED }

/**
 * The phone's screen and what can be done to it, with no judgement in it: what may be
 * done is decided in [Commands]. Anything that takes time calls `pass.check()` as it goes.
 */
interface Device {
    /** The accessibility service is on. */
    val ready: Boolean
    /** The screen is off, or shows the lock screen. */
    val locked: Boolean
    /** This app's own package. */
    val ownPackage: String
    val screen: Box

    /** Less than this far is a press, not a swipe. */
    val slop: Int

    /** From the top down. Fresh, not from memory. */
    fun windows(): List<Window>
    fun focusedField(): Node?
    fun enterAction(): Enter
    fun focusedInputType(): Int

    /** Throws [Refused] with `secure` if the app forbids it. */
    fun picture(maxWidth: Int, maxHeight: Int, pass: Gate.Pass): Picture
    fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long, pass: Gate.Pass): Moved
    fun type(field: Node, text: String, clear: Boolean): Boolean
    fun pressEnter(field: Node): Boolean
    fun global(key: String): Boolean
    fun apps(): List<App>
    fun open(app: App, pass: Gate.Pass): Boolean
    /** The name of the app that opened it, or null. */
    fun openUrl(url: String, pass: Gate.Pass): String?
}

/**
 * Carries out what the Mac asks for, after checking that it may: whatever the Mac says,
 * the rules here are the phone's own.
 */
class Commands(private val device: Device, private val gate: Gate, private val words: (Say, String) -> String) {

    /** Runs one command and gives its `result`. `pass` was made when the command came in. */
    fun run(message: JSONObject, pass: Gate.Pass): JSONObject {
        val result = JSONObject().put("t", "result").put("id", message.opt("id"))
        gate.started()
        try {
            pass.begin()
            if (!device.ready) throw Refused(Code.NO_ACCESS, Say.NO_ACCESS)
            if (device.locked) throw Refused(Code.LOCKED, Say.LOCKED)
            val answer = when (message.optString("cmd")) {
                "look" -> look(message, pass)
                "tap" -> tap(message, pass, TAP_MS)
                "long_tap" -> tap(message, pass, LONG_MS)
                "swipe" -> swipe(message, pass)
                "text" -> text(message, pass)
                "key" -> key(message, pass)
                "open" -> open(message, pass)
                "apps" -> JSONObject().put("apps", JSONArray(device.apps().map { it.label }.distinct().sorted()))
                else -> throw Refused(Code.FAILED, Say.UNKNOWN_COMMAND)
            }
            for (key in answer.keys()) result.put(key, answer.get(key))
            result.put("ok", true)
        } catch (no: Refused) {
            result.put("ok", false).put("error", no.code.wire).put("say", words(no.say, no.detail))
            if (no.code == Code.NEEDS_YES) result.put("label", no.detail)
        } catch (_: RuntimeException) {
            // The screen changed under it, most likely. What it was isn't logged.
            result.put("ok", false).put("error", Code.FAILED.wire).put("say", words(Say.FAILED, ""))
        } finally {
            gate.ended()
        }
        return result
    }

    private fun look(message: JSONObject, pass: Gate.Pass): JSONObject {
        refusePrivate(device.windows())
        val width = message.optInt("width", 720).coerceIn(120, 4_000)
        val picture = device.picture(width, (width * 2.4).toInt(), pass)
        // A bank may have come to the front while the picture was taken.
        val windows = device.windows()
        refusePrivate(windows)
        if (device.locked) throw Refused(Code.LOCKED, Say.LOCKED)
        pass.check()
        val front = front(windows)
        return JSONObject()
            .put("jpeg", Proof.encode(picture.jpeg))
            .put("w", picture.width).put("h", picture.height)
            .put("screen_w", picture.screenWidth).put("screen_h", picture.screenHeight)
            .put("app", front?.appLabel.orEmpty()).put("package", front?.packageName.orEmpty())
            .put("focused", device.focusedField()?.let { Look.nameNear(it) }.orEmpty())
            .put("keyboard", windows.any { it.type == Window.Type.KEYBOARD })
    }

    private fun tap(message: JSONObject, pass: Gate.Pass, ms: Long): JSONObject {
        val (x, y) = point(message, "x", "y")
        val windows = device.windows()
        refuseOwn(windows, x, y)
        refusePrivate(windows)
        val on = press(windows, x, y, message.optBoolean("approved"))
        pass.check()
        finish(device.stroke(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), ms, pass), pass)
        return on
    }

    /** Checks a press before it's made, and gives the name of what's there. */
    private fun press(windows: List<Window>, x: Int, y: Int, approved: Boolean): JSONObject {
        var risky: String? = null
        var first: Node? = null
        for (window in windows.filter { it.takes(x, y) }) {
            if (window.type == Window.Type.KEYBOARD) {
                risky = keyboardPress(window, x, y, windows)
                break
            }
            val under = window.root?.let { Look.under(it, x, y) }.orEmpty()
            if (first == null || !pressable(first)) first = under.firstOrNull() ?: first
            risky = under.firstNotNullOfOrNull { Look.risk(it, window, device.screen) }
            // A system window may lie over an app without taking the press: then what's below counts.
            if (risky != null || window.type == Window.Type.APP || under.any(::pressable)) break
        }
        allow(risky, approved)
        return JSONObject().put("label", first?.let(Look::nameNear).orEmpty()).put("role", first?.let { Look.kind(it).role }.orEmpty())
    }

    private fun pressable(node: Node) = node.clickable || node.longClickable || node.editable || node.checkable

    /** On the keyboard, the keys in the bottom corners may be Enter; the rest only type. */
    private fun keyboardPress(keyboard: Window, x: Int, y: Int, windows: List<Window>): String? {
        device.focusedField()?.let(::refuseSecret)
        val box = keyboard.box
        val low = y > box.bottom - box.height * 0.4
        val side = x > box.right - box.width * 0.25 || x < box.left + box.width * 0.25
        return if (low && side) enterRisk(windows) else null
    }

    private fun allow(risky: String?, approved: Boolean) {
        val yes = approved && gate.approved()
        if (risky != null && !yes) throw Refused(Code.NEEDS_YES, Say.NEEDS_YES, risky)
        if (yes) gate.spend()
    }

    private fun swipe(message: JSONObject, pass: Gate.Pass): JSONObject {
        val (x1, y1) = point(message, "x1", "y1")
        val (x2, y2) = point(message, "x2", "y2")
        val ms = message.optLong("ms", 300).coerceIn(50, 3_000)
        val windows = device.windows()
        refuseOwn(windows, x1, y1)
        refuseOwn(windows, x2, y2)
        refusePrivate(windows)
        val approved = message.optBoolean("approved")
        if (hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()) < device.slop) {
            // To the app underneath, a swipe that goes nowhere is a press.
            press(windows, x1, y1, approved)
        } else {
            // "Slide to pay".
            val window = windows.firstOrNull { it.takes(x1, y1) }
            val slider = window?.root?.let { Look.under(it, x1, y1) }.orEmpty().firstNotNullOfOrNull { node ->
                val said = Look.texts(node, 4).joinToString(" ")
                said.takeIf { Risk.split(it).any(SLIDES::contains) && Risk.of(Kind.BUTTON, it) }
            }
            allow(slider?.take(120), approved)
        }
        pass.check()
        finish(device.stroke(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms, pass), pass)
        return JSONObject()
    }

    private fun finish(moved: Moved, pass: Gate.Pass) = when (moved) {
        Moved.DONE -> {}
        Moved.INTERRUPTED -> {
            pass.check()
            // Only a real finger takes a gesture over.
            throw Refused(Code.TOUCHED, Say.TOUCHED)
        }
        Moved.FAILED -> throw Refused(Code.FAILED, Say.FAILED)
    }

    private fun text(message: JSONObject, pass: Gate.Pass): JSONObject {
        val windows = device.windows()
        refusePrivate(windows)
        val field = device.focusedField() ?: throw Refused(Code.NO_FIELD, Say.NO_FIELD)
        refuseOwnFront(windows)
        refuseSecret(field)
        pass.check()
        val text = message.optString("text").take(MOST_TEXT)
        if (!device.type(field, text, message.optBoolean("clear"))) throw Refused(Code.FAILED, Say.FAILED)
        return JSONObject()
    }

    private fun refuseSecret(field: Node) {
        val secret = field.password || Private.secretInput(field.inputType) || Private.secretInput(device.focusedInputType()) ||
            Private.asksForSecret(field.hint) || Private.asksForSecret(field.description)
        if (secret) throw Refused(Code.PASSWORD, Say.PASSWORD)
    }

    private fun key(message: JSONObject, pass: Gate.Pass): JSONObject {
        when (val key = message.optString("key")) {
            "back", "home", "recents", "notifications" -> if (!device.global(key)) throw Refused(Code.FAILED, Say.FAILED)
            "enter" -> {
                val windows = device.windows()
                refusePrivate(windows)
                val field = device.focusedField() ?: throw Refused(Code.NO_FIELD, Say.NO_FIELD)
                refuseOwnFront(windows)
                allow(enterRisk(windows), message.optBoolean("approved"))
                pass.check()
                if (!device.pressEnter(field)) throw Refused(Code.FAILED, Say.FAILED)
            }
            else -> throw Refused(Code.FAILED, Say.UNKNOWN_COMMAND)
        }
        return JSONObject()
    }

    /** What Enter would set off, if it's something to ask about. */
    private fun enterRisk(windows: List<Window>): String? = when (device.enterAction()) {
        Enter.SENDS -> windows.firstNotNullOfOrNull { w -> w.takeIf { it.type == Window.Type.APP }?.let(Look::riskyButton) } ?: "Enter"
        Enter.SEARCHES, Enter.MOVES_ON -> null
        // It doesn't say. If the page has a button that sends, Enter may well press it.
        Enter.UNKNOWN -> windows.firstOrNull { it.type == Window.Type.APP && it.active }?.let(Look::riskyButton)
            ?: windows.firstOrNull { it.type == Window.Type.APP }?.let(Look::riskyButton)
    }

    private fun open(message: JSONObject, pass: Gate.Pass): JSONObject {
        val url = message.optString("url")
        if (url.isNotEmpty()) {
            if (!linkAllowed(url)) throw Refused(Code.FAILED, Say.BAD_LINK)
            val app = device.openUrl(url.trim(), pass) ?: throw Refused(Code.NOT_FOUND, Say.BAD_LINK)
            return JSONObject().put("app", app)
        }
        val name = message.optString("name")
        when (val found = Names.find(name, device.apps())) {
            is Names.One -> {
                pass.check()
                if (!device.open(found.app, pass)) throw Refused(Code.FAILED, Say.FAILED)
                return JSONObject().put("app", found.app.label)
            }
            is Names.Many -> throw Refused(Code.NOT_FOUND, Say.MANY_APPS, found.apps.take(6).joinToString(", ") { it.label })
            Names.Nobody -> throw Refused(Code.NOT_FOUND, Say.NO_APP, name.take(60))
        }
    }

    private fun point(message: JSONObject, kx: String, ky: String): Pair<Int, Int> {
        val x = message.optDouble(kx)
        val y = message.optDouble(ky)
        if (x.isNaN() || y.isNaN() || !device.screen.has(x.toInt(), y.toInt())) throw Refused(Code.FAILED, Say.OUTSIDE)
        return x.toInt() to y.toInt()
    }

    private fun front(windows: List<Window>) =
        windows.firstOrNull { it.type == Window.Type.APP && it.active } ?: windows.firstOrNull { it.type == Window.Type.APP }

    /** Any of them in sight is enough, also beside another app or under the notifications. */
    private fun refusePrivate(windows: List<Window>) {
        if (windows.any { it.type != Window.Type.KEYBOARD && Private.app(it.packageName, if (it.type == Window.Type.APP) it.appLabel else "") }) {
            throw Refused(Code.PRIVATE, Say.PRIVATE)
        }
    }

    /** George doesn't press its own buttons: it could ask itself for more, or answer its own questions. */
    private fun refuseOwn(windows: List<Window>, x: Int, y: Int) {
        val there = windows.filter { it.takes(x, y) }
        val own = { window: Window? -> window?.packageName == device.ownPackage }
        if (own(there.firstOrNull()) || own(there.firstOrNull { it.type == Window.Type.APP })) throw Refused(Code.PRIVATE, Say.OWN_SCREEN)
    }

    private fun refuseOwnFront(windows: List<Window>) {
        if (front(windows)?.packageName == device.ownPackage) throw Refused(Code.PRIVATE, Say.OWN_SCREEN)
    }

    companion object {
        const val TAP_MS = 60L
        const val LONG_MS = 700L
        const val MOST_TEXT = 20_000
        private val SLIDES = setOf("slide", "swipe", "drag", "החלק", "החליקי", "להחליק", "גרור", "החלקה")
        private val SCHEMES = setOf("http", "https", "tel", "mailto", "sms", "smsto", "geo")

        /** Pages and drafts. Links that make an app do something by themselves are not for the Mac to open. */
        fun linkAllowed(url: String): Boolean {
            val scheme = url.trim().substringBefore(':', "").lowercase()
            return scheme in SCHEMES && url.none { it.isISOControl() }
        }
    }
}
