package app.george.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.george.phone.core.Connection
import app.george.phone.core.Cutter
import app.george.phone.core.Phase
import app.george.phone.core.Question
import app.george.phone.core.Talk

/**
 * The microphone with no button held, for as long as the user wants it, there's a computer to
 * write down what it hears, and the screen is on and unlocked. Whoever else needs the
 * microphone gets it. Nothing is written to disk.
 *
 * Used on the main thread; the sound comes in on one of its own.
 */
class Ears(private val app: GeorgeApp) : GeorgeApp.Watcher {
    enum class State {
        /** Not wanted. */
        OFF,
        /** Wanted, but not now: locked, not connected, or somebody else has the microphone. */
        AWAY,
        /** Android keeps the microphone from him until George is opened once. */
        BLOCKED,
        WAITING,
        LISTENING,
    }

    private class Take(val record: AudioRecord) {
        @Volatile
        var going = true
    }

    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var take: Take? = null
    private var watching = false
    /** When somebody else last had the microphone, or it wouldn't open. */
    private var keepOffUntil = 0L
    private var muteSince = 0L

    var state = State.OFF
        private set

    /** From 0 to 1, for drawing. */
    @Volatile
    var level = 0f
        private set

    val talk = Talk(SystemClock::elapsedRealtime, { app.assistant.client.send(it) }, object : Talk.Then {
        override fun awake(on: Boolean) = look()
        override fun request(text: String) {
            val turn = dismissed
            main.post { if (turn == dismissed) app.say(text) }
        }

        override fun stop() = app.assistant.stop()
        override fun hush() = app.voice.stop()
        override fun duck(on: Boolean) = app.voice.duck(on)
        override fun busy() = app.phase != Phase.IDLE
        override fun speaking() = app.voice.speaking
        override fun asking(): Question? = app.question
        override fun answer(question: Question, yes: Boolean) = app.assistant.confirmations.said(question.id, yes)
        override fun cannot() {
            main.post {
                app.handsFree = false
                app.cannotListen = true
                app.explain(app.getString(R.string.free_cannot))
            }
        }
    })

    private fun look() {
        main.post {
            update()
            app.changed()
        }
    }

    /** How many times he was sent off by hand. What was understood before that isn't done after it. */
    @Volatile
    private var dismissed = 0

    /** Back to waiting for the name, with whatever was being said dropped. */
    fun dismiss() {
        dismissed++
        talk.dismiss()
        update()
    }

    /** He was told that he can't hear, and needn't be again until he could. */
    private var told = false

    private val allowed get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun changed() = update()

    private fun update() {
        val wanted = app.handsFree && allowed
        if (wanted) told = false
        // Wanted, and the permission has lapsed: calling him would come to nothing, so he says it first.
        if (app.handsFree && !allowed && !told && !app.onStage && !MainActivity.inFront && !app.device.locked && app.device.ready && app.connection is Connection.Ready) {
            told = true
            app.deaf()
        }
        watch(wanted)
        val now = wanted && app.connection is Connection.Ready && !app.device.locked && !app.recorder.busy &&
            audio.mode == AudioManager.MODE_NORMAL && SystemClock.elapsedRealtime() >= keepOffUntil
        if (now && take == null) open()
        if (!now && take != null) close()
        // While the pill is held the conversation goes on by itself; otherwise it's over.
        if (!now && !app.recorder.busy && talk.isAwake) talk.reset()
        val fresh = when {
            !wanted -> State.OFF
            state == State.BLOCKED && muteSince != 0L -> State.BLOCKED
            take == null -> if (app.recorder.busy) state else State.AWAY
            talk.isAwake -> State.LISTENING
            else -> State.WAITING
        }
        if (fresh == state) return
        state = fresh
        app.changed()
    }

