package com.hebi.quickcut.media

/** AAC-LC with 1024 samples per packet. Compare against the entire output,
 * so rounding each source length to milliseconds cannot accumulate drift. */
internal class JoinAudioClock(private val rate: Int) {
    init { require(rate == 44_100 || rate == 48_000) }

    fun nearestPacket(timeUs: Long): Long =
        (timeUs * rate + 512_000_000L) / 1_024_000_000L

    fun matches(packet: Long, timeUs: Long): Boolean =
        packet >= 0 && timeUs >= 0 &&
            kotlin.math.abs(packet * 1_024_000_000L / rate - timeUs) <= 1_000L
}
