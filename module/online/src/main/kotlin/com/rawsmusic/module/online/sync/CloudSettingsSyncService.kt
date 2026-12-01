package com.rawsmusic.module.online.sync

import android.content.Context
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.rawsmusic.core.common.source.RawSourceQuality
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.data.source.ResolveStrategy
import com.rawsmusic.module.data.source.SourcePlatformBindingStore
import com.rawsmusic.module.data.source.SourcePlatformBindingsSnapshot
import com.rawsmusic.module.data.source.playback.MusicSourcePlaybackController

/** 设置云同步本地快照。 */
data class CloudSettingsPayload(
    val preferredQuality: String,
    val resolveStrategyId: String,
    val preloadNextSongEnabled: Boolean,
    val platformBindings: SourcePlatformBindingsSnapshot,
)

/** 设置上传结果摘要。 */
data class CloudSettingsUploadSummary(
    val artistBindingCount: Int,
    val songBindingCount: Int,
    val updatedAt: Long,
)

/** 设置恢复结果摘要。 */
data class CloudSettingsRestoreSummary(
    val preferredQuality: String,
    val artistBindingCount: Int,
    val songBindingCount: Int,
    val updatedAt: Long,
)

/**
 * 寻源偏好与歌手/单曲寻源平台绑定云同步服务。
 *
 * 复用 `server/orbit` 既有 `/api/settings/sync` 与 `/api/settings/pull`，无需改动后端。
 */
object CloudSettingsSyncService {

    private const val SETTINGS_SCHEMA_VERSION = 1

    fun captureCurrentPayload(): CloudSettingsPayload = CloudSettingsPayload(
        preferredQuality = AppPreferences.Source.preferredQuality,
        resolveStrategyId = AppPreferences.Source.resolveStrategy.id,
        preloadNextSongEnabled = AppPreferences.Source.preloadNextSongEnabled,
        platformBindings = SourcePlatformBindingStore.bindings.value,
    )

    fun encodePayload(payload: CloudSettingsPayload): String = JsonObject().apply {
        addProperty("version", SETTINGS_SCHEMA_VERSION)
        addProperty("preferredQuality", payload.preferredQuality)
        addProperty("resolveStrategy", payload.resolveStrategyId)
        addProperty("preloadNextSongEnabled", payload.preloadNextSongEnabled)
        add(
            "sourcePlatformBindings",
            SourcePlatformBindingStore.encodeSnapshotToJsonObject(payload.platformBindings),
        )
    }.toString()

    fun decodePayload(
        settingsJson: String,
        fallbackPreferredQuality: String = "",
    ): CloudSettingsPayload {
        val root = runCatching {
            if (settingsJson.isBlank()) null
            else JsonParser.parseString(settingsJson).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull()

        val preferredQuality = root?.string("preferredQuality")
            ?.takeIf { it.isNotBlank() }
            ?: fallbackPreferredQuality.trim().ifBlank { AppPreferences.Source.preferredQuality }
        val resolveStrategyId = root?.string("resolveStrategy")
            ?.takeIf { it.isNotBlank() }
            ?: AppPreferences.Source.resolveStrategy.id
        val preloadEnabled = root?.boolean("preloadNextSongEnabled")
            ?: AppPreferences.Source.preloadNextSongEnabled
        val bindingsObj = root?.get("sourcePlatformBindings")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
        val bindings = SourcePlatformBindingStore.decodeSnapshotFromJsonObject(bindingsObj)

        return CloudSettingsPayload(
            preferredQuality = preferredQuality,
            resolveStrategyId = resolveStrategyId,
            preloadNextSongEnabled = preloadEnabled,
            platformBindings = bindings,
        )
    }

    suspend fun upload(context: Context): CloudSyncResult<CloudSettingsUploadSummary> {
        val payload = captureCurrentPayload()
        val settingsJson = encodePayload(payload)
        return when (
            val result = CloudSyncClient.syncSettings(
                context = context,
                preferredQuality = payload.preferredQuality,
                equalizerPreset = "Default",
                settingsJson = settingsJson,
            )
        ) {
            is CloudSyncResult.Success -> CloudSyncResult.Success(
                data = CloudSettingsUploadSummary(
                    artistBindingCount = payload.platformBindings.artistBindings.size,
                    songBindingCount = payload.platformBindings.songBindings.size,
                    updatedAt = result.data,
                ),
                message = result.message,
            )
            is CloudSyncResult.Failure -> result
        }
    }

    suspend fun restore(
        context: Context,
        mergeBindings: Boolean = false,
    ): CloudSyncResult<CloudSettingsRestoreSummary> {
        return when (val pulled = CloudSyncClient.pullSettings(context)) {
            is CloudSyncResult.Failure -> pulled
            is CloudSyncResult.Success -> {
                val backup = pulled.data
                val payload = decodePayload(
                    settingsJson = backup.settingsJson,
                    fallbackPreferredQuality = backup.preferredQuality,
                )
                applyPayload(payload, mergeBindings = mergeBindings)
                val appliedBindings = SourcePlatformBindingStore.bindings.value
                CloudSyncResult.Success(
                    data = CloudSettingsRestoreSummary(
                        preferredQuality = payload.preferredQuality,
                        artistBindingCount = appliedBindings.artistBindings.size,
                        songBindingCount = appliedBindings.songBindings.size,
                        updatedAt = backup.updatedAt,
                    ),
                    message = pulled.message,
                )
            }
        }
    }

    private fun applyPayload(
        payload: CloudSettingsPayload,
        mergeBindings: Boolean,
    ) {
        val normalizedQuality = when (payload.preferredQuality) {
            "flac24bit", "flac", "320k", "128k" -> payload.preferredQuality
            else -> AppPreferences.Source.preferredQuality
        }
        AppPreferences.Source.preferredQuality = normalizedQuality
        MusicSourcePlaybackController.setPreferredQuality(
            when (normalizedQuality) {
                "flac24bit" -> RawSourceQuality.HiRes
                "flac" -> RawSourceQuality.Lossless
                "320k" -> RawSourceQuality.Super
                else -> RawSourceQuality.Standard
            },
        )
        AppPreferences.Source.resolveStrategy = ResolveStrategy.fromId(payload.resolveStrategyId)
        MusicSourcePlaybackController.setPreloadEnabled(payload.preloadNextSongEnabled)
        SourcePlatformBindingStore.applySnapshot(payload.platformBindings, merge = mergeBindings)
    }

    private fun JsonObject.string(name: String): String =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.let {
            runCatching { it.asString }.getOrNull()
        }?.trim().orEmpty()

    private fun JsonObject.boolean(name: String): Boolean? =
        get(name)?.takeUnless(JsonElement::isJsonNull)?.let {
            runCatching { it.asBoolean }.getOrNull()
        }
}