    // Whether it may be open

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = update()
    }
    private val mode = AudioManager.OnModeChangedListener { update() }
    private val others = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(all: List<AudioRecordingConfiguration>) {
            val mine = take?.record?.audioSessionId ?: return
            if (app.recorder.busy || all.none { it.clientAudioSessionId != mine }) return
            // Somebody else wants it: theirs, and a look in a while whether they're done.
            keepOffUntil = SystemClock.elapsedRealtime() + AGAIN_MS
            update()
        }
    }

    private fun watch(on: Boolean) {
        if (on == watching) return
        watching = on
        if (on) {
            app.registerReceiver(screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            })
            audio.registerAudioRecordingCallback(others, main)
            audio.addOnModeChangedListener(app.mainExecutor, mode)
            main.postDelayed(tick, TICK_MS)
        } else {
            app.unregisterReceiver(screen)
            audio.unregisterAudioRecordingCallback(others)
            audio.removeOnModeChangedListener(mode)
            main.removeCallbacks(tick)
            muteSince = 0
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!watching) return
            talk.tick()
            listenFor()
            update()
            main.postDelayed(this, TICK_MS)
        }
    }

    /** Is there anything coming in, and is anyone else waiting for the microphone? */
    private fun listenFor() {
        val mine = take?.record?.audioSessionId
        val all = audio.activeRecordingConfigurations
        if (mine == null) {
            // Not back while somebody else is at it.
            if (keepOffUntil != 0L && all.any { !it.isClientSilenced } && !app.recorder.busy) keepOffUntil = SystemClock.elapsedRealtime() + AGAIN_MS
            return
        }
        val us = all.firstOrNull { it.clientAudioSessionId == mine }
        if (us?.isClientSilenced != true) {
            if (muteSince != 0L && us != null) {
                muteSince = 0
                if (state == State.BLOCKED) state = State.WAITING
                app.changed()
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (muteSince == 0L) muteSince = now
        if (now - muteSince < 1_500 || state == State.BLOCKED) return
        // Open, and Android lets nothing through: as after a restart, until he's been on screen once.
        state = State.BLOCKED
        app.explain(app.getString(R.string.free_blocked))
        app.changed()
    }

    // The sound

    @SuppressLint("MissingPermission")
    private fun open() {
        val format = AudioFormat.Builder().setSampleRate(Cutter.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val least = AudioRecord.getMinBufferSize(Cutter.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            // The source that phones take their own sound out of, so that he can be talked over.
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).setAudioFormat(format).setBufferSizeInBytes(maxOf(least, Cutter.RATE)).build()
        } catch (_: UnsupportedOperationException) {
            null
        }
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            keepOffUntil = SystemClock.elapsedRealtime() + AGAIN_MS
            return
        }
        val mine = Take(record).also { take = it }
        Thread({ run(mine) }, "george-hands-free").start()
        LinkService.refresh(app)
    }

    private fun run(mine: Take) {
        val echo = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(mine.record.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        val cutter = Cutter()
        val chunk = ShortArray(Cutter.RATE / 10)
        try {
            mine.record.startRecording()
            while (mine.going) {
                val n = mine.record.read(chunk, 0, chunk.size)
                if (n <= 0) break
                if (!mine.going) break
                val was = cutter.hearing
                for (news in cutter.push(chunk, n, talk.isAwake)) talk.hear(news)
                level = if (cutter.hearing) (Cutter.level(chunk) * 6f).coerceIn(0f, 1f) else 0f
                if (was != cutter.hearing && talk.isAwake) app.changed()
            }
            mine.record.stop()
        } catch (_: IllegalStateException) {
            // Taken away. If it's still wanted, it's opened again in a while.
        } finally {
            echo?.release()
            mine.record.release()
            level = 0f
            main.post {
                if (take === mine) {
                    take = null
                    keepOffUntil = SystemClock.elapsedRealtime() + AGAIN_MS
                    update()
                }
            }
        }
    }

    private fun close() {
        val old = take ?: return
        take = null
        old.going = false
        talk.giveWay()
        LinkService.refresh(app)
    }

    /** The pill is about to be held: the microphone is needed now, not in a moment. */
    fun makeWay() {
        close()
        app.changed()
    }

    /** Whether the microphone is open now, for the notification to say. */
    val open get() = take != null

    private companion object {
        const val TICK_MS = 500L
        const val AGAIN_MS = 2_500L
    }
}
