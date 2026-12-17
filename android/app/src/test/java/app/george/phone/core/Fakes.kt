package app.george.phone.core

class FakeNode(
    override val className: String = "android.view.View",
    override val text: String = "",
    override val description: String = "",
    override val hint: String = "",
    override val viewId: String = "",
    override val roleDescription: String = "",
    override val box: Box = Box(0, 0, 1080, 2340),
    override val visible: Boolean = true,
    override val clickable: Boolean = false,
    override val longClickable: Boolean = false,
    override val editable: Boolean = false,
    override val password: Boolean = false,
    override val checkable: Boolean = false,
    override val listed: Boolean = false,
    override val inputType: Int = 0,
    override val drawingOrder: Int = 0,
    override val children: List<FakeNode> = emptyList(),
) : Node {
    override var parent: Node? = null

    init {
        children.forEach { it.parent = this }
    }
}

class FakeWindow(
    override val root: Node?,
    override val packageName: String = "com.example",
    override val appLabel: String = "Example",
    override val type: Window.Type = Window.Type.APP,
    override val box: Box = Box(0, 0, 1080, 2340),
    override val active: Boolean = true,
) : Window

fun button(label: String, box: Box = Box(0, 0, 200, 100), className: String = "android.widget.Button") =
    FakeNode(className = className, text = label, box = box, clickable = true)

class FakeDevice : Device {
    override var ready = true
    override var locked = false
    override val ownPackage = "app.george.phone"
    override val screen = Box(0, 0, 1080, 2340)
    override val slop = 48

    var shown: List<Window> = listOf(FakeWindow(FakeNode()))
    var field: Node? = null
    var enter = Enter.UNKNOWN
    var fieldType = 0
    var installed = listOf(App("com.whatsapp", "WhatsApp"), App("a", "Notes"), App("b", "Notes"))
    val done = ArrayList<String>()
    /** Runs while a gesture is on its way. */
    var during: () -> Unit = {}

    override fun windows() = shown
    override fun focusedField() = field
    override fun enterAction() = enter
    override fun focusedInputType() = fieldType
    override fun picture(maxWidth: Int, maxHeight: Int, pass: Gate.Pass): Picture {
        done += "picture $maxWidth $maxHeight"
        return Picture(byteArrayOf(1, 2, 3), 720, 1560, 1080, 2340)
    }

    override fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long, pass: Gate.Pass): Moved {
        during()
        done += "stroke ${x1.toInt()},${y1.toInt()} ${x2.toInt()},${y2.toInt()} $ms"
        return Moved.DONE
    }

    override fun type(field: Node, text: String, clear: Boolean) = done.add("type $text${if (clear) " clear" else ""}")
    override fun pressEnter(field: Node) = done.add("enter")
    override fun global(key: String) = done.add(key)
    override fun apps() = installed
    override fun open(app: App, pass: Gate.Pass) = done.add("open ${app.packageName}")
    override fun openUrl(url: String, pass: Gate.Pass): String {
        done += "url $url"
        return "Chrome"
    }
}
