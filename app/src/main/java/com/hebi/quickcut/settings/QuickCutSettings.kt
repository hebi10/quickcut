package com.hebi.quickcut.settings

import android.content.Context
import com.hebi.quickcut.batch.BatchClipMode
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.media.SaveDateMode
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

enum class QuickCutThemeMode { SYSTEM, LIGHT, DARK }

data class QuickTrimSettings(
    val leadingMs: Long = 4_000L,
    val trailingMs: Long = 0L,
    val muteAudio: Boolean = false,
)

data class BatchDraftSettings(
    val name: String = "앞뒤 3초 자르기",
    val mode: BatchClipMode = BatchClipMode.REMOVE_EDGES,
    val leadingMs: Long = 3_000L,
    val trailingMs: Long = 3_000L,
    val muteAudio: Boolean = false,
    val selectedTemplateId: String? = null,
)

/**
 * Last-used preferences. The UI confirms destructive original handling before saving it.
 * Named batch templates remain in the existing TemplateStore.
 */
class QuickCutSettings(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "quickcut_last_settings_v1", Context.MODE_PRIVATE,
    )

    fun automaticUpdatesEnabled(): Boolean = preferences.getBoolean("check_production_updates", true)

    fun setAutomaticUpdatesEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("check_production_updates", enabled).apply()
    }

    internal fun nextUpdateCheckAt(): Long = preferences.getLong("next_update_check_at", 0L)

    internal fun scheduleNextUpdateCheck(at: Long) {
        preferences.edit().putLong("next_update_check_at", at).apply()
    }

    fun loadThemeMode(): QuickCutThemeMode = runCatching {
        QuickCutThemeMode.valueOf(
            preferences.getString("theme_mode", QuickCutThemeMode.SYSTEM.name)
                ?: QuickCutThemeMode.SYSTEM.name,
        )
    }.getOrDefault(QuickCutThemeMode.SYSTEM)

    fun saveThemeMode(mode: QuickCutThemeMode) {
        preferences.edit().putString("theme_mode", mode.name).apply()
    }

    fun observeThemeMode(): Flow<QuickCutThemeMode> = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "theme_mode") trySend(loadThemeMode())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(loadThemeMode())
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun loadQuick(): QuickTrimSettings = QuickTrimSettings(
        leadingMs = preferences.getLong("quick_leading", 4_000L).coerceIn(0L, 86_400_000L),
        trailingMs = preferences.getLong("quick_trailing", 0L).coerceIn(0L, 86_400_000L),
        muteAudio = preferences.getBoolean("quick_mute", false),
    )

    fun saveQuick(value: QuickTrimSettings) {
        preferences.edit()
            .putLong("quick_leading", value.leadingMs.coerceIn(0L, 86_400_000L))
            .putLong("quick_trailing", value.trailingMs.coerceIn(0L, 86_400_000L))
            .putBoolean("quick_mute", value.muteAudio)
            .apply()
    }

    fun loadSaveDate(): SaveDateMode = runCatching {
        SaveDateMode.valueOf(
            preferences.getString("save_date_mode", SaveDateMode.ORIGINAL.name)!!
        )
    }.getOrDefault(SaveDateMode.ORIGINAL)

    fun saveSaveDate(mode: SaveDateMode) {
        preferences.edit().putString("save_date_mode", mode.name).apply()
    }

    fun loadOriginalAction(): OriginalAction = runCatching {
        OriginalAction.valueOf(preferences.getString("original_action", OriginalAction.KEEP.name)!!)
    }.getOrDefault(OriginalAction.KEEP)

    /** Call only after activation confirmation, or to immediately disable the preference. */
    fun saveOriginalAction(action: OriginalAction) {
        preferences.edit().putString("original_action", action.name).apply()
    }

    /** Both editors observe one preference without changing an active export's choice. */
    fun observeOriginalAction(): Flow<OriginalAction> = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "original_action") trySend(loadOriginalAction())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(loadOriginalAction())
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun loadBatch(): BatchDraftSettings = BatchDraftSettings(
        name = preferences.getString("batch_name", "앞뒤 3초 자르기")
            ?.take(40)?.takeIf { it.isNotBlank() } ?: "앞뒤 3초 자르기",
        mode = runCatching {
            BatchClipMode.valueOf(
                preferences.getString("batch_mode", BatchClipMode.REMOVE_EDGES.name)!!
            )
        }.getOrDefault(BatchClipMode.REMOVE_EDGES),
        leadingMs = preferences.getLong("batch_leading", 3_000L).coerceIn(0L, 7_200_000L),
        trailingMs = preferences.getLong("batch_trailing", 3_000L).coerceIn(0L, 7_200_000L),
        muteAudio = preferences.getBoolean("batch_mute", false),
        selectedTemplateId = preferences.getString("batch_template_id", null),
    )

    fun saveBatch(value: BatchDraftSettings) {
        preferences.edit()
            .putString("batch_name", value.name.take(40))
            .putString("batch_mode", value.mode.name)
            .putLong("batch_leading", value.leadingMs.coerceIn(0L, 7_200_000L))
            .putLong("batch_trailing", value.trailingMs.coerceIn(0L, 7_200_000L))
            .putBoolean("batch_mute", value.muteAudio)
            .apply {
                if (value.selectedTemplateId == null) remove("batch_template_id")
                else putString("batch_template_id", value.selectedTemplateId)
            }
            .apply()
    }
}
