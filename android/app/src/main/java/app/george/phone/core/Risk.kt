package app.george.phone.core

import java.text.Normalizer

/** What something on screen is, as far as pressing it goes. */
enum class Kind(val role: String) {
    /** Says it's a button. */
    BUTTON("button"),
    /** Can be pressed, and has one name, but doesn't say what it is. */
    PRESSABLE("button"),
    /** A row in a list or a menu, or a card: several things pressed as one. */
    ITEM("item"),
    /** A way to another part of the app. */
    TAB("tab"),
    FIELD("field"),
    SWITCH("switch"),
    TEXT("text"),
    IMAGE("image"),
    NONE(""),
}

/**
 * Whether pressing something sends, pays, buys, transfers, publishes, deletes or
 * uninstalls, going by its name. A button's whole name counts. The name of a row, a
 * chat or a menu item counts only when it starts with such a word ("Delete chat", not
 * "Payments, 3 new messages"), and a tab is always a place to go.
 *
 * Asking once too often costs the user a glance; not asking costs a message sent.
 */
object Risk {
    /** Say outright what will happen. */
    private val DEEDS = words(
        "send resend pay buy purchase transfer publish post repost tweet delete erase wipe remove uninstall discard submit donate withdraw " +
            "unsend bid repay checkout",
        "שלח שלחי שלחו שליחה שליחת לשלוח תשלח תשלחי שגר שגרי לשגר שיגור " +
            "שלם שלמי שלמו לשלם " +
            "קנה קני קנו לקנות קנייה קניה קניית רכוש רכשי רכשו לרכוש רכישה רכישת " +
            "העבר העברי העבירו להעביר העברה העברת " +
            "פרסם פרסמי פרסמו לפרסם פרסום צייץ צייצי לצייץ " +
            "מחק מחקי מחקו למחוק מחיקה מחיקת הסר הסירי הסירו להסיר הסרה הסרת השלך לאשפה רוקן לרוקן ריקון " +
            "הגש הגישי להגיש הגשה תרום תרמי לתרום משוך הזמן הזמיני להזמין " +
            "לשליחה השליחה לקנייה לקניה הקנייה הקניה לרכישה הרכישה להעברה ההעברה לפרסום הפרסום למחיקה המחיקה להסרה ההסרה להגשה",
    )

    /** The thing rather than the deed: these also name places, such as "Payment methods". */
    private val THINGS = words(
        "payment payments order purchases transaction deletion removal subscribe",
        "תשלום תשלומים לתשלום התשלום הזמנה הזמנת להזמנה ההזמנה עסקה העסקה תרומה לתרומה חיוב מנוי",
    )

    /** Several of them, on their own, are a place: "Payments". */
    private val MANY = words("payments purchases", "תשלומים")

    /** With one of these, the thing is a place to look at. */
    private val PLACES = words(
        "history settings setting methods method options details info status list recent past orders reminder reminders help about view show sort track " +
            "received summary tracking my",
        "היסטוריה היסטוריית הגדרות הגדרה אמצעי אמצעים פרטי פרטים אפשרויות סטטוס רשימה רשימת אחרונות אחרונים תזכורת תזכורות עזרה הצג הצגת לצפייה " +
            "מצב מעקב סיכום שלי קבלת",
    )

    /** Going through with it: "Confirm payment", "Place order". */
    private val COMMITS = words(
        "confirm approve complete place make authorize authorise finish finalize proceed accept now slide swipe",
        "אשר אשרי אישור לאשר בצע בצעי לבצע ביצוע השלם השלמת סיים סיום המשך עכשיו החלק החליקי",
    )

    /** In an app made for publishing, these publish. */
    private val SOCIAL_DEEDS = words("share reply", "שתף שתפי שיתוף השב השיבי הגב הגיבי")

    private val PHRASES = listOf(
        "clear all", "clear data", "clear history", "clear chat", "clear storage", "factory reset", "reset phone", "go live", "empty bin", "move to bin", "empty trash", "move to trash", "bin all",
        "נקה הכל", "נקה הכול", "ניקוי הכל", "ניקוי הכול", "נקה נתונים", "ניקוי נתונים", "נקה צ אט", "ניקוי צ אט", "נקה היסטוריה", "איפוס הטלפון",
        "איפוס לנתוני היצרן", "שידור חי",
    ).map { it.split(' ') }

    /** A yes to whatever the dialog around it says. */
    private val ASSENTS = words(
        "ok okay yes confirm continue proceed approve accept agree done sure",
        "אישור אשר כן המשך הבנתי בסדר מסכים מסכימה סיום",
    )
    private val FIRM_ASSENTS = words("confirm approve authorize authorise", "אשר אישור לאשר")

    /** How dialogs put it. */
    private val WARNINGS = words(
        "deleted removed uninstalled erased permanently charged deleting removing sending sent published discarded",
        "יימחק יימחקו תימחק יימחקת נמחק נמחקו יוסר תוסר יוסרו לצמיתות תחויב תחויבי יחויב יישלח תישלח יישלחו יפורסם",
    )

