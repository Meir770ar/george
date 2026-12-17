package app.george.phone.core

import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException

/** A version of this app, and the page it's had from. */
data class Release(val name: String, val code: Int, val url: String)

/**
 * The newest version of this app, as the computer told it last. It's only told of and pointed
 * to: getting and installing it is between the user, the browser and Android.
 */
class Updates(private val own: Int, private val memory: Memory) {
    /** What outlives the app. */
    interface Memory {
        /** The last one told, as text. */
        var news: String?
        /** The version there was a notification about. */
        var noted: Int
    }

    /** Newer than this one, or null. */
    var release: Release? = memory.news?.let { text -> runCatching { JSONObject(text) }.getOrNull() }?.let(::read)?.takeIf { it.code > own }
        private set

    init {
        // It's what's installed by now.
        if (release == null) memory.news = null
    }

    fun come(message: JSONObject) {
        val told = read(message) ?: return
        release = told.takeIf { it.code > own }
        memory.news = release?.let { JSONObject().put("name", it.name).put("code", it.code).put("url", it.url).toString() }
    }

    /** Is there something to notify of? Once for each version, whatever becomes of it. */
    fun note(): Release? = release?.takeIf { it.code != memory.noted }?.also { memory.noted = it.code }

    private fun read(message: JSONObject): Release? {
        val code = (message.opt("code") as? Int)?.takeIf { it > 0 } ?: return null
        val name = message.optString("name").takeIf(NAME::matches) ?: return null
        val url = message.optString("url").takeIf(::allowed) ?: return null
        return Release(name, code, url)
    }

    companion object {
        private val NAME = Regex("[0-9][0-9A-Za-z.-]{0,19}")
        private const val PLACE = "/yoni2528/george/"

        /** George's own pages on GitHub, and no way around it: no other port, no name before an @, no dots that lead back out. */
        fun allowed(url: String): Boolean {
            if (url.length > 500 || url.any { it <= ' ' || it > '~' || it in "\\%" }) return false
            val address = try {
                URI(url)
            } catch (_: URISyntaxException) {
                return false
            }
            return address.scheme.equals("https", ignoreCase = true) && address.rawAuthority.equals("github.com", ignoreCase = true) &&
                address.rawPath.startsWith(PLACE) && address.rawPath.split('/').none { it == ".." || it == "." }
        }
    }
}
