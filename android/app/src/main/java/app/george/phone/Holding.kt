package app.george.phone

import android.content.Intent
import android.os.Handler
import android.os.Looper
import app.george.phone.core.Connection

/** Holding to talk: the pill over other apps, or the microphone in George's own screen. Main thread only. */
class Holding(private val app: GeorgeApp) {
    enum class State { OFF, ON, LEAVING }

    private val main = Handler(Looper.getMainLooper())

    var state = State.OFF
        private set

    /** False if nothing came of it; the user was told why. */
    fun start(): Boolean {
        if (!app.recorder.allowed) {
            app.deaf()
            return false
        }
        if (app.connection !is Connection.Ready) {
            app.notice(app.getString(R.string.no_mac))
            return false
        }
        app.voice.stop()
        app.ears.makeWay()
        val started = app.recorder.start { heard ->
            main.post {
                // Two minutes are up, with the finger still down.
                over()
                when (heard) {
                    is Recorder.Speech -> app.say(heard.wav)
                    Recorder.TooShort -> app.notice(app.getString(R.string.too_short))
                    Recorder.Silence -> app.notice(app.getString(R.string.no_sound))
                }
            }
        }
        if (!started) {
            app.notice(app.getString(R.string.no_sound))
            return false
        }
        state = State.ON
        app.changed()
        return true
    }

    /** The finger is far away: letting go there cancels. */
    fun leaving(far: Boolean) {
        if (state == State.OFF) return
        val now = if (far) State.LEAVING else State.ON
        if (now == state) return
        state = now
        app.changed()
    }

    fun stop(send: Boolean) {
        if (state == State.OFF) return
        if (send && state == State.ON) app.recorder.finish() else app.recorder.cancel()
        over()
    }

    private fun over() {
        if (state == State.OFF) return
        state = State.OFF
        app.changed()
    }
}

/** Nothing to see but Android's own question about the microphone, or its settings if it doesn't ask any more. */
class MicActivity : android.app.Activity() {
    override fun onCreate(saved: android.os.Bundle?) {
        super.onCreate(saved)
        if (saved == null) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
    }

    // Started, and not only resumed: the question is in front of it all along.
    override fun onStart() {
        super.onStart()
        george.onStage = true
    }

    override fun onStop() {
        george.onStage = false
        super.onStop()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) {
        // Turned away with nothing said, as when the screen turned meanwhile: the question stands.
        if (results.isEmpty()) return
        if (george.recorder.allowed) {
            LinkService.start(this)
            LinkService.refresh(this)
        } else if (!shouldShowRequestPermissionRationale(permissions[0])) {
            Pages.app(this)
        }
        finish()
        george.changed()
    }

    companion object {
        fun ask(context: android.content.Context) = context.startActivity(Intent(context, MicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
