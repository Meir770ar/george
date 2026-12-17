package app.george.phone.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Cuts a stream of sound, 16 kHz and one channel, into utterances by its loudness. Rooms and
 * microphones differ a great deal in how loud they are, so speech is told from the background
 * that's there at the time. The same as the computer's own `ear.rs`.
 *
 * All that it ever holds is the last moment, or the utterance that's being said.
 */
class Cutter {
    sealed interface News {
        data object Start : News
        /** A pause, with everything said so far: in case it's the end, it can be written down already. */
        class Pause(val samples: ShortArray) : News
        /** It went on after all. */
        data object More : News
        /** Over. The sound comes along only if it isn't what the last pause had. */
        class End(val samples: ShortArray?) : News
        /** It wasn't speech. */
        data object Nothing : News
    }

    private class Utterance(before: ShortArray, size: Int) {
        var samples = ShortArray(max(size * 4, RATE)).also { before.copyInto(it, 0, 0, size) }
        var size = size
        var loudMs = 5 * FRAME_MS
        var quietMs = 0
        var peak = 0f
        var paused = false

        fun add(frame: ShortArray) {
            if (size + frame.size > samples.size) samples = samples.copyOf(samples.size * 2)
            frame.copyInto(samples, size)
            size += frame.size
        }

        fun all() = samples.copyOf(size)
    }

    private val frame = ShortArray(FRAME)
    private var filled = 0
    private val before = ShortArray(BEFORE)
    private var kept = 0
    /** Which of the last frames were loud. */
    private val recent = ArrayDeque<Boolean>()
    private var floor = 0.004f
    private var now: Utterance? = null

    /** Somebody is talking. */
    val hearing get() = now != null

    fun push(samples: ShortArray, count: Int = samples.size, awake: Boolean): List<News> {
        val news = ArrayList<News>()
        for (i in 0 until count) {
            frame[filled++] = samples[i]
            if (filled == FRAME) {
                filled = 0
                take(awake, news)
            }
        }
        return news
    }

    /** As if nothing had been heard: the microphone was somebody else's meanwhile. */
    fun reset() {
        filled = 0
        kept = 0
        recent.clear()
        now = null
    }

    private fun take(awake: Boolean, news: MutableList<News>) {
        val level = level(frame)
        // The background: found at once when it falls, and followed slowly when it rises,
        // so that music left on becomes part of it and a sentence doesn't.
        floor = max(if (level < floor) floor + (level - floor) * 0.25f else min(floor * 1.0035f, level), 0.0003f)
        val loud = level > floor * 3f + 0.002f
        recent.addLast(loud)
        if (recent.size > 8) recent.removeFirst()
        val one = now
        if (one == null) {
            keep()
            if (recent.count { it } >= 5) {
                now = Utterance(before, kept).apply { peak = level }
                kept = 0
                news.add(News.Start)
            }
            return
        }
        one.add(frame)
        one.peak = max(one.peak, level)
        if (loud && level > one.peak * 0.12f) {
            one.loudMs += FRAME_MS
            one.quietMs = 0
            if (one.paused) {
                one.paused = false
                news.add(News.More)
            }
        } else {
            one.quietMs += FRAME_MS
        }
        val spoke = one.loudMs >= LEAST_MS
        if (spoke && !one.paused && one.quietMs >= PAUSE_MS) {
            one.paused = true
            news.add(News.Pause(one.all()))
        }
        if (one.quietMs >= (if (awake) END_AWAKE_MS else END_ASLEEP_MS) || one.size >= (if (awake) MOST_AWAKE else MOST_ASLEEP)) {
            now = null
            recent.clear()
            news.add(if (!spoke) News.Nothing else News.End(if (one.paused) null else one.all()))
        }
    }

    /** The last moment before anyone talks. */
    private fun keep() {
        if (kept + FRAME > BEFORE) {
            before.copyInto(before, 0, FRAME, kept)
            kept -= FRAME
        }
        frame.copyInto(before, kept)
        kept += FRAME
    }

    companion object {
        const val RATE = Wav.RATE
        private const val FRAME_MS = 20
        private const val FRAME = RATE * FRAME_MS / 1000
        /** Kept from before it was clear that someone is talking, so the first sound isn't lost. */
        private const val BEFORE = RATE * 4 / 10
        private const val PAUSE_MS = 320
        /** In a conversation people stop to think. */
        private const val END_ASLEEP_MS = 450
        private const val END_AWAKE_MS = 850
        /** Less talking than this is a cough or a door. */
        private const val LEAST_MS = 180
        /** Asleep, only the start matters: that's where the name is. */
        private const val MOST_ASLEEP = RATE * 8
        private const val MOST_AWAKE = RATE * 60

        fun level(samples: ShortArray): Float {
            var sum = 0.0
            for (s in samples) sum += s.toDouble() * s
            return (sqrt(sum / max(samples.size, 1)) / Short.MAX_VALUE).toFloat()
        }
    }
}
