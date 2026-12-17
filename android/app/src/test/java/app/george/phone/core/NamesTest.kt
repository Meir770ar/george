package app.george.phone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    private val apps = listOf(
        App("wa", "WhatsApp"), App("wab", "WhatsApp Business"), App("cal", "יומן", listOf("Calendar")), App("set", "הגדרות", listOf("Settings")),
        App("maps", "מפות Google", listOf("Google Maps", "Maps")), App("photos", "תמונות Google", listOf("Google Photos")), App("gallery", "גלריה", listOf("Gallery")),
        App("gmail", "Gmail"), App("yt", "YouTube"), App("ytm", "YouTube Music"), App("clock", "שעון", listOf("Clock")), App("notes1", "Notes"), App("notes2", "Notes"),
        App("wolt", "Wolt"), App("spot", "Spotify"),
    )

    private fun one(said: String, want: String) = assertEquals(said, want, (Names.find(said, apps) as? Names.One)?.app?.packageName)

    @Test
    fun `by its name, in either language, loosely`() {
        one("WhatsApp", "wa")
        one("whats app", "wa")
        one("וואטסאפ", "wa")
        one("ווטסאפ", "wa")
        one("whatsapp business", "wab")
        one("Calendar", "cal")
        one("יומן", "cal")
        one("settings", "set")
        one("Google Maps", "maps")
        one("מפות", "maps")
        one("photos", "photos")
        one("ג'ימייל", "gmail")
        one("יוטיוב", "yt")
        one("youtube music", "ytm")
        one("Spotfy", "spot")
        one("the Wolt app", "wolt")
        one("גלרייה", "gallery")
    }

    @Test
    fun `not when it could be two`() {
        assertEquals(2, (Names.find("notes", apps) as Names.Many).apps.size)
        assertEquals(2, (Names.find("google", apps) as Names.Many).apps.size)
    }

    @Test
    fun `not when there's none`() {
        for (said in listOf("Telegram", "", "!!", "x", "טלגרם")) assertEquals(said, Names.Nobody, Names.find(said, apps))
    }

    @Test
    fun `the language of an answer`() {
        assertTrue(Names.isHebrew("שלחתי לדנה ב-WhatsApp"))
        assertTrue(Names.isHebrew("פתחתי את Google Calendar"))
        assertFalse(Names.isHebrew("Sent to דנה just now, everything is fine"))
        assertFalse(Names.isHebrew("Done"))
    }
}
