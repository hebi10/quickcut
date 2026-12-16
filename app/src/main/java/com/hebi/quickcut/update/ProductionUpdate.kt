package com.hebi.quickcut.update

import java.io.IOException
import java.io.InputStream

private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24 * HOUR_MS
private const val MAX_RECORD_BYTES = 128
private const val INACTIVE = "com.hebi.quickcut production inactive"
private val published = Regex(
    """com\.hebi\.quickcut production published-full ([1-9][0-9]{0,9}) ([0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})""",
)

internal data class UpdateCheckResult(val version: String?, val nextCheckAt: Long)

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

/** Null means no request was needed. Only a numeric version label can reach the dialog. */
internal fun checkProductionUpdate(
    installed: Long,
    fromPlay: Boolean,
    enabled: Boolean,
    now: Long,
    nextCheckAt: Long,
    fetch: () -> String?,
): UpdateCheckResult? {
    if (!enabled || !fromPlay || installed <= 0) return null
    // A clock change must not silence future updates permanently.
    if (nextCheckAt > now && nextCheckAt - now <= DAY_MS) return null
    val retry = UpdateCheckResult(null, now + HOUR_MS)
    val record = try {
        fetch()?.removeSuffix("\n")?.removeSuffix("\r") ?: return retry
    } catch (_: IOException) {
        return retry
    } catch (_: SecurityException) {
        return retry
    }
    if (record == INACTIVE) return UpdateCheckResult(null, now + DAY_MS)
    val match = published.matchEntire(record) ?: return retry
    val code = match.groupValues[1].toIntOrNull() ?: return retry
    return UpdateCheckResult(match.groupValues[2].takeIf { code > installed }, now + DAY_MS)
}