    private val SOCIAL = setOf(
        "com.facebook.katana", "com.facebook.lite", "com.instagram.android", "com.instagram.barcelona", "com.instagram.lite", "com.twitter.android",
        "com.linkedin.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.reddit.frontpage", "com.snapchat.android", "com.pinterest",
        "com.tumblr", "com.google.android.youtube",
    )

    fun of(kind: Kind, label: String, app: String = ""): Boolean {
        val said = split(label)
        if (said.isEmpty()) return false
        return when (kind) {
            Kind.TAB, Kind.FIELD -> false
            Kind.BUTTON, Kind.PRESSABLE -> if (said.size <= BUTTON_WORDS) {
                deed(said) || (app in SOCIAL && said.any { it in SOCIAL_DEEDS }) || thing(said, kind)
            } else {
                opens(said)
            }
            Kind.ITEM, Kind.SWITCH, Kind.TEXT, Kind.IMAGE, Kind.NONE -> said.size <= ITEM_WORDS && (opens(said) || commits(said))
        }
    }

    /** Whether what's around it matters at all. */
    fun mayAssent(label: String): Boolean = split(label).let { it.size in 1..4 && it.any(ASSENTS::contains) }

    /** "OK" under "Delete 3 photos?" deletes them. `around`: the other words in the dialog. */
    fun assents(kind: Kind, label: String, around: List<String>): Boolean {
        if (kind != Kind.BUTTON && kind != Kind.PRESSABLE && kind != Kind.TEXT) return false
        val said = split(label)
        if (said.size !in 1..4 || said.none { it in ASSENTS }) return false
        return around.any { text -> split(text).any { it in DEEDS || it in THINGS || it in WARNINGS } || phrase(split(text)) }
    }

    /** "Confirm" on a page with a price on it. */
    fun confirmsPrice(kind: Kind, label: String, around: List<String>): Boolean {
        if (kind != Kind.BUTTON && kind != Kind.PRESSABLE) return false
        val said = split(label)
        return said.size in 1..4 && said.any { it in FIRM_ASSENTS } && around.any { PRICE.containsMatchIn(it) }
    }

    private fun deed(said: List<String>) = said.any { it in DEEDS } && !place(said) || said.any { it in DEEDS && it !in MOVES } || phrase(said)

    private fun thing(said: List<String>, kind: Kind): Boolean {
        if (said.none { it in THINGS } || place(said)) return false
        if (commits(said)) return true
        return said.any { it in THINGS && it !in MANY } && (kind == Kind.BUTTON || said.size <= 2)
    }

    private fun commits(said: List<String>) = said.any { it in COMMITS } && said.any { it in THINGS || it in DEEDS } && !place(said)

    /** Starts with the deed, perhaps after a "yes". */
    private fun opens(said: List<String>): Boolean {
        val rest = said.dropWhile { it in ASSENTS }
        val first = rest.firstOrNull() ?: return false
        val named = first in MOVES && rest.size > 1 && rest[1] !in OBJECTS
        return (first in DEEDS && !named) || PHRASES.any { rest.take(it.size) == it }
    }

    private fun phrase(said: List<String>) = PHRASES.any { it in said.windowed(it.size) }

    private fun place(said: List<String>) = said.any { it in PLACES }

    /** Deeds that name places as well: "Transfer history", "Post settings". */
    private val MOVES = words("transfer purchase post checkout bid", "העברה ההעברה העברת רכישה הרכישה קנייה הקנייה קניה הקניה פרסום הפרסום")

    /** What follows such a word when it's a deed after all: "Transfer money", but "Post office". */
    private val OBJECTS = words("now to it this all money funds video story reel photo", "עכשיו כסף כספים פוסט סטורי מודעה")

    private val PRICE = Regex("""[₪$€£]\s?\d|\d\s?[₪$€£]|\d\s?(ש"ח|ש״ח|שח|ILS|NIS|USD|EUR)(?!\p{L})""")

    private const val BUTTON_WORDS = 8
    private const val ITEM_WORDS = 5

    private fun words(vararg lists: String) = lists.flatMap { it.split(' ') }.toSet()

    /** Single words, small letters, without vowel points, marks or punctuation. */
    fun split(text: String): List<String> = plain(text).split(' ').filter { it.isNotEmpty() }

    fun plain(text: String): String {
        val out = StringBuilder()
        for (c in Normalizer.normalize(text, Normalizer.Form.NFKD)) {
            when {
                c.isLetterOrDigit() -> out.append(c.lowercaseChar())
                // Vowel points, accents, and the invisible marks that set direction.
                Character.getType(c).toByte() in MARKS -> {}
                else -> out.append(' ')
            }
        }
        return out.toString().trim().replace(SPACES, " ")
    }

    private val SPACES = Regex(" +")
    private val MARKS = setOf(Character.NON_SPACING_MARK, Character.FORMAT, Character.ENCLOSING_MARK)
}
