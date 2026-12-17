package app.george.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings

/** What George needs the phone to allow, in the order he asks for it. */
enum class Need(val title: Int, val permission: String? = null) {
    HANDS(R.string.need_hands),
    MIC(R.string.need_mic, Manifest.permission.RECORD_AUDIO),
    NOTES(R.string.need_notes, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null),
    BATTERY(R.string.need_battery);

    fun met(context: Context): Boolean = when (this) {
        HANDS -> handsOn(context)
        MIC, NOTES -> permission == null || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }

    companion object {
        fun missing(context: Context) = entries.filterNot { it.met(context) }

        private fun handsOn(context: Context): Boolean {
            if (context.george.device.ready) return true
            val mine = ComponentName(context, HandsService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').any { ComponentName.unflattenFromString(it) == mine }
        }
    }
}

/** The system's own pages. */
object Pages {
    /** The list that George is in, with him pointed out where the phone knows how. */
    fun hands(activity: Activity) {
        val me = ComponentName(activity, HandsService::class.java).flattenToString()
        val point = Bundle().apply { putString(":settings:fragment_args_key", me) }
        open(activity, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", me).putExtra(":settings:show_fragment_args", point))
    }

    fun app(activity: Activity) = open(activity, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))

    @SuppressLint("BatteryLife")
    fun battery(activity: Activity) = open(activity, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")))

    private fun open(activity: Activity, intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
