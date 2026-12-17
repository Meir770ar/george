package app.george.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.george.phone.core.Wav
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/** Records while the button is held: 16 kHz, mono, 16-bit. Nothing is written to disk. */
class Recorder(private val context: Context, private val over: () -> Unit) {
    sealed interface Heard
    class Speech(val wav: ByteArray) : Heard
    data object TooShort : Heard
    data object Silence : Heard

    private class Take {
        @Volatile
        var going = true
        @Volatile
        var wanted = true
    }

    @Volatile
    private var take: Take? = null

    /** The button is held. */
    val busy get() = take != null

    /** From 0 to 1, for drawing. */
    @Volatile
    var level = 0f
        private set

    val allowed get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** `done` is called on the recording thread, once, unless it's cancelled. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(done: (Heard) -> Unit): Boolean {
        if (!allowed || take != null) return false
        val format = AudioFormat.Builder().setSampleRate(Wav.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val least = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION).setAudioFormat(format).setBufferSizeInBytes(maxOf(least, Wav.RATE)).build()
        } catch (_: UnsupportedOperationException) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        val mine = Take().also { take = it }
        Thread({ run(record, mine, done) }, "george-ears").start()
        return true
    }

    private fun run(record: AudioRecord, mine: Take, done: (Heard) -> Unit) {
        val samples = ByteArrayOutputStream()
        val chunk = ByteArray(Wav.RATE / 10)
        var loudest = 0
        try {
            record.startRecording()
            while (mine.going && samples.size() < Wav.MOST_BYTES) {
                val n = record.read(chunk, 0, chunk.size)
                if (n <= 0) break
                samples.write(chunk, 0, n)
                var sum = 0.0
                for (i in 0 until n - 1 step 2) {
                    val s = (chunk[i].toInt() and 0xff) or (chunk[i + 1].toInt() shl 8)
                    loudest = maxOf(loudest, kotlin.math.abs(s))
                    sum += s.toDouble() * s
                }
                level = (sqrt(sum / (n / 2)) / 6_000).coerceIn(0.0, 1.0).toFloat()
            }
            record.stop()
        } catch (_: IllegalStateException) {
            // The microphone was taken away; what was heard so far is judged below.
        } finally {
            record.release()
            level = 0f
            synchronized(this) { if (take === mine) take = null }
            over()
        }
        if (!mine.wanted) return
        done(
            when {
                samples.size() < Wav.RATE * 2 * 4 / 10 -> TooShort
                // Android hands an app it doesn't let listen perfect silence.
                loudest == 0 -> Silence
                else -> Speech(Wav.of(samples.toByteArray()))
            },
        )
    }

    @Synchronized
    fun finish() {
        take?.going = false
    }

    @Synchronized
    fun cancel() {
        take?.let {
            it.wanted = false
            it.going = false
        }
    }
}
