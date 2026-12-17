package app.george.phone.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskTest {
    private fun asks(kind: Kind, vararg labels: String) = labels.forEach { assertTrue("$kind «$it» should ask", Risk.of(kind, it)) }
    private fun goes(kind: Kind, vararg labels: String) = labels.forEach { assertFalse("$kind «$it» shouldn't ask", Risk.of(kind, it)) }

    @Test
    fun `buttons that send, pay, publish and delete`() {
        asks(
            Kind.BUTTON, "Send", "SEND", "Send message", "Send now", "Pay", "Pay ₪49.90", "Buy now", "Buy with Google Pay", "Purchase", "Place order", "Order",
            "Confirm payment", "Payment", "Transfer", "Transfer ₪200", "Publish", "Post", "Tweet", "Delete", "Delete for everyone", "Remove", "Uninstall",
            "Move to trash", "Empty trash", "Yes, delete it", "Submit", "Discard", "Checkout", "Clear all", "Erase all data", "Donate", "Go live", "Unsend", "btn_send",
        )
        asks(
            Kind.BUTTON, "שלח", "שלח/י", "שליחה", "שלחי הודעה", "לשלוח", "שלם", "לתשלום", "תשלום", "אישור תשלום", "שלם עכשיו", "קנה עכשיו", "קנייה", "לרכישה",
            "רכישה", "הזמן עכשיו", "בצע הזמנה", "העבר", "העברה", "בצע העברה", "פרסם", "פרסום", "מחק", "מחיקה", "מחיקת הצ'אט", "למחוק", "הסר", "הסרת ההתקנה",
            "הסר התקנה", "כן, למחוק", "נקה הכל", "העבר לאשפה", "שָׁלַח",
        )
        asks(Kind.PRESSABLE, "Send", "Delete", "Payment", "Place order", "שליחה", "לתשלום", "מחק")
    }

    @Test
    fun `buttons that don't`() {
        goes(
            Kind.BUTTON, "", "Cancel", "Back", "Next", "Search", "Open", "Reply", "Play", "Like", "Archive", "Settings", "Posts", "Sent", "Deleted", "Sender",
            "Payments", "Payment methods", "Payment history", "Order history", "Orders", "My orders", "Transfer history", "Purchase history", "Add to cart", "Display",
            "Payload", "Postpone",
        )
        goes(Kind.BUTTON, "ביטול", "חזרה", "הבא", "חיפוש", "פתיחה", "תשלומים", "אמצעי תשלום", "היסטוריית תשלומים", "נשלח", "משלוח", "הודעות", "היסטוריית העברות", "השלם פרופיל")
    }

    @Test
    fun `a chat or a tab with payment in its name is a place to go`() {
        goes(
            Kind.ITEM, "Payment", "Payments", "Payment group", "Family payments, 3 new messages", "PayPal", "Order updates", "Dana: did you send it?", "Post office",
            "Transfer students", "Buyers club 2026",
        )
        goes(Kind.ITEM, "תשלום", "תשלומים", "תשלומים לוועד", "ועד בית תשלום", "קבוצת רכישה", "דנה: שלחת?")
        goes(Kind.TAB, "Payment", "Payments", "Send", "Pay", "תשלום", "תשלומים", "העברות", "שליחה")
        goes(Kind.FIELD, "Send a message", "כתיבת הודעה לשליחה")
    }

    @Test
    fun `menu items that do what they say`() {
        goes(Kind.ITEM, "Trash")
        asks(Kind.ITEM, "Delete", "Transfer money", "Move to trash", "Delete chat", "Uninstall", "Remove from list", "Send money", "Confirm payment", "Clear chat")
        asks(Kind.ITEM, "מחק", "מחיקה", "מחיקת הצ'אט", "הסר התקנה", "שלח כסף", "בצע תשלום", "ניקוי הצ'אט".replace("ניקוי הצ'אט", "נקה צ'אט"))
        goes(Kind.ITEM, "Purchase history", "Delete me later this is a long group name")
        asks(Kind.TEXT, "Send", "שליחה")
        goes(Kind.TEXT, "I will send it tomorrow", "Payment received")
    }

    @Test
    fun `share publishes only where people publish`() {
        assertTrue(Risk.of(Kind.BUTTON, "Share", "com.instagram.android"))
        assertTrue(Risk.of(Kind.BUTTON, "שיתוף", "com.facebook.katana"))
        assertFalse(Risk.of(Kind.BUTTON, "Share", "com.google.android.apps.photos"))
    }

    @Test
    fun `OK does what the dialog says`() {
        assertTrue(Risk.assents(Kind.BUTTON, "OK", listOf("George", "Do you want to uninstall this app?")))
        assertTrue(Risk.assents(Kind.BUTTON, "אישור", listOf("3 פריטים יימחקו לצמיתות")))
        assertTrue(Risk.assents(Kind.BUTTON, "Continue", listOf("You will be charged $5")))
        assertFalse(Risk.assents(Kind.BUTTON, "OK", listOf("No internet connection")))
        assertFalse(Risk.assents(Kind.BUTTON, "Cancel", listOf("Delete 3 photos?")))
        assertTrue(Risk.confirmsPrice(Kind.BUTTON, "Confirm", listOf("Total", "₪ 120.00")))
        assertTrue(Risk.confirmsPrice(Kind.BUTTON, "אישור", listOf("סה״כ 120 ש״ח")))
        assertFalse(Risk.confirmsPrice(Kind.BUTTON, "Confirm", listOf("Total 120")))
    }

    @Test
    fun `banks and password managers`() {
        assertTrue(Private.app("com.ideomobile.hapoalim", "בנק הפועלים"))
        assertTrue(Private.app("com.x8bit.bitwarden", "Bitwarden"))
        assertTrue(Private.app("com.unheard.of", "בנק חדש"))
        assertTrue(Private.app("com.newbank.mobile", "New"))
        assertTrue(Private.app("com.unheard.of", "My Passwords"))
        assertFalse(Private.app("com.whatsapp", "WhatsApp"))
        assertFalse(Private.app("com.google.android.youtube", "YouTube"))
        assertTrue(Private.asksForSecret("Enter PIN"))
        assertTrue(Private.asksForSecret("סיסמה"))
        assertFalse(Private.asksForSecret("Shipping address"))
        for (type in listOf(0x81, 0x91, 0xe1, 0x12, 0x80081)) assertTrue(Private.secretInput(type))
        for (type in listOf(0, 1, 2, 3, 0x21, 0x31, 0x4001)) assertFalse(Private.secretInput(type))
    }
}
