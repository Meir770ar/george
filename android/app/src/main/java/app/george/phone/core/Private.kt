package app.george.phone.core

/** Apps George doesn't look at or work in: password managers, banks, and apps that hold money. */
object Private {
    private val PACKAGES = setOf(
        // Banks and cards in Israel.
        "com.ideomobile.hapoalim", "com.bnhp.businessapp", "com.hapoalim.loyalty", "com.leumi.leumiwallet", "com.ideomobile.discount",
        "com.ideomobile.DiscountBusiness", "com.ideomobile.mercantile", "com.ideomobile.MercantileBusiness", "com.MizrahiTefahot.nh", "com.fibi.nativeapp",
        "com.otsar.nativeapp", "com.pagi.nativeapp", "com.ubank.nativeapp", "com.masad.nativeapp", "com.bankjerusalem", "com.pepper.ldb",
        "il.co.yahav.mobbanking", "il.co.yahav.mobtrading", "il.co.firstdigitalbank", "com.ideomobile.hmarket", "com.ideomobile.leumicard",
        "com.onoapps.cal4u", "com.isracard.hatavot", "il.co.isracard.MobileDashboard", "com.americanexpress.android",
        // Paying people, and wallets.
        "com.bnhp.payments.paymentsapp", "com.payboxapp", "com.revolut.revolut", "com.paypal.android.p2pmobile", "com.transferwise.android",
        "com.google.android.apps.walletnfcrel", "com.samsung.android.spay", "com.samsung.android.spaylite", "com.coinbase.android", "com.binance.dev",
        "io.metamask", "com.bitsofgold",
        // Passwords and sign-in codes.
        "com.samsung.android.samsungpass", "com.samsung.android.samsungpassautofill", "com.x8bit.bitwarden", "com.agilebits.onepassword",
        "com.onepassword.android", "com.lastpass.lpandroid", "com.dashlane", "com.callpod.android_apps.keeper", "io.enpass.app",
        "com.nordpass.android.app.password.manager", "proton.android.pass", "keepass2android.keepass2android", "com.kunzisoft.keepass.libre",
        "com.kunzisoft.keepass.free", "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy", "com.twofasapp",
        "com.siber.roboform", "com.samsung.knox.securefolder",
    )
    private val PACKAGE_PARTS = listOf("bank", "password", "keepass", "authenticator")
    private val LABEL_WORDS = setOf("bank", "banking", "passwords", "password", "authenticator", "בנק", "הבנק", "סיסמאות", "סיסמה", "הסיסמאות")

    fun app(packageName: String, label: String): Boolean =
        packageName in PACKAGES || PACKAGE_PARTS.any { it in packageName.lowercase() } || Risk.split(label).any { it in LABEL_WORDS }

    private val SECRET_WORDS = setOf("password", "passcode", "passphrase", "pin", "cvv", "cvc", "סיסמה", "סיסמא", "סיסמתך", "הסיסמה")

    /** A field that asks for a password without saying so to the system. */
    fun asksForSecret(name: String): Boolean = Risk.split(name).any { it in SECRET_WORDS }

    // android.text.InputType, whose numbers are fixed.
    fun secretInput(type: Int): Boolean {
        val variation = type and 0xfff
        return variation in setOf(0x81, 0xe1, 0x91, 0x12)
    }
}
