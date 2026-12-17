package app.george.phone.core

/** An app on the phone, with its name in every language asked for. */
data class App(val packageName: String, val label: String, val otherLabels: List<String> = emptyList())

/** Finding the app somebody means. */
object Names {
    sealed interface Found
    data class One(val app: App) : Found
    data class Many(val apps: List<App>) : Found
    data object Nobody : Found

    /** What people call apps in Hebrew, where the phone only has the English name. */
    private val ALSO = mapOf(
        "whatsapp" to "וואטסאפ ווטסאפ ווצאפ וואצאפ ווטסאף וואטסאפפ",
        "instagram" to "אינסטגרם אינסטגראם אינסטה",
        "facebook" to "פייסבוק",
        "messenger" to "מסנגר מסינגר",
        "youtube" to "יוטיוב",
        "youtubemusic" to "יוטיובמיוזיק",
        "gmail" to "גימייל",
        "chrome" to "כרום",
        "telegram" to "טלגרם",
        "waze" to "ווייז וויז",
        "maps" to "מפות גוגלמפות googlemaps",
        "spotify" to "ספוטיפיי ספוטיפי",
        "tiktok" to "טיקטוק",
        "netflix" to "נטפליקס",
        "linkedin" to "לינקדאין לינקדין",
        "wolt" to "וולט",
        "gett" to "גט",
        "moovit" to "מוביט",
        "zoom" to "זום",
        "chatgpt" to "ציאטגיפיטי צאטגיפיטי",
        "claude" to "קלוד",
        "googlephotos" to "גוגלתמונות",
        "googledrive" to "גוגלדרייב",
        "drive" to "דרייב",
        "calendar" to "גוגלקלנדר googlecalendar",
        "pinterest" to "פינטרסט",
        "snapchat" to "סנאפצאט סנאפ",
        "shazam" to "שאזאם",
        "temu" to "טמו",
        "aliexpress" to "עליאקספרס אליאקספרס",
        "ebay" to "איביי",
        "amazon" to "אמזון",
        "duolingo" to "דואולינגו",
        "strava" to "סטרבה",
    ).flatMap { (name, others) -> others.split(' ').map { it to name } }.toMap()

    private val FILLERS = setOf("the", "app", "application", "אפליקציית", "אפליקציה", "האפליקציה", "ה", "את")

    private fun squeeze(text: String) = Risk.plain(text).replace(" ", "")

    private fun words(text: String) = Risk.plain(text).split(' ').filter { it.isNotEmpty() }

    /**
     * The one app that fits best. Each way of matching is looser than the one before,
     * and the first that fits anything decides: two that fit equally well are for the
     * user to choose between.
     */
    fun find(name: String, apps: List<App>): Found {
        val said = words(name).filter { it !in FILLERS }.ifEmpty { words(name) }
        val want = said.joinToString("")
        if (want.isEmpty()) return Nobody
        val whole = squeeze(name)
        val wants = setOfNotNull(whole, ALSO[whole], want, ALSO[want])
        fun App.labels() = listOf(label) + otherLabels

        val ways = listOf<(App) -> Boolean>(
            { app -> Risk.plain(app.label) == Risk.plain(name) },
            { app -> app.labels().any { squeeze(it) in wants } },
            { app -> app.labels().any { label -> words(label).let { l -> l.size >= said.size && said.all(l::contains) } } },
            { app -> want.length >= 3 && app.labels().any { l -> wants.any { squeeze(l).startsWith(it) } } },
            { app -> want.length >= 4 && app.labels().any { l -> wants.any { it in squeeze(l) } } },
            { app -> app.labels().any { l -> wants.any { close(it, squeeze(l)) } } },
        )
        for (way in ways) {
            val fit = apps.filter(way).distinctBy { it.packageName }
            if (fit.size == 1) return One(fit[0])
            if (fit.isNotEmpty()) return Many(fit)
        }
        return Nobody
    }

    /** A letter off, or two in a long name. */
    private fun close(a: String, b: String): Boolean {
        val allowed = when (minOf(a.length, b.length)) {
            in 0..3 -> return false
            in 4..7 -> 1
            else -> 2
        }
        return a[0] == b[0] && kotlin.math.abs(a.length - b.length) <= allowed && distance(a, b) <= allowed
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    /** Hebrew if there's any worth mentioning, otherwise English. */
    fun isHebrew(text: String): Boolean {
        val hebrew = text.count { it in 'א'..'ת' }
        return hebrew > 0 && hebrew * 3 >= text.count { it.isLetter() && it !in 'א'..'ת' }
    }
}
