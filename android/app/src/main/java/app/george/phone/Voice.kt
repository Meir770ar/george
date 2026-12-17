package app.george.phone

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.george.phone.core.Names
import java.io.IOException
import java.util.Locale

/** Says answers: the Mac's recording if there is one, otherwise with the phone's own voice. */
class Voice(private val context: Context, private val changed: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val looks = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(looks).build()

    // All of these are used on the main thread only.
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pending: String? = null
    private var turn = 0

    @Volatile
    var speaking = false
        private set(value) {
            if (field == value) return
            field = value
            changed()
        }

    /** How far into the text he is, from 0 to 1. Main thread only. */
    val progress: Float get() = player?.let { p -> if (p.isPlaying && p.duration > 0) p.currentPosition / p.duration.toFloat() else 0f } ?: read

    private var read = 0f

    private class Memory(private val bytes: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
            return n
        }

        override fun getSize() = bytes.size.toLong()
        override fun close() {}
    }

    fun say(text: String, wav: ByteArray?) {
        main.post {
            hush()
            speaking = true
            audio.requestAudioFocus(focus)
            if (wav == null || !play(wav, text)) speak(text)
        }
    }

    fun stop() {
        main.post { hush() }
    }

    /** Softer, while someone may be talking over him. The phone's own voice can't be made softer mid-sentence, so it's left be. */
    fun duck(on: Boolean) {
        main.post { player?.setVolume(if (on) DUCKED else 1f, if (on) DUCKED else 1f) }
    }

    private fun hush() {
        turn++
        read = 0f
        pending = null
        player?.release()
        player = null
        if (ttsReady) tts?.stop()
        if (speaking) audio.abandonAudioFocusRequest(focus)
        speaking = false
    }

    private fun over(which: Int) {
        main.post { if (which == turn) hush() }
    }

    private fun play(wav: ByteArray, text: String): Boolean {
        val mine = turn
        val fresh = MediaPlayer()
        return try {
            fresh.setAudioAttributes(looks)
            fresh.setDataSource(Memory(wav))
            fresh.setOnPreparedListener { if (mine == turn) it.start() }
            fresh.setOnCompletionListener { over(mine) }
            fresh.setOnErrorListener { _, _, _ ->
                if (mine == turn) {
                    player?.release()
                    player = null
                    speak(text)
                }
                true
            }
            fresh.prepareAsync()
            player = fresh
            true
        } catch (_: IOException) {
            fresh.release()
            false
        } catch (_: IllegalArgumentException) {
            fresh.release()
            false
        }
    }

    /** Set when the phone's usual voice doesn't know a language that Google's does, such as Hebrew. */
    private var other: String? = null

    private fun speak(text: String) {
        if (text.isBlank()) return hush()
        val engine = tts
        if (engine == null) {
            pending = text
            tts = TextToSpeech(context, { status ->
                main.post {
                    ttsReady = status == TextToSpeech.SUCCESS
                    val waiting = pending
                    pending = null
                    if (ttsReady) {
                        tts?.setAudioAttributes(looks)
                        waiting?.let(::speak)
                    } else {
                        tts?.shutdown()
                        tts = null
                        hush()
                    }
                }
            }, other)
            return
        }
        if (!ttsReady) {
            pending = text
            return
        }
        val mine = turn
        val locale = if (Names.isHebrew(text)) Locale.forLanguageTag("he-IL") else Locale.US
        if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            // Without a voice for the language there's still the text on screen.
            if (other != null || engine.defaultEngine == GOOGLE || engine.engines.none { it.name == GOOGLE }) return hush()
            other = GOOGLE
            engine.shutdown()
            tts = null
            ttsReady = false
            return speak(text)
        }
        val pieces = pieces(text)
        val before = pieces.runningFold(0) { sum, piece -> sum + piece.length }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                val piece = id?.substringAfter(':')?.toIntOrNull() ?: return
                main.post { if (mine == turn) read = (before[piece] + start) / text.length.toFloat() }
            }

            override fun onDone(id: String?) {
                if (id == "$mine:${pieces.lastIndex}") over(mine)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = over(mine)
            override fun onError(id: String?, code: Int) = over(mine)
        })
        pieces.forEachIndexed { i, piece -> engine.speak(piece, TextToSpeech.QUEUE_ADD, null, "$mine:$i") }
    }

    private companion object {
        const val GOOGLE = "com.google.android.tts"
        /** How loud he is while someone may be talking over him. */
        const val DUCKED = 0.18f
    }

    /** The engine takes a few thousand letters at a time. */
    private fun pieces(text: String): List<String> {
        val most = TextToSpeech.getMaxSpeechInputLength() - 100
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > most) {
            val cut = rest.lastIndexOf(' ', most).takeIf { it > 0 } ?: most
            out.add(rest.substring(0, cut))
            rest = rest.substring(cut).trim()
        }
        return out + rest
    }
}
