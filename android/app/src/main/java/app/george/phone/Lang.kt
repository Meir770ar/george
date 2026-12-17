package app.george.phone

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language George's own words are in: English unless Hebrew is chosen, whatever the
 * phone's language. It's chosen in his settings, and from Android 13 also in the system's
 * list of app languages; both are the same choice. What he answers in is another matter:
 * that follows what the user says, on the computer.
 */
object Lang {
    const val ENGLISH = "en"
    const val HEBREW = "he"
    private const val PREFS = "language"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The language now: [ENGLISH] or [HEBREW]. */
    fun now(context: Context): String {
        val said = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales?.takeUnless { it.isEmpty }?.get(0)?.language
        } else {
            prefs(context).getString("chosen", null)
        }
        // Android has called Hebrew "iw" for a long time.
        return if (said == HEBREW || said == "iw") HEBREW else ENGLISH
    }

    /** The first time, English is said to be the choice, so the system's list shows it too. */
    fun settle(context: Context) {
        val prefs = prefs(context)
        if (prefs.getBoolean("settled", false)) return
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(LocaleManager::class.java)
            if (manager != null && manager.applicationLocales.isEmpty) manager.applicationLocales = LocaleList.forLanguageTags(ENGLISH)
        }
        prefs.edit().putBoolean("settled", true).apply()
    }

    /** Choose. Open screens are drawn again in it. */
    fun choose(activity: Activity, language: String) {
        if (language == now(activity)) return
        prefs(activity).edit().putString("chosen", language).putBoolean("settled", true).apply()
        if (Build.VERSION.SDK_INT >= 33) {
            // Android redraws every open screen of George's itself.
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(language)
        } else {
            activity.recreate()
        }
        activity.george.languageChanged()
    }

    private fun configured(base: Context, language: String): Configuration = Configuration(base.resources.configuration).apply {
        setLocales(LocaleList(Locale.forLanguageTag(language)))
    }

    /** A screen's context in the chosen language. Day and night, and the size of letters, still follow the phone. */
    fun wrap(base: Context): Context {
        val language = now(base)
        return if (base.resources.configuration.locales[0].language.let { it == language || (it == "iw" && language == HEBREW) }) base
        else base.createConfigurationContext(configured(base, language))
    }

    /** For what lives longer than a screen (the app, its services): the words in the language as it is now. */
    class Words(private val base: () -> Context) {
        private var kept: Pair<String, Resources>? = null

        fun resources(fallback: Resources): Resources {
            val context = base()
            val language = now(context)
            kept?.let { (was, resources) -> if (was == language) return resources }
            if (fallback.configuration.locales[0].language == language) return fallback
            return context.createConfigurationContext(configured(context, language)).resources.also { kept = language to it }
        }
    }
}
