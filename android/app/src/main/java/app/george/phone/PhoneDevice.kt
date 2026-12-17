package app.george.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import app.george.phone.core.App
import app.george.phone.core.Box
import app.george.phone.core.Code
import app.george.phone.core.Device
import app.george.phone.core.Enter
import app.george.phone.core.Gate
import app.george.phone.core.Moved
import app.george.phone.core.Node
import app.george.phone.core.Picture
import app.george.phone.core.Refused
import app.george.phone.core.Say
import app.george.phone.core.Window
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The screen through the accessibility service. Called on the command thread only, except where it says. */
class PhoneDevice(private val context: Context) : Device {
    @Volatile
    var service: HandsService? = null

    /** When George's own gesture is on the screen, by uptimeMillis: those presses aren't the user's. */
    @Volatile
    private var gestureFrom = Long.MAX_VALUE
    @Volatile
    private var gestureUntil = 0L

    @Volatile
    private var line = FloatArray(4)

    fun isOwnGesture(eventTime: Long) = eventTime in gestureFrom..gestureUntil

    /** A press that's on the line of the gesture being made. A real finger elsewhere, such as on Stop, isn't. */
    fun isOwnPress(eventTime: Long, x: Float, y: Float): Boolean {
        if (!isOwnGesture(eventTime)) return false
        val (x1, y1, x2, y2) = line.toList()
        val long = (x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1)
        val along = if (long == 0f) 0f else (((x - x1) * (x2 - x1) + (y - y1) * (y2 - y1)) / long).coerceIn(0f, 1f)
        return hypot(x - (x1 + along * (x2 - x1)), y - (y1 + along * (y2 - y1))) < 2f
    }

    private val main = Handler(Looper.getMainLooper())

    private fun hands(): HandsService = service ?: throw Refused(Code.NO_ACCESS, Say.NO_ACCESS)

    override val ready get() = service != null
    override val locked: Boolean
        get() = !context.getSystemService(PowerManager::class.java).isInteractive || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    override val ownPackage: String get() = context.packageName
    override val slop by lazy { ViewConfiguration.get(context).scaledTouchSlop * 2 }
    override val screen: Box
        get() {
            val bounds = (service ?: context).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return Box(0, 0, bounds.width(), bounds.height())
        }

    // What's on it

    private class SeenNode(private val info: AccessibilityNodeInfo, private val above: SeenNode?) : Node {
        override val className get() = info.className?.toString().orEmpty()
        override val text get() = if (info.isShowingHintText || info.isPassword) "" else info.text?.toString().orEmpty()
        override val description get() = info.contentDescription?.toString().orEmpty()
        override val hint get() = info.hintText?.toString()?.ifBlank { null } ?: info.labeledBy?.text?.toString().orEmpty()
        override val viewId get() = info.viewIdResourceName.orEmpty()
        override val roleDescription get() = info.extras.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
        override val box by lazy { Rect().also(info::getBoundsInScreen).let { Box(it.left, it.top, it.right, it.bottom) } }
        override val visible get() = info.isVisibleToUser
        override val clickable get() = info.isClickable
        override val longClickable get() = info.isLongClickable
        override val editable get() = info.isEditable
        override val password get() = info.isPassword
        override val checkable get() = info.isCheckable
        override val listed get() = info.collectionItemInfo != null
        override val inputType get() = info.inputType
        override val drawingOrder get() = info.drawingOrder
        override val parent: Node? get() = above ?: info.parent?.let { SeenNode(it, null) }
        override val children: List<Node> by lazy { (0 until info.childCount).mapNotNull { i -> info.getChild(i)?.let { SeenNode(it, this) } } }

        fun raw() = info
    }

