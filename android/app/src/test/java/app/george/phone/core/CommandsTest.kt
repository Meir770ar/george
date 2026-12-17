package app.george.phone.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CommandsTest {
    private var time = 0L
    private val gate = Gate { time }
    private val device = FakeDevice()
    private val commands = Commands(device, gate) { say, detail -> "$say $detail" }

    @Before
    fun ask() {
        gate.requested()
        time += 1
    }

    private fun run(json: String) = commands.run(JSONObject(json), gate.pass())

    private fun refused(json: String, code: String): JSONObject {
        val before = device.done.size
        val result = run(json)
        assertFalse(json, result.getBoolean("ok"))
        assertEquals(json, code, result.getString("error"))
        assertEquals("nothing was done", before, device.done.size)
        return result
    }

    private fun fine(json: String): JSONObject = run(json).also { assertTrue("$json: $it", it.getBoolean("ok")) }

    private fun show(vararg nodes: FakeNode, app: String = "com.example", label: String = "Example") {
        device.shown = listOf(FakeWindow(FakeNode(children = nodes.toList()), app, label))
    }

    private val everything = listOf(
        """{"id":1,"cmd":"look"}""", """{"id":1,"cmd":"tap","x":5,"y":5}""", """{"id":1,"cmd":"long_tap","x":5,"y":5}""",
        """{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":5,"y2":900}""", """{"id":1,"cmd":"text","text":"hi"}""", """{"id":1,"cmd":"key","key":"home"}""",
        """{"id":1,"cmd":"key","key":"enter"}""", """{"id":1,"cmd":"open","name":"WhatsApp"}""", """{"id":1,"cmd":"open","url":"https://a.b"}""", """{"id":1,"cmd":"apps"}""",
    )

    @Test
    fun `no request, no commands`() {
        device.field = FakeNode(editable = true)
        time += Gate.OPEN_MS
        everything.forEach { refused(it, "stopped") }
    }

    @Test
    fun `stopped, locked or without access, nothing works`() {
        device.field = FakeNode(editable = true)
        gate.stop()
        everything.forEach { refused(it, "stopped") }
        gate.requested()
        device.locked = true
        everything.forEach { refused(it, "locked") }
        device.ready = false
        everything.forEach { refused(it, "no_access") }
    }

    @Test
    fun `a touch refuses everything for a second`() {
        device.field = FakeNode(editable = true)
        gate.touch()
        everything.forEach { refused(it, "touched") }
        time += 1_000
        everything.forEach { fine(it) }
    }

    @Test
    fun `a touch or a stop in the middle of a gesture`() {
        device.during = { gate.touch(); throw Refused(Code.TOUCHED, Say.TOUCHED) }
        refused("""{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":5,"y2":900}""", "touched")
    }

    @Test
    fun `sending needs a yes, whatever the Mac claims`() {
        show(button("Send"))
        for (cmd in listOf("tap", "long_tap")) {
            assertEquals("Send", refused("""{"id":1,"cmd":"$cmd","x":5,"y":5}""", "needs_yes").getString("label"))
            refused("""{"id":1,"cmd":"$cmd","x":5,"y":5,"approved":true}""", "needs_yes")
        }
        gate.yes(pressed = true)
        refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "needs_yes")
        time += 9_999
        assertEquals("Send", fine("""{"id":1,"cmd":"tap","x":5,"y":5,"approved":true}""").getString("label"))
        refused("""{"id":1,"cmd":"tap","x":5,"y":5,"approved":true}""", "needs_yes")
        gate.yes(pressed = true)
        time += 10_000
        refused("""{"id":1,"cmd":"tap","x":5,"y":5,"approved":true}""", "needs_yes")
    }

    @Test
    fun `a chat about payments opens`() {
        val row = FakeNode(
            "android.widget.RelativeLayout", clickable = true, listed = true, box = Box(0, 0, 1080, 200),
            children = listOf(FakeNode("android.widget.TextView", text = "Payments", box = Box(0, 0, 500, 100)), FakeNode("android.widget.TextView", text = "Dana: send it", box = Box(0, 100, 500, 200))),
        )
        show(row)
        val on = fine("""{"id":1,"cmd":"tap","x":600,"y":150}""")
        assertEquals("Payments", on.getString("label"))
        assertEquals("item", on.getString("role"))
        show(FakeNode("com.google.android.material.tabs.TabLayout", children = listOf(FakeNode("android.widget.LinearLayout", description = "Payment", clickable = true))))
        assertEquals("tab", fine("""{"id":1,"cmd":"tap","x":5,"y":5}""").getString("role"))
    }

    @Test
    fun `names are found inside, around and in the code`() {
        // The words are in a box that isn't itself called a button.
        show(FakeNode("android.widget.FrameLayout", clickable = true, children = listOf(FakeNode("android.widget.TextView", text = "שליחה"))))
        refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "needs_yes")
        // An icon without a name.
        show(FakeNode("android.widget.ImageButton", clickable = true, viewId = "com.x:id/send_btn"))
        assertEquals("send btn", refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "needs_yes").getString("label"))
        show(FakeNode("android.widget.ImageView", clickable = true, viewId = "com.x:id/sendButton"))
        refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "needs_yes")
        // Under something see-through that takes no presses.
        show(button("Delete"), FakeNode("android.widget.FrameLayout", drawingOrder = 9))
        refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "needs_yes")
        // What's typed in a field isn't its name.
        show(FakeNode("android.widget.EditText", text = "my secret draft", hint = "Message", editable = true, clickable = true))
        assertEquals("Message", fine("""{"id":1,"cmd":"tap","x":5,"y":5}""").getString("label"))
    }

    @Test
    fun `OK in a dialog that uninstalls`() {
        val dialog = FakeNode(
            box = Box(100, 900, 980, 1400),
            children = listOf(FakeNode("android.widget.TextView", text = "Do you want to uninstall this app?", box = Box(100, 900, 980, 1000)), button("Cancel", Box(100, 1200, 500, 1400)), button("OK", Box(500, 1200, 980, 1400))),
        )
        device.shown = listOf(FakeWindow(dialog, box = dialog.box), FakeWindow(FakeNode(), active = false))
        refused("""{"id":1,"cmd":"tap","x":600,"y":1300}""", "needs_yes")
        fine("""{"id":1,"cmd":"tap","x":200,"y":1300}""")
    }

    @Test
    fun `a swipe that goes nowhere is a press`() {
        show(button("Send"))
        refused("""{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":7,"y2":6,"ms":50}""", "needs_yes")
        fine("""{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":5,"y2":900,"ms":300}""")
        show(button("Slide to pay", Box(0, 0, 1000, 100)))
        refused("""{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":900,"y2":5}""", "needs_yes")
    }

    @Test
    fun `enter asks when it sends`() {
        device.field = FakeNode("android.widget.EditText", editable = true)
        show(FakeNode("android.widget.EditText", editable = true, box = Box(0, 500, 100, 600)), button("Send"))
        val enter = """{"id":1,"cmd":"key","key":"enter"}"""
        assertEquals("Send", refused(enter, "needs_yes").getString("label"))
        device.enter = Enter.SEARCHES
        fine(enter)
        device.enter = Enter.SENDS
        show(FakeNode())
        refused(enter, "needs_yes")
        gate.yes(pressed = false)
        fine("""{"id":1,"cmd":"key","key":"enter","approved":true}""")
        device.enter = Enter.UNKNOWN
        fine(enter)
        device.field = null
        refused(enter, "no_field")
    }

    @Test
    fun `the keyboard's own enter key counts as enter`() {
        val app = FakeWindow(FakeNode(children = listOf(button("Send"))))
        val keys = FakeWindow(null, "com.keys", "Keys", Window.Type.KEYBOARD, Box(0, 1500, 1080, 2340), active = false)
        device.shown = listOf(keys, app)
        device.field = FakeNode(editable = true)
        device.enter = Enter.SENDS
        refused("""{"id":1,"cmd":"tap","x":1040,"y":2250}""", "needs_yes")
        fine("""{"id":1,"cmd":"tap","x":540,"y":1700}""")
        device.field = FakeNode(editable = true, password = true)
        refused("""{"id":1,"cmd":"tap","x":540,"y":1700}""", "password")
    }

    @Test
    fun `nothing is typed into a password`() {
        val type = """{"id":1,"cmd":"text","text":"hunter2"}"""
        refused(type, "no_field")
        device.field = FakeNode(editable = true, password = true)
        refused(type, "password")
        device.field = FakeNode(editable = true, inputType = 0x81)
        refused(type, "password")
        device.field = FakeNode(editable = true, hint = "הזינו סיסמה")
        refused(type, "password")
        device.field = FakeNode(editable = true)
        device.fieldType = 0x12
        refused(type, "password")
        device.fieldType = 0
        fine(type)
        fine("""{"id":1,"cmd":"text","text":"x","clear":true}""")
        assertEquals(listOf("type hunter2", "type x clear"), device.done)
    }

    @Test
    fun `no looking at a bank, also beside or behind something else`() {
        val bank = FakeWindow(FakeNode(), "com.ideomobile.hapoalim", "בנק הפועלים", active = false)
        val shade = FakeWindow(FakeNode(), "com.android.systemui", "", Window.Type.SYSTEM)
        for (shown in listOf(listOf(bank), listOf(FakeWindow(FakeNode()), bank), listOf(shade, bank))) {
            device.shown = shown
            for (cmd in listOf("\"look\"", "\"tap\",\"x\":5,\"y\":5", "\"text\",\"text\":\"a\"")) refused("""{"id":1,"cmd":$cmd}""", "private")
        }
        fine("""{"id":1,"cmd":"key","key":"home"}""")
    }

    @Test
    fun `George doesn't press its own buttons`() {
        device.shown = listOf(FakeWindow(FakeNode(children = listOf(button("Go ahead"))), "app.george.phone", "George"))
        device.field = FakeNode(editable = true)
        refused("""{"id":1,"cmd":"tap","x":5,"y":5}""", "private")
        refused("""{"id":1,"cmd":"swipe","x1":5,"y1":5,"x2":5,"y2":900}""", "private")
        refused("""{"id":1,"cmd":"text","text":"more"}""", "private")
        refused("""{"id":1,"cmd":"key","key":"enter"}""", "private")
        fine("""{"id":1,"cmd":"look"}""")
    }

    @Test
    fun `looking`() {
        device.field = FakeNode(editable = true, hint = "Message", text = "private words")
        device.shown = listOf(FakeWindow(null, type = Window.Type.KEYBOARD, active = false, box = Box(0, 1500, 1080, 2340)), FakeWindow(FakeNode(), "com.whatsapp", "WhatsApp"))
        val seen = fine("""{"id":7,"cmd":"look","width":720}""")
        assertEquals("picture 720 1728", device.done.single())
        assertEquals(7, seen.getInt("id"))
        assertEquals("result", seen.getString("t"))
        assertEquals("AQID", seen.getString("jpeg"))
        assertEquals(listOf(720, 1560, 1080, 2340), listOf("w", "h", "screen_w", "screen_h").map(seen::getInt))
        assertEquals("WhatsApp com.whatsapp Message true", listOf("app", "package", "focused", "keyboard").joinToString(" ") { seen.get(it).toString() })
    }

    @Test
    fun `opening`() {
        assertEquals("WhatsApp", fine("""{"id":1,"cmd":"open","name":"וואטסאפ"}""").getString("app"))
        refused("""{"id":1,"cmd":"open","name":"Notes"}""", "not_found")
        refused("""{"id":1,"cmd":"open","name":"Nothing"}""", "not_found")
        fine("""{"id":1,"cmd":"open","url":"https://example.com"}""")
        for (url in listOf("intent://x#Intent;end", "javascript:alert(1)", "file:///sdcard/x", "george://pair?host=100.64.0.1&code=12345678", "content://x", "whatsapp://send?text=a", "nothing")) {
            refused(JSONObject().put("id", 1).put("cmd", "open").put("url", url).toString(), "failed")
        }
    }

    @Test
    fun `nonsense is refused`() {
        refused("""{"id":1,"cmd":"tap"}""", "failed")
        refused("""{"id":1,"cmd":"tap","x":5000,"y":5}""", "failed")
        refused("""{"id":1,"cmd":"format"}""", "failed")
        refused("""{"id":1,"cmd":"key","key":"power"}""", "failed")
    }
}
