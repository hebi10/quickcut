package com.hebi.quickcut.update

import java.io.IOException
import java.io.InputStream

private const val MAX_RECORD_BYTES = 128
private val published = Regex(
    """com\.hebi\.quickcut production published-full ([1-9][0-9]{0,9}) ([0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})""",
)

internal sealed interface ProductionUpdate {
    data class Available(val version: String) : ProductionUpdate
    data object Current : ProductionUpdate
    data object Unavailable : ProductionUpdate
}

/** Bound the decoded body even if Content-Length is absent or inaccurate. */
internal fun readVersionRecord(input: InputStream): String? {
    val bytes = ByteArray(MAX_RECORD_BYTES + 1)
    var count = 0
    while (count < bytes.size) {
        val n = input.read(bytes, count, bytes.size - count)
        if (n < 0) break
        if (n == 0) return null
        count += n
    }
    if (count > MAX_RECORD_BYTES || bytes.any { it < 0 }) return null
    return String(bytes, 0, count, Charsets.US_ASCII)
}

/** Compares the confirmed public release, not the account's Play eligibility. */
internal fun checkProductionUpdate(
    installed: Long,
    fromPlay: Boolean,
    fetch: () -> String?,
): ProductionUpdate {
    if (!fromPlay || installed <= 0) return ProductionUpdate.Unavailable
    val record = try {
        fetch()?.removeSuffix("\n")?.removeSuffix("\r") ?: return ProductionUpdate.Unavailable
    } catch (_: IOException) {
        return ProductionUpdate.Unavailable
    } catch (_: SecurityException) {
        return ProductionUpdate.Unavailable
    }
    val match = published.matchEntire(record) ?: return ProductionUpdate.Unavailable
    val code = match.groupValues[1].toLong()
    if (code > 2_100_000_000L) return ProductionUpdate.Unavailable
    return if (code > installed) ProductionUpdate.Available(match.groupValues[2]) else ProductionUpdate.Current
}
