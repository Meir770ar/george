package app.george.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import app.george.phone.core.Connection
import app.george.phone.core.Phase

/** Keeps the app alive while it's paired, and shows that it is. */
class LinkService : Service(), GeorgeApp.Watcher {
    private var shown = ""
    private var paired = false

    private val words = Lang.Words { baseContext }

    /** George's own words in the language chosen, also when it's chosen while this is running. */
    override fun getResources(): android.content.res.Resources = words.resources(super.getResources())

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        refresh()
        george.routes.watch(george.assistant.client)
        george.assistant.client.start()
        george.watch(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> george.dismiss()
            MUTE -> george.handsFree = false
            REFRESH -> refresh()
        }
        return START_STICKY
    }

    private var listening = false

    /**
     * Says to Android that it's the microphone as well, while that's wanted. It may only be said
     * from the screen, or with the accessibility service's standing; if Android won't have it,
     * the microphone may still work through that service, which [Ears] finds out.
     */
    private fun refresh() {
        val wanted = george.handsFree && george.recorder.allowed
        if (wanted == listening) return
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or if (wanted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        listening = try {
            startForeground(1, notification(), type)
            wanted
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun onDestroy() {
        george.unwatch(this)
        george.routes.unwatch()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun changed() {
        if (george.connection != Connection.Unpaired) paired = true
        else if (paired) return stopSelf()
        refresh()
        val now = words() + george.handsFree
        if (now == shown) return
        shown = now
        getSystemService(NotificationManager::class.java).notify(1, notification())
    }

    private fun words() = when {
        george.phase != Phase.IDLE -> getString(R.string.working)
        george.handsFree && !george.recorder.allowed -> getString(R.string.mic_lapsed)
        george.ears.state == Ears.State.BLOCKED -> getString(R.string.free_blocked)
        george.ears.open -> getString(R.string.free_note)
        else -> connectionWords(this, george.connection)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LinkService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(this, R.drawable.ic_stop)
        val mute = PendingIntent.getService(this, 2, Intent(this, LinkService::class.java).setAction(MUTE), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_face)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(words())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(icon, getString(R.string.stop), stop).build())
        if (george.handsFree) note.addAction(Notification.Action.Builder(icon, getString(R.string.free_off), mute).build())
        return note.build()
    }

    companion object {
        private const val CHANNEL = "link"
        private const val STOP = "app.george.phone.STOP"
        private const val MUTE = "app.george.phone.MUTE"
        private const val REFRESH = "app.george.phone.REFRESH"

        /** The microphone's part in it may have changed. Nothing if it isn't running. */
        fun refresh(context: Context) {
            try {
                if (context.george.connection != Connection.Unpaired) context.startService(Intent(context, LinkService::class.java).setAction(REFRESH))
            } catch (_: IllegalStateException) {
            }
        }

        /** Starts it if there's a Mac to be connected to. */
        fun start(context: Context) {
            val app = context.george
            // It's the process that has to live; if Android won't have the service now, connect anyway.
            app.assistant.client.start()
            try {
                context.startForegroundService(Intent(context, LinkService::class.java))
            } catch (_: IllegalStateException) {
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LinkService::class.java))
        }
    }
}

fun connectionWords(context: Context, state: Connection): String = when (state) {
    Connection.Unpaired -> context.getString(R.string.not_paired)
    Connection.Connecting -> context.getString(R.string.connecting)
    is Connection.Ready -> context.getString(R.string.connected_to, state.mac.ifEmpty { context.getString(R.string.the_mac) })
    is Connection.Waiting -> context.getString(
        when (state.why) {
            app.george.phone.core.Trouble.UNREACHABLE -> R.string.unreachable
            app.george.phone.core.Trouble.SILENT -> R.string.silent
            app.george.phone.core.Trouble.NOT_OUR_MAC -> R.string.not_our_mac
            app.george.phone.core.Trouble.NOT_KNOWN_THERE -> R.string.not_known_there
            app.george.phone.core.Trouble.REFUSED -> R.string.refused
        },
    )
}

/** After the phone restarts, or the app is updated. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (KeyStorePairing(context).load() != null) LinkService.start(context)
        }
    }
}
