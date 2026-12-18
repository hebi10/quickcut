package com.hebi.quickcut.export

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/** A confirmation is valid only for the exact unreadable record the user reviewed. */
internal class DamagedJournal private constructor(
    private val source: File,
    private val digest: ByteArray,
) {
    companion object {
        // Call under the store lock. Reading a file must succeed before decoding:
        // permission errors and storage failures are not evidence of corrupt data.
        fun inspect(base: File, decode: (String) -> Any): DamagedJournal? {
            try {
                val names = base.parentFile?.list()?.toSet() ?: return null
                if (base.name + ".bak" in names) return null
                val file = listOf(base, File(base.path + ".new")).singleOrNull { it.name in names }
                    ?: return null
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) return null
                val bytes = file.readBytes()
                val text = bytes.toString(Charsets.UTF_8)
                try {
                    val data = JSONObject(text)
                    if (data.has("schemaVersion") && data.optInt("schemaVersion") != 1) return null
                    decode(text)
                    return null // Includes valid records with unresolved MediaStore ownership.
                } catch (error: Exception) {
                    if (error !is JSONException && error !is IllegalArgumentException &&
                        error !is ArithmeticException) return null
                }
                return DamagedJournal(file, MessageDigest.getInstance("SHA-256").digest(bytes))
            } catch (_: Exception) {
                return null
            }
        }
    }

    /** Only the private record moves. No gallery or source URI is queried or modified. */
    fun archive(base: File, decode: (String) -> Any) {
        val current = checkNotNull(inspect(base, decode))
        check(source == current.source && digest.contentEquals(current.digest))
        val archive = File(base.path + ".damaged-" + UUID.randomUUID())
        check(!archive.exists() && source.renameTo(archive))
    }
}
