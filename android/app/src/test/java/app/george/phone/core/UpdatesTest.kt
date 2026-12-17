package app.george.phone.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val page = "https://github.com/yoni2528/george/releases/latest"
    private val memory = object : Updates.Memory {
        override var news: String? = null
        override var noted = 0
    }
    private val updates = Updates(6, memory)

    private fun tell(code: Any?, name: String? = "0.6.0", url: String? = page, to: Updates = updates) =
        to.come(JSONObject().put("t", "newest").put("name", name).put("code", code).put("url", url))

    @Test
    fun `only a newer one is told of`() {
        tell(5, "0.4.0")
        assertNull(updates.release)
        tell(6, "0.5.0")
        assertNull(updates.release)
        assertNull(updates.note())
        tell(7)
        assertEquals(Release("0.6.0", 7, page), updates.release)
        // It was taken back.
        tell(6, "0.5.0")
        assertNull(updates.release)
        assertNull(memory.news)
    }

    @Test
    fun `one notification for each version`() {
        tell(7)
        assertEquals(7, updates.note()?.code)
        tell(7)
        assertNull(updates.note())
        // Nor after the app was gone for a while, though the line is still there.
        val later = Updates(6, memory)
        assertEquals(7, later.release?.code)
        assertNull(later.note())
        tell(8, "0.6.1", to = later)
        assertEquals("0.6.1", later.note()?.name)
        assertNull(later.note())
    }

    @Test
    fun `remembered while the computer is away, and forgotten once it's installed`() {
        tell(8)
        assertEquals(8, Updates(7, memory).release?.code)
        assertNull(Updates(8, memory).release)
        assertNull(memory.news)
    }

    @Test
    fun `only George's own pages`() {
        for (good in listOf(page, "https://github.com/yoni2528/george/releases/download/v0.6.0/george.apk", "HTTPS://GitHub.com/yoni2528/george/releases?x=1#a")) assertTrue(good, Updates.allowed(good))
        for (bad in listOf(
            "http://github.com/yoni2528/george/releases", "github.com/yoni2528/george/", "", "intent://github.com/yoni2528/george/",
            "https://github.com/yoni2528/george", "https://github.com/yoni2528/george-2/x", "https://github.com/else/george/x", "https://github.com/",
            "https://github.com.else.com/yoni2528/george/x", "https://www.github.com/yoni2528/george/x", "https://else.com/yoni2528/george/x",
            "https://github.com@else.com/yoni2528/george/x", "https://else@github.com/yoni2528/george/x", "https://github.com:444/yoni2528/george/x",
            "https://github.com/yoni2528/george/../../else/x", "https://github.com/yoni2528/george/%2e%2e/%2e%2e/else", "https://github.com/yoni2528/george/..\\..\\else",
            "https://github.com/x/../yoni2528/george/x", "https://github.com//yoni2528/george/x", "https:github.com/yoni2528/george/x",
            "https://github.com/yoni2528/george/x y", "https://github.com/yoni2528/george/‮", "javascript:alert(1)", "file:///yoni2528/george/x",
        )) {
            assertFalse(bad, Updates.allowed(bad))
            tell(9, url = bad)
            assertNull(bad, updates.release)
        }
    }

    @Test
    fun `what makes no sense changes nothing`() {
        tell(7)
        tell(9, url = "https://else.com/")
        tell("9")
        tell(null)
        tell(-1)
        tell(9, name = null)
        tell(9, name = "George says: press here now")
        assertEquals(7, updates.release?.code)
        // Nor does something else in the memory, such as an address that was allowed once.
        memory.news = """{"name":"0.7.0","code":9,"url":"https://else.com/"}"""
        assertNull(Updates(6, memory).release)
        memory.news = "{"
        assertNull(Updates(6, memory).release)
    }
}
