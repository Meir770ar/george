package app.george.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import app.george.phone.core.Release
import app.george.phone.core.Updates

/** Telling of a newer version. The browser gets it, and Android installs it. */
object Update {
    private const val CHANNEL = "update"
    private const val ID = 3

    fun memory(context: Context) = object : Updates.Memory {
        private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
        override var news: String?
            get() = prefs.getString("news", null)
            set(value) = prefs.edit().putString("news", value).apply()
        override var noted: Int
            get() = prefs.getInt("noted", 0)
            set(value) = prefs.edit().putInt("noted", value).apply()
    }

    /** In the browser itself, and not in an app that takes GitHub's addresses for its own. */
    private fun page(release: Release) = Intent(Intent.ACTION_VIEW, Uri.parse(release.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
        selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    private fun open(context: Context, release: Release) {
        // It went through this before it was kept, and goes through it once more before it's used.
        if (!Updates.allowed(release.url)) return
        try {
            context.startActivity(page(release))
        } catch (_: ActivityNotFoundException) {
            context.george.notice(context.getString(R.string.update_no_browser))
        }
    }

    fun note(context: Context, updates: Updates) {
        val notes = context.getSystemService(NotificationManager::class.java)
        if (updates.release == null) return notes.cancel(ID)
        // Where it can't be shown it isn't used up either.
        if (!notes.areNotificationsEnabled()) return
        val release = updates.note() ?: return
        notes.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val words = context.getString(R.string.update_text)
        notes.notify(
            ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_face)
                .setContentTitle(context.getString(R.string.update_title, release.name))
                .setContentText(words)
                .setStyle(Notification.BigTextStyle().bigText(words))
                .setContentIntent(PendingIntent.getActivity(context, 4, page(release), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                // Apart from the sign that is always there, so that each can be read and swept away by itself.
                .setGroup(CHANNEL)
                .build(),
        )
    }

    /** One quiet line, with what there is to press. */
    fun line(ui: Ui, release: Release): View = ui.row(
        ui.column(
            ui.text(ui.context.getString(R.string.update_title, release.name), 15, bold = true),
            ui.text(ui.context.getString(R.string.update_have, BuildConfig.VERSION_NAME), 14, R.color.text2).apply { layoutParams = ui.wide(1) },
        ).apply { layoutParams = ui.rest() },
        ui.button(ui.context.getString(R.string.update_go)) { open(ui.context, release) }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(12) }
        },
    ).apply {
        background = ui.shape(ui.color(R.color.surface), 20)
        setPadding(ui.dp(18), ui.dp(10), ui.dp(12), ui.dp(10))
    }
}
