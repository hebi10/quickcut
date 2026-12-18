package com.hebi.quickcut.editor

import android.content.Context
import android.util.AtomicFile
import com.hebi.quickcut.export.DamagedJournal
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/** A durable output handle and validation contract. Never stores original-deletion consent. */
class SingleExportStore internal constructor(
    private val base: File,
    private val file: AtomicFile = AtomicFile(base),
) : SingleExportJournal {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "quickcut_single_export_v1.json"))

    @Synchronized
    fun hasRecord(): Boolean {
        val directory = base.parentFile
        if (directory == null || !directory.isDirectory || !directory.canRead()) return true
        return listOf(base, File(base.path + ".bak"), File(base.path + ".new")).any { it.exists() }
    }

    @Synchronized
    override fun load(): SingleExportSnapshot? {
        if (!hasRecord()) return null
        // A failed or corrupt read is not absence: the caller must keep retry blocked.
        val temporary = loneTemporaryFile()
        if (temporary != null) {
            // A complete URI is still a recovery handle. A first write without a
            // handle may only be set aside with explicit confirmation.
            return decode(temporary.readText()).also { require(it.outputUri != null) }
        }
        return decode(file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    private fun decode(text: String): SingleExportSnapshot {
        val data = JSONObject(text)
        require(data.getInt("schemaVersion") == 1)
        require(listOf("outputUri", "expectedDurationMs", "expectedDurationUs", "expectedAudio", "expectedDateMs").all(data::has))
        return SingleExportSnapshot(
            outputUri = if (data.isNull("outputUri")) null else data.getString("outputUri"),
            expectedDurationMs = data.getLong("expectedDurationMs"),
            expectedAudio = data.getBoolean("expectedAudio"),
            expectedDateMs = if (data.isNull("expectedDateMs")) null else data.getLong("expectedDateMs"),
            expectedDurationUs = data.getLong("expectedDurationUs"),
        )
    }

    private fun encode(snapshot: SingleExportSnapshot) = JSONObject().apply {
        put("schemaVersion", 1)
        put("outputUri", snapshot.outputUri ?: JSONObject.NULL)
        put("expectedDurationMs", snapshot.expectedDurationMs)
        put("expectedDurationUs", snapshot.expectedDurationUs)
        put("expectedAudio", snapshot.expectedAudio)
        put("expectedDateMs", snapshot.expectedDateMs ?: JSONObject.NULL)
    }.toString()

    private fun loneTemporaryFile(): File? {
        val temp = File(base.path + ".new")
        if (!temp.isFile || !temp.canRead() || temp.length() > 4096L) return null
        val entries = base.parentFile?.list() ?: return null
        return temp.takeIf { temp.name in entries && base.name !in entries && base.name + ".bak" !in entries }
    }

    // The first journal write must complete before allocating a gallery row.
    // Accept only an exact prefix up to the null handle, or an intact first record.
    private fun interruptedFirstWrite(): File? {
        val temp = loneTemporaryFile() ?: return null
        val raw = temp.readText()
        if ("{\"schemaVersion\":1,\"outputUri\":null,".startsWith(raw)) return temp
        val snapshot = decode(raw)
        return temp.takeIf { snapshot.outputUri == null && raw == encode(snapshot) }
    }

    @Synchronized
    internal fun canSetAsideFirstWrite() = runCatching { interruptedFirstWrite() != null }.getOrDefault(false)

    @Synchronized
    internal fun damagedJournal(): DamagedJournal? =
        if (canSetAsideFirstWrite()) null else DamagedJournal.inspect(base, ::decode)

    @Synchronized
    internal fun archiveDamagedJournal(candidate: DamagedJournal) = candidate.archive(base, ::decode)

    @Synchronized
    internal fun setAsideFirstWrite(): File {
        val temp = checkNotNull(interruptedFirstWrite())
        val archive = File(base.path + ".interrupted-" + UUID.randomUUID())
        check(!archive.exists() && temp.renameTo(archive))
        return archive
    }

    @Synchronized
    override fun save(snapshot: SingleExportSnapshot) {
        val data = encode(snapshot)
        val stream = file.startWrite()
        try {
            stream.write(data.toByteArray(Charsets.UTF_8))
            // AtomicFile logs some sync/rename failures instead of throwing.
            // A writer may continue only after the exact new URI is committed.
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
        // Readback can restore the .bak on older Android releases. A second
        // failWrite would then delete the restored committed record.
        if (!base.isFile || load() != snapshot) throw IOException("저장 상태 기록을 확인하지 못했습니다.")
    }

    @Synchronized
    override fun clear() {
        file.delete()
        // API 29's AtomicFile does not know about a newer implementation's .new.
        listOf(File(base.path + ".bak"), File(base.path + ".new")).forEach { it.delete() }
        if (hasRecord()) throw IOException("이전 저장 기록을 정리하지 못했습니다.")
    }
}
