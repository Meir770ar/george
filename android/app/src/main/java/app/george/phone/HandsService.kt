package app.george.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.LocaleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.ConcurrentHashMap

/** What Android lets see the screen and press on it. The work is in [PhoneDevice]. */
class HandsService : AccessibilityService() {
    /** Which app each window is from, for windows that won't show what's in them. */
    val owners = ConcurrentHashMap<Int, String>()

    var overlay: Overlay? = null
        private set

    /** A language chosen for George alone reaches his screens by itself, but not his services. */
    override fun attachBaseContext(base: Context) {
        val chosen = if (Build.VERSION.SDK_INT >= 33) base.getSystemService(LocaleManager::class.java).applicationLocales else LocaleList.getEmptyLocaleList()
        // Only the language: day and night, and the size of letters, go on changing with the phone's.
        super.attachBaseContext(if (chosen.isEmpty) base else base.createConfigurationContext(Configuration().apply { setLocales(chosen) }))
    }

    private val screenChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            overlay?.changed()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                flags = flags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
            } else {
                // Before Android 13 what's remembered of the screen is only as fresh as the events that come in.
                eventTypes = AccessibilityEvent.TYPES_ALL_MASK
            }
        }
        registerReceiver(
            screenChanges,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )
        george.device.service = this
        overlay = Overlay(this).also(george::watch)
        // Whoever waits for this to be switched on.
        george.changed()
        if (KeyStorePairing(this).load() != null) LinkService.start(this)
        // He was switched on from the first steps: back to them, without looking for the way.
        if (SystemClock.elapsedRealtime() - george.awaitingHands < 10 * 60_000 && george.awaitingHands != 0L) {
            george.awaitingHands = 0
            Handler(mainLooper).postDelayed({ startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, 700)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val owner = event.packageName?.toString() ?: return
        if (owners.size > 200) owners.clear()
        owners[event.windowId] = owner
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.rebuild()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        gone()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        gone()
        super.onDestroy()
    }

    private fun gone() {
        val up = overlay ?: return
        overlay = null
        george.unwatch(up)
        up.remove()
        if (george.device.service === this) george.device.service = null
        george.assistant.stop()
        unregisterReceiver(screenChanges)
    }
}
