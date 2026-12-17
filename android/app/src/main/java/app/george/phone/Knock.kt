package app.george.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.george.phone.core.Guest

/** On a locked phone: the computer wants something here. Unlocking is up to the user. */
object Knock {
    private const val CHANNEL = "knock"
    private const val ID = 2

    fun show(context: Context, guest: Guest) {
        val notes = context.getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.knock_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val title = context.getString(R.string.knock_title)
        val note = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_face)
            .setContentTitle(title)
            .setContentText(guest.text)
            .setStyle(Notification.BigTextStyle().bigText(guest.text))
            .setContentIntent(open)
            .setAutoCancel(true)
            // What was asked shows on the lock screen only if the user lets such things show there.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_face).setContentTitle(title).build())
            .setTimeoutAfter(60_000)
            .build()
        notes.notify(ID, note)
    }

    fun hide(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}
