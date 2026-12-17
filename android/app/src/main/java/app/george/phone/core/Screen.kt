package app.george.phone.core

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun has(x: Int, y: Int) = x in left until right && y in top until bottom
}

/** One thing on screen, as accessibility describes it. */
interface Node {
    val className: String
    val text: String
    val description: String
    val hint: String
    val viewId: String
    /** What the app itself calls this sort of thing, such as "Tab". */
    val roleDescription: String
    val box: Box
    val visible: Boolean
    val clickable: Boolean
    val longClickable: Boolean
    val editable: Boolean
    val password: Boolean
    val checkable: Boolean
    /** It's a row or a cell of a list. */
    val listed: Boolean
    val inputType: Int
    val drawingOrder: Int
    val parent: Node?
    val children: List<Node>
}

/** A window, with what's in it. The app's own floating ones are left out. */
interface Window {
    enum class Type { APP, KEYBOARD, SYSTEM }

    val type: Type
    val packageName: String
    /** The name of the app it belongs to. */
    val appLabel: String
    val box: Box
    val active: Boolean
    val root: Node?
    /** Whether a press there goes to this window. */
    fun takes(x: Int, y: Int): Boolean = box.has(x, y)
}

/** Finding and naming what's under a point. */
object Look {
    /** Deep enough for any real screen, and an end to a made-up one. */
    private const val DEEPEST = 80
    private const val MOST_NODES = 4_000

    fun kind(node: Node): Kind {
        val name = node.className.substringAfterLast('.').substringAfterLast('$')
        val role = Risk.split(node.roleDescription)
        val holder = node.parent?.className.orEmpty().substringAfterLast('.')
        return when {
            node.editable || name.endsWith("EditText") -> Kind.FIELD
            role.any { it == "tab" || it == "כרטיסייה" || it == "לשונית" } -> Kind.TAB
            name == "Tab" || name == "TabView" || TAB_HOLDERS.any { it in holder } -> Kind.TAB
            node.checkable -> Kind.SWITCH
            name.endsWith("Button") || role.any { it == "button" || it == "לחצן" || it == "כפתור" } -> Kind.BUTTON
            node.clickable || node.longClickable ->
                if (node.listed || texts(node, 3).size > 1) Kind.ITEM else Kind.PRESSABLE
            name.endsWith("ImageView") || name == "Image" -> Kind.IMAGE
            node.text.isNotBlank() || node.description.isNotBlank() -> Kind.TEXT
            else -> Kind.NONE
        }
    }

    private val TAB_HOLDERS = listOf("TabLayout", "TabWidget", "TabHost", "SlidingTab")

    /** What it says on it. What's typed in a field is not its name. */
    fun ownName(node: Node): String = when {
        node.password || node.editable -> node.hint.ifBlank { node.description }
        else -> node.description.ifBlank { node.text }
    }.trim()

    /** The names inside it, from the top. */
    fun texts(node: Node, most: Int): List<String> {
        val found = ArrayList<String>()
        var seen = 0
        fun walk(at: Node, depth: Int) {
            if (found.size >= most || depth > DEEPEST || seen++ > MOST_NODES || !at.visible) return
            ownName(at).takeIf { it.isNotEmpty() }?.let(found::add)
            at.children.forEach { walk(it, depth + 1) }
        }
        walk(node, 0)
        return found
    }

    /** Its name, or the first one inside it, or what the app's code calls it. */
    fun name(node: Node): String =
        ownName(node).ifEmpty { texts(node, 1).firstOrNull() ?: "" }.ifEmpty { codeName(node) }.take(120)

    private fun codeName(node: Node) = if (node.clickable) node.viewId.substringAfterLast('/').replace('_', ' ').replace(HUMPS, " ") else ""

    /** `sendButton` is two words. */
    private val HUMPS = Regex("(?<=[a-z])(?=[A-Z])")

