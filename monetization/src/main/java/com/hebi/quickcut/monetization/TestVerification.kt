package com.hebi.quickcut.monetization

import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Supplied by the trusted host after test-user authentication. The session endpoint
 * binds the 64 hex digit pseudonym to the same user; the POST body cannot override it.
 * No Publisher credential, default endpoint, or production switch lives on Android.
 */
class TestVerification(
    endpoint: String,
    internal val account: String,
    private val sessionBearer: suspend () -> String,
) {
    private val url = URL(endpoint)

    init {
        val uri = endpoint.toUri()
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null)
        require(uri.query == null && uri.fragment == null)
        require(account.matches(Regex("[a-f0-9]{64}")))
    }

    internal suspend fun check(receipt: Evidence): Access = withContext(Dispatchers.IO) {
        try {
            val session = sessionBearer()
            if (session.isBlank() || session.any { it.isWhitespace() }) return@withContext Access.Unknown
            val request = url.openConnection() as HttpsURLConnection
            try {
                request.apply {
                    instanceFollowRedirects = false
                    useCaches = false
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer " + session)
                    setRequestProperty("Content-Type", "application/json")
                }
                val body = JSONObject().put("purchaseToken", receipt.token)
                    .put("product", receipt.product).toString()
                request.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (request.responseCode != 200) return@withContext Access.Unknown
                val bytes = request.inputStream.use { input ->
                    val buffer = ByteArray(4097)
                    var used = 0
                    while (used < buffer.size) {
                        val n = input.read(buffer, used, buffer.size - used)
                        if (n < 0) break
                        used += n
                    }
                    if (used == buffer.size) return@withContext Access.Unknown
                    String(buffer, 0, used, Charsets.UTF_8)
                }
                parseVerification(bytes, receipt.product)
            } finally {
                request.disconnect()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // A session refresh, HTTP or parsing failure never means "free".
            Access.Unknown
        }
    }
}

internal fun parseVerification(body: String, product: String): Access {
    return try {
        val value = JSONObject(body)
        when (value.getString("status")) {
            "free" -> Access.Free
            "lifetime" -> if (product == PERMANENT) Access.Lifetime(false) else Access.Unknown
            "verified" -> {
                if (product != PRODUCT) return Access.Unknown
                val plan = Plan.entries.singleOrNull { it != Plan.LIFETIME && it.id == value.getString("plan") }
                    ?: return Access.Unknown
                val expiry = value.get("expiresMs")
                val renewing = value.get("renewing")
                if (expiry !is Long || renewing !is Boolean) return Access.Unknown
                Access.Verified(plan, expiry, renewing)
            }
            else -> Access.Unknown
        }
    } catch (_: JSONException) {
        Access.Unknown
    }
}