    private inner class SeenWindow(private val info: AccessibilityWindowInfo, hands: HandsService) : Window {
        override val type = when (info.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> Window.Type.APP
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> Window.Type.KEYBOARD
            else -> Window.Type.SYSTEM
        }
        private val top = info.root
        override val root: Node? = top?.let { SeenNode(it, null) }
        override val packageName = top?.packageName?.toString() ?: hands.owners[info.id].orEmpty()
        override val appLabel by lazy { label(packageName) ?: info.title?.toString().orEmpty() }
        override val box = Rect().also(info::getBoundsInScreen).let { Box(it.left, it.top, it.right, it.bottom) }
        override val active get() = info.isActive
        private val region = if (Build.VERSION.SDK_INT >= 33) Region().also(info::getRegionInScreen) else null

        override fun takes(x: Int, y: Int) = region?.contains(x, y) ?: box.has(x, y)
    }

    private fun label(packageName: String): String? = try {
        val packages = context.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        null
    }

    override fun windows(): List<Window> {
        val hands = hands()
        val until = SystemClock.uptimeMillis() + 800
        while (true) {
            if (Build.VERSION.SDK_INT >= 33) hands.clearCache()
            // Already from the top down.
            val seen = hands.windows
                .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || it.root?.packageName != context.packageName }
                .map { SeenWindow(it, hands) }
            val front = seen.filter { it.type == Window.Type.APP && (it.active || seen.none { w -> w.active }) }
            // Between two apps there may be nothing to see for a moment. If it stays unknown
            // whose screen it is, it could be a bank's: nothing is done there.
            if (seen.isNotEmpty() && front.none { it.packageName.isEmpty() }) return seen
            if (SystemClock.uptimeMillis() > until) throw Refused(Code.FAILED, Say.FAILED)
            SystemClock.sleep(80)
        }
    }

    override fun focusedField(): Node? =
        hands().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { SeenNode(it, null) }

    private fun editor(): EditorInfo? =
        if (Build.VERSION.SDK_INT >= 33) service?.inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo else null

    override fun focusedInputType() = editor()?.inputType ?: 0

    override fun enterAction(): Enter {
        val editor = editor() ?: return Enter.UNKNOWN
        return when (editor.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> Enter.SENDS
            EditorInfo.IME_ACTION_SEARCH -> Enter.SEARCHES
            EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS -> Enter.MOVES_ON
            // A browser's address bar, above a page that may have any button on it.
            EditorInfo.IME_ACTION_GO -> if (focusedField()?.viewId.orEmpty().substringAfterLast('/') in ADDRESS_BARS) Enter.MOVES_ON else Enter.UNKNOWN
            else -> Enter.UNKNOWN
        }
    }

    // Pictures

    private var lastPicture = 0L

    override fun picture(maxWidth: Int, maxHeight: Int, pass: Gate.Pass): Picture {
        val hands = hands()
        val overlay = hands.overlay
        val shot = try {
            overlay?.hide()
            take(hands, pass)
        } finally {
            overlay?.unhide()
        }
        try {
            if (allBlack(shot) && forbidden(hands)) throw Refused(Code.SECURE, Say.SECURE)
            val scale = min(1f, min(maxWidth / shot.width.toFloat(), maxHeight / shot.height.toFloat()))
            val w = max(1, (shot.width * scale).toInt())
            val h = max(1, (shot.height * scale).toInt())
            val small = if (scale < 1f) Bitmap.createScaledBitmap(shot, w, h, true) else shot
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 78, out)
            if (small !== shot) small.recycle()
            return Picture(out.toByteArray(), w, h, shot.width, shot.height)
        } finally {
            shot.recycle()
        }
    }

    /** Android allows about three pictures a second, and turns the rest down: wait for the next turn. */
    private fun take(hands: HandsService, pass: Gate.Pass): Bitmap {
        repeat(6) {
            val since = SystemClock.uptimeMillis() - lastPicture
            if (since < PICTURE_GAP) rest(PICTURE_GAP - since, pass)
            lastPicture = SystemClock.uptimeMillis()
            var error = 0
            val shot = AtomicReference<Bitmap>()
            val done = CountDownLatch(1)
            hands.takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    result.hardwareBuffer.use { buffer ->
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        shot.set(hardware?.copy(Bitmap.Config.ARGB_8888, false))
                        hardware?.recycle()
                    }
                    done.countDown()
                }

                override fun onFailure(code: Int) {
                    error = code
                    done.countDown()
                }
            })
            await(done, 4_000, pass)
            shot.get()?.let { return it }
            if (error != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && error != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR) {
                throw Refused(Code.FAILED, Say.FAILED)
            }
        }
        throw Refused(Code.FAILED, Say.FAILED)
    }

    /** What an app forbids to be seen comes out black. The bars around it may still be there. */
    private fun allBlack(shot: Bitmap): Boolean {
        for (row in 2..21) for (column in 1..22) {
            val pixel = shot.getPixel(shot.width * column / 24, shot.height * row / 24)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 6) return false
        }
        return true
    }

    private fun forbidden(hands: HandsService): Boolean {
        // Before Android 14 there's no asking: a black screen with things on it is taken for one.
        val window = hands.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive } ?: return false
        if (Build.VERSION.SDK_INT < 34) return (window.root?.childCount ?: 0) > 0
        var answer = 0
        val done = CountDownLatch(1)
        hands.takeScreenshotOfWindow(window.id, { it.run() }, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                result.hardwareBuffer.close()
                done.countDown()
            }

            override fun onFailure(code: Int) {
                answer = code
                done.countDown()
            }
        })
        done.await(2, TimeUnit.SECONDS)
        return answer == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
    }

    // Presses

    override fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long, pass: Gate.Pass): Moved {
        val hands = hands()
        val path = Path().apply {
            moveTo(x1, y1)
            if (x1 != x2 || y1 != y2) lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val overlay = hands.overlay
        val aside = overlay?.crosses(x1, y1, x2, y2) == true
        if (aside) overlay?.letThrough(true)
        val done = CountDownLatch(1)
        var moved = Moved.FAILED
        try {
            pass.check()
            line = floatArrayOf(x1, y1, x2, y2)
            gestureUntil = Long.MAX_VALUE
            gestureFrom = SystemClock.uptimeMillis()
            val taken = hands.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) {
                    moved = Moved.DONE
                    done.countDown()
                }

                override fun onCancelled(description: GestureDescription?) {
                    moved = Moved.INTERRUPTED
                    done.countDown()
                }
            }, main)
            if (!taken) return Moved.FAILED
            // A finger on the screen, also one on the Stop button, ends the gesture by itself.
            done.await(ms + 2_000, TimeUnit.MILLISECONDS)
            if (moved == Moved.INTERRUPTED) context.george.assistant.touched()
            return moved
        } finally {
            gestureUntil = SystemClock.uptimeMillis()
            if (aside) overlay?.letThrough(false)
        }
    }

    // Typing

    override fun type(field: Node, text: String, clear: Boolean): Boolean {
        val info = (field as SeenNode).raw()
        info.refresh()
        fun written() = if (info.isShowingHintText || info.text?.toString() == info.hintText?.toString()) "" else info.text?.toString().orEmpty()
        val before = written()
        val whole = if (clear) text else before + text
        val set = info.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, whole) },
        )
        if (set) {
            val end = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, whole.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, whole.length)
            }
            info.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, end)
            // Some apps say yes and do nothing.
            repeat(5) {
                SystemClock.sleep(60)
                info.refresh()
                if (written() != before || whole == before) return true
            }
        }
        if (clear && before.isNotEmpty()) {
            // What can't be set can't be emptied that way either: select it all, and type over it.
            val all = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, before.length)
            }
            if (!info.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, all)) return false
        }
        return asKeyboard(text) || paste(info, text)
    }

    /** The way a keyboard does it, from Android 13. */
    private fun asKeyboard(text: String): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val input = service?.inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection ?: return false
        input.commitText(text, 1, null)
        return true
    }

    private fun paste(info: AccessibilityNodeInfo, text: String): Boolean {
        if (info.actionList.none { it.id == AccessibilityNodeInfo.ACTION_PASTE }) return false
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", text))
        val pasted = info.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        SystemClock.sleep(150)
        clipboard.clearPrimaryClip()
        return pasted
    }

    override fun pressEnter(field: Node): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            val input = service?.inputMethod?.takeIf { it.currentInputStarted }
            val connection = input?.currentInputConnection
            if (connection != null) {
                val options = input.currentInputEditorInfo?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                val newLine = options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
                if (!newLine && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    connection.performEditorAction(action)
                } else {
                    val now = SystemClock.uptimeMillis()
                    for (way in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        connection.sendKeyEvent(
                            KeyEvent(now, SystemClock.uptimeMillis(), way, KeyEvent.KEYCODE_ENTER, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE),
                        )
                    }
                }
                return true
            }
        }
        return (field as SeenNode).raw().performAction(AccessibilityAction.ACTION_IME_ENTER.id)
    }

    override fun global(key: String): Boolean {
        val action = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return hands().performGlobalAction(action)
    }

    // Apps

    private var known: Pair<Set<String>, List<App>> = emptySet<String>() to emptyList()

    override fun apps(): List<App> {
        val packages = context.packageManager
        val found = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
        val mark = found.map { it.activityInfo.packageName }.toSet() + Locale.getDefault().language
        if (known.first == mark) return known.second
        val apps = found.map { entry ->
            val info = entry.activityInfo
            val label = entry.loadLabel(packages).toString()
            val id = if (info.labelRes != 0) info.labelRes else info.applicationInfo.labelRes
            App(info.packageName, label, labels(info.packageName, id).filter { it != label })
        }
        known = mark to apps
        return apps
    }

    /** Its name in Hebrew and in English, whatever language the phone is in. */
    private fun labels(packageName: String, id: Int): List<String> {
        if (id == 0) return emptyList()
        return listOf("he", "en").mapNotNull { language ->
            try {
                val setup = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
                context.createPackageContext(packageName, 0).createConfigurationContext(setup).getString(id)
            } catch (_: Exception) {
                null
            }
        }.distinct()
    }

    override fun open(app: App, pass: Gate.Pass): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return false
        if (!launch(intent)) return false
        waitFor(pass) { it == app.packageName }
        return true
    }

    override fun openUrl(url: String, pass: Gate.Pass): String? {
        val before = front()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE)
        if (!launch(intent)) return null
        waitFor(pass) { it != before }
        return front()?.let(::label).orEmpty()
    }

    private fun launch(intent: Intent): Boolean = try {
        hands().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun front() = hands().rootInActiveWindow?.packageName?.toString()

    private fun waitFor(pass: Gate.Pass, there: (String) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 2_500
        while (SystemClock.uptimeMillis() < until) {
            if (front()?.let(there) == true) return rest(250, pass)
            rest(80, pass)
        }
    }

    /** Waits, unless there's a reason to stop. */
    private fun rest(ms: Long, pass: Gate.Pass) {
        val until = SystemClock.uptimeMillis() + ms
        while (true) {
            pass.check()
            val left = until - SystemClock.uptimeMillis()
            if (left <= 0) return
            SystemClock.sleep(min(left, 40))
        }
    }

    private fun await(done: CountDownLatch, ms: Long, pass: Gate.Pass) {
        val until = SystemClock.uptimeMillis() + ms
        while (!done.await(40, TimeUnit.MILLISECONDS)) {
            pass.check()
            if (SystemClock.uptimeMillis() > until) return
        }
    }

    private companion object {
        const val PICTURE_GAP = 350L
        val ADDRESS_BARS = setOf("url_bar", "location_bar_edit_text", "mozac_browser_toolbar_edit_url_view", "url_field", "search_box_text")
    }
}