    /**
     * Everything a press there might reach, likeliest first: in each part of the window
     * that's under the point, the innermost thing that can be pressed.
     */
    fun under(root: Node, x: Int, y: Int): List<Node> {
        val pressable = ArrayList<Node>()
        val plain = ArrayList<Node>()
        var seen = 0
        // True if something inside it takes the press.
        fun walk(at: Node, depth: Int): Boolean {
            if (depth > DEEPEST || seen++ > MOST_NODES || !at.visible || !at.box.has(x, y)) return false
            var taken = false
            val topFirst = at.children.withIndex().sortedWith(compareByDescending<IndexedValue<Node>> { it.value.drawingOrder }.thenByDescending { it.index })
            for ((_, child) in topFirst) taken = walk(child, depth + 1) || taken
            if (taken) return true
            if (at.clickable || at.longClickable || at.editable || at.checkable) {
                pressable.add(at)
                return true
            }
            plain.add(at)
            return false
        }
        walk(root, 0)
        // Innermost first already: children come before what holds them.
        val named = plain.firstOrNull { ownName(it).isNotEmpty() }
        return pressable + listOfNotNull(named ?: plain.firstOrNull().takeIf { pressable.isEmpty() })
    }

    /** The name of something, or of the nearest thing around it that has one. */
    fun nameNear(node: Node): String {
        var at: Node? = node
        var steps = 0
        while (at != null && steps++ < DEEPEST) {
            // What's inside a button names it; what's inside a whole page doesn't.
            val named = if (at.clickable || at.longClickable || at.editable || at.checkable) name(at) else ownName(at).take(120)
            if (named.isNotEmpty()) return named
            at = at.parent
        }
        return ""
    }

    /** Whether pressing it does something that can't be taken back, and the name to ask with. */
    fun risk(node: Node, window: Window, screen: Box): String? {
        val kind = kind(node)
        // Of a row or a card, the title. Of anything else, all that's written on it.
        val inside = texts(node, if (kind == Kind.ITEM) 1 else 6)
        val label = (if (kind == Kind.ITEM) inside.firstOrNull() else inside.joinToString(" ").ifEmpty { null }) ?: codeName(node)
        if (Risk.of(kind, label, window.packageName)) return label.take(120)
        // An icon may be called one thing in the code and nothing on screen.
        if ((kind == Kind.BUTTON || kind == Kind.PRESSABLE) && inside.isEmpty() && Risk.of(Kind.BUTTON, codeName(node), window.packageName)) return codeName(node)
        if (!Risk.mayAssent(label)) return null
        val around = around(node, window, screen)
        if (Risk.assents(kind, label, around.dialog) || Risk.confirmsPrice(kind, label, around.all)) {
            return (listOf(label) + around.dialog.filter { it != label }.take(2)).joinToString(" - ").take(160)
        }
        return null
    }

    private class Around(val dialog: List<String>, val all: List<String>)

    /** The words of the dialog it's in, if it is in one, and of the whole window. */
    private fun around(node: Node, window: Window, screen: Box): Around {
        val root = window.root ?: return Around(emptyList(), emptyList())
        val all = texts(root, 200)
        val small = window.box.width.toLong() * window.box.height < screen.width.toLong() * screen.height * 8 / 10
        if (small || all.size <= 12) return Around(all, all)
        // A dialog drawn inside a full window: the smallest part around it with words of its own.
        var at = node.parent
        var steps = 0
        while (at != null && steps++ < DEEPEST) {
            val inside = texts(at, 13)
            if (inside.size > 12) break
            if (inside.any { it.length > 12 && '?' in it }) return Around(inside, all)
            at = at.parent
        }
        return Around(emptyList(), all)
    }

    /** The first button in the window that sends, pays and so on. */
    fun riskyButton(window: Window): String? {
        var seen = 0
        fun walk(at: Node, depth: Int): String? {
            if (depth > DEEPEST || seen++ > MOST_NODES || !at.visible) return null
            if (at.clickable) {
                val kind = kind(at)
                if (kind == Kind.BUTTON || kind == Kind.PRESSABLE) {
                    val label = texts(at, 3).joinToString(" ").ifEmpty { codeName(at) }
                    if (Risk.of(kind, label, window.packageName)) return label.take(120)
                }
            }
            return at.children.firstNotNullOfOrNull { walk(it, depth + 1) }
        }
        return window.root?.let { walk(it, 0) }
    }
}
