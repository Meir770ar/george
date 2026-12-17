package app.george.phone.core

import org.json.JSONObject

/**
 * Talking to George with no button held. He waits for his name; once it's said he listens on,
 * also while he works or talks, until it has been quiet for a while or he's sent off.
 *
 * What was said is written down by the computer, which says whether it was for him at all.
 * Nothing it says starts anything here unless it answers what was just heard.
 *
 * `now` counts milliseconds and never goes back.
 */
class Talk(private val now: () -> Long, private val send: (JSONObject) -> Boolean, private val then: Then) {
    interface Then {
        /** He's listening, or waiting for his name again. */
        fun awake(on: Boolean)
        /** Said to him: the same as if it was typed here. */
        fun request(text: String)
        fun stop()
        /** Quiet: somebody is talking to him. */
        fun hush()
        /** Softer while it isn't known yet whether it's him being talked to, or louder again. */
        fun duck(on: Boolean)
        /** He's working, or talking. */
        fun busy(): Boolean
        fun speaking(): Boolean
        /** The question on screen, if there's one. */
        fun asking(): Question?
        fun answer(question: Question, yes: Boolean)
        /** The computer has nothing of its own to listen with. */
        fun cannot()
    }

    /** What was sent to be written down. */
    private class Heard(val id: String, val question: Question?) {
        var made: JSONObject? = null
        var over = false
    }

    private var awake = false
    private var hearing = false
    /** He was saying something at some moment of this utterance, so it may be himself that's heard. */
    private var overHim = false
    private var waiting: Heard? = null
    /** Sent off in the middle of a sentence: the rest of it isn't for him either. */
    private var dropped = false
    private var count = 0
    private var quietFrom = now()

    val isAwake: Boolean @Synchronized get() = awake
    val isHearing: Boolean @Synchronized get() = hearing && !dropped

    @Synchronized
    fun hear(news: Cutter.News) {
        if (then.speaking()) overHim = true
        if (news is Cutter.News.Start) dropped = false
        if (dropped) return
        when (news) {
            Cutter.News.Start -> {
                hearing = true
                overHim = then.speaking()
                // In a conversation, someone may be talking over him: he lowers his voice at once.
                if (awake && overHim) duck(true)
                waiting = null
                quietFrom = now()
            }
            is Cutter.News.Pause -> write(news.samples)
            // What's written down by now isn't all of it.
            Cutter.News.More -> waiting = null
            is Cutter.News.End -> {
                hearing = false
                quietFrom = now()
                news.samples?.let(::write)
                val it = waiting ?: return
                it.over = true
                if (it.made != null) judge(it)
            }
            Cutter.News.Nothing -> {
                hearing = false
                waiting = null
                duck(false)
            }
        }
    }

    /** His voice was lowered for this, and is put back only if it was. */
    private var ducked = false

    private fun duck(on: Boolean) {
        if (on == ducked) return
        ducked = on
        then.duck(on)
    }

    private fun write(samples: ShortArray) {
        val fresh = Heard("h${++count}", then.asking())
        waiting = fresh
        val message = JSONObject().put("t", "hear").put("id", fresh.id).put("wav", Proof.encode(Wav.of(samples)))
            .put("awake", awake).put("speaking", overHim).put("asking", fresh.question != null)
        if (!send(message)) waiting = null
    }

    /** What the computer made of it. Of anything but the last thing heard it doesn't matter any more. */
    @Synchronized
    fun made(message: JSONObject) {
        val it = waiting?.takeIf { it.id == message.optString("id") && it.made == null } ?: return
        it.made = message
        val how = message.optString("as")
        if (how == "cannot") {
            reset()
            return then.cannot()
        }
        // It's for him, whatever it turns out to be in the end: that needn't wait for the end.
        if (how in listOf("wake", "request", "stop", "bye", "yes", "no")) {
            wake()
            ducked = false
            if (then.speaking()) then.hush()
        } else if (it.over) {
            // It wasn't for him, or it was his own voice coming back.
            duck(false)
        }
        if (it.over) judge(it)
    }

    private fun judge(it: Heard) {
        waiting = null
        val made = it.made ?: return
        when (made.optString("as")) {
            "request" -> made.optString("text").trim().take(MOST).takeIf { text -> text.isNotEmpty() }?.let(then::request)
            "stop" -> then.stop()
            "bye" -> doze()
            "yes", "no" -> {
                val yes = made.optString("as") == "yes"
                // The very question that was up when it was said. Money and deletions aren't
                // agreed to this way at all: anyone in the room may be talking.
                val question = it.question ?: return
                if (then.asking()?.id != question.id || (yes && question.strict)) return
                then.answer(question, yes)
            }
        }
    }

    private fun wake() {
        quietFrom = now()
        if (awake) return
        awake = true
        then.awake(true)
    }

    private fun doze() {
        if (!awake) return
        awake = false
        then.awake(false)
    }

    /** Every now and then: a conversation is over when nothing was said, done or spoken for a while. */
    @Synchronized
    fun tick() {
        if (!awake) return
        if (hearing || waiting != null && now() - quietFrom < LOST_MS || then.busy() || then.speaking() || then.asking() != null) {
            if (waiting == null) quietFrom = now()
            return
        }
        if (now() - quietFrom >= DOZE_MS) doze()
    }

    /** The microphone was taken away, or the connection: whatever was being said is over. */
    @Synchronized
    fun reset() {
        hearing = false
        waiting = null
        doze()
    }

    /** Sent off by hand: back to waiting for his name, and whatever was being said is dropped. */
    @Synchronized
    fun dismiss() {
        dropped = hearing
        reset()
    }

    /** The pill is held: that's how he's being talked to now. The conversation stays. */
    @Synchronized
    fun giveWay() {
        hearing = false
        waiting = null
        quietFrom = now()
    }

    companion object {
        const val DOZE_MS = 20_000L
        /** A computer that hasn't written it down by now isn't going to. */
        const val LOST_MS = 30_000L
        private const val MOST = 4_000
    }
}
