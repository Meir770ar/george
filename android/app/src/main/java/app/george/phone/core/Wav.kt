package app.george.phone.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    const val RATE = 16_000
    /** Two minutes. As base64 that's 5 MB, within what one message may hold. */
    const val MOST_BYTES = RATE * 2 * 120

    fun of(samples: ShortArray): ByteArray = of(ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples) }.array())

    /** 16 kHz, mono, 16-bit samples, with the header that says so. */
    fun of(samples: ByteArray): ByteArray = ByteBuffer.allocate(44 + samples.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt(36 + samples.size)
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(RATE)
        putInt(RATE * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray())
        putInt(samples.size)
        put(samples)
    }.array()
}
