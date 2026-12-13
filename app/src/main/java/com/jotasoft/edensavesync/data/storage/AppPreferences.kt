package com.jotasoft.edensavesync.data.storage

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import com.jotasoft.edensavesync.data.device.DeviceDetector
import com.jotasoft.edensavesync.domain.model.BackgroundSyncMode
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.SyncedRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext context: Context
) {

    companion object {
        const val DEFAULT_GOOGLE_CLIENT_ID =
            "870389828241-vs94oq1dpc02nljfj48m7hn9fm0tru3h.apps.googleusercontent.com"
        const val DEFAULT_GOOGLE_CLIENT_SECRET = ""
        const val OAUTH_REDIRECT_SCHEME =
            "com.googleusercontent.apps.870389828241-vs94oq1dpc02nljfj48m7hn9fm0tru3h"
        const val OAUTH_REDIRECT_URI = "$OAUTH_REDIRECT_SCHEME:/oauth2redirect"

        fun recordKey(console: ConsolePlatform, titleId: String): String {
            val normalized = titleId.trim().uppercase()
            return if (console == ConsolePlatform.SWITCH) {
                normalized
            } else {
                "${console.storageKey}:$normalized"
            }
        }

        fun resolveBackgroundSyncMode(
            storedMode: String?,
            isScheduledSyncEnabled: Boolean,
            lastAutoSyncCheckMs: Long = 0L
        ): BackgroundSyncMode = when (storedMode) {
            BackgroundSyncMode.SCHEDULED.name -> BackgroundSyncMode.SCHEDULED
            BackgroundSyncMode.AUTOMATIC.name -> BackgroundSyncMode.AUTOMATIC
            else -> if (isScheduledSyncEnabled && lastAutoSyncCheckMs <= 0L) {
                BackgroundSyncMode.SCHEDULED
            } else {
                BackgroundSyncMode.AUTOMATIC
            }
        }
    }

    private val prefs = context.getSharedPreferences("eden_save_sync_prefs", Context.MODE_PRIVATE)

    var edenTreeUri: Uri?
        get() = prefs.getString("eden_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("eden_tree_uri", value?.toString()) }
        }

    var peanutsTreeUri: Uri?
        get() = prefs.getString("peanuts_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("peanuts_tree_uri", value?.toString()) }
        }

    var bananaTreeUri: Uri?
        get() = prefs.getString("banana_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("banana_tree_uri", value?.toString()) }
        }

    var asterwakeTreeUri: Uri?
        get() = prefs.getString("asterwake_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("asterwake_tree_uri", value?.toString()) }
        }

    var armsX1TreeUri: Uri?
        get() = prefs.getString("armsx1_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("armsx1_tree_uri", value?.toString()) }
        }

    var armsX2TreeUri: Uri?
        get() = prefs.getString("armsx2_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("armsx2_tree_uri", value?.toString()) }
        }

    var armsX3TreeUri: Uri?
        get() = prefs.getString("armsx3_tree_uri", null)?.toUri()
        set(value) {
            prefs.edit { putString("armsx3_tree_uri", value?.toString()) }
        }

    var deviceName: String
        get() = prefs.getString("device_name", null)
            ?.takeIf { it.isNotBlank() }
            ?: DeviceDetector.detectDefaultDeviceName()
        set(value) {
            prefs.edit { putString("device_name", value.trim()) }
        }

    var googleAccessToken: String
        get() = prefs.getString("google_access_token", "").orEmpty()
        set(value) {
            prefs.edit { putString("google_access_token", value.trim()) }
        }

    var googleRefreshToken: String
        get() = prefs.getString("google_refresh_token", "").orEmpty()
        set(value) {
            prefs.edit { putString("google_refresh_token", value.trim()) }
        }

    var googleClientId: String
        get() = prefs.getString("google_client_id", null)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_GOOGLE_CLIENT_ID
        set(value) {
            prefs.edit { putString("google_client_id", value.trim()) }
        }

    var googleClientSecret: String
        get() = prefs.getString("google_client_secret", null)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_GOOGLE_CLIENT_SECRET
        set(value) {
            prefs.edit { putString("google_client_secret", value.trim()) }
        }

    var googleTokenExpiryMs: Long
        get() = prefs.getLong("google_token_expiry_ms", 0L)
        set(value) {
            prefs.edit { putLong("google_token_expiry_ms", value) }
        }

    var driveFolderId: String
        get() = prefs.getString("drive_folder_id", "").orEmpty()
        set(value) {
            prefs.edit { putString("drive_folder_id", value.trim()) }
        }

    fun getDriveConsoleFolderId(console: ConsolePlatform): String =
        prefs.getString("drive_folder_id_${console.storageKey}", "").orEmpty()

    fun setDriveConsoleFolderId(console: ConsolePlatform, folderId: String) {
        prefs.edit { putString("drive_folder_id_${console.storageKey}", folderId.trim()) }
    }

    fun getCachedCatalogJson(console: ConsolePlatform): String? =
        prefs.getString("cached_catalog_json_${console.storageKey}", null)

    fun setCachedCatalogJson(console: ConsolePlatform, json: String?) {
        prefs.edit { putString("cached_catalog_json_${console.storageKey}", json) }
    }

    var isScheduledSyncEnabled: Boolean
        get() = prefs.getBoolean("is_scheduled_sync_enabled", false)
        set(value) {
            prefs.edit { putBoolean("is_scheduled_sync_enabled", value) }
        }

    var backgroundSyncMode: BackgroundSyncMode
        get() = resolveBackgroundSyncMode(
            storedMode = prefs.getString("background_sync_mode", null),
            isScheduledSyncEnabled = isScheduledSyncEnabled,
            lastAutoSyncCheckMs = lastAutoSyncCheckMs
        )
        set(value) {
            prefs.edit { putString("background_sync_mode", value.name) }
        }

    var lastAutoSyncCheckMs: Long
        get() = prefs.getLong("last_auto_sync_check_ms", 0L)
        set(value) {
            prefs.edit { putLong("last_auto_sync_check_ms", value) }
        }

    var lastAutoErrorSignature: String
        get() = prefs.getString("last_auto_error_signature", "").orEmpty()
        set(value) {
            prefs.edit { putString("last_auto_error_signature", value) }
        }

    var lastAutoErrorNotifiedAtMs: Long
        get() = prefs.getLong("last_auto_error_notified_at_ms", 0L)
        set(value) {
            prefs.edit { putLong("last_auto_error_notified_at_ms", value) }
        }

    fun clearLastAutoErrorNotification() {
        prefs.edit {
            remove("last_auto_error_signature")
                .remove("last_auto_error_notified_at_ms")
        }
    }

    var scheduledSyncHour: Int
        get() = prefs.getInt("scheduled_sync_hour", 4)
        set(value) {
            prefs.edit { putInt("scheduled_sync_hour", value) }
        }

    var scheduledSyncMinute: Int
        get() = prefs.getInt("scheduled_sync_minute", 0)
        set(value) {
            prefs.edit { putInt("scheduled_sync_minute", value) }
        }

    var isScheduledSyncNotificationEnabled: Boolean
        get() = prefs.getBoolean("is_scheduled_sync_notification_enabled", false)
        set(value) {
            prefs.edit { putBoolean("is_scheduled_sync_notification_enabled", value) }
        }

    var lastScheduledSyncDate: String
        get() = prefs.getString("last_scheduled_sync_date", "").orEmpty()
        set(value) {
            prefs.edit { putString("last_scheduled_sync_date", value) }
        }

    val isGoogleDriveConfigured: Boolean
        get() = googleAccessToken.isNotBlank() ||
            (googleRefreshToken.isNotBlank() && googleClientId.isNotBlank())

    fun clearGoogleDriveAuth() {
        prefs.edit {
            remove("google_access_token")
                .remove("google_refresh_token")
                .remove("google_token_expiry_ms")
                .remove("drive_folder_id")
            ConsolePlatform.entries.forEach { console ->
                remove("drive_folder_id_${console.storageKey}")
            }
        }
    }

    fun getCustomGameNames(): Map<String, String> {
        val raw = prefs.getString("custom_game_names_json", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { k ->
                    val normalizedKey = if (k.contains(':')) {
                        val prefix = k.substringBefore(':').lowercase()
                        val id = k.substringAfter(':').uppercase()
                        if (prefix == ConsolePlatform.SWITCH.storageKey) id else "$prefix:$id"
                    } else {
                        k.uppercase()
                    }
                    put(normalizedKey, obj.optString(k, ""))
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun setCustomGameName(
        titleId: String,
        customName: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ) {
        val current = getCustomGameNames().toMutableMap()
        val key = recordKey(console, titleId)
        if (customName.isBlank()) {
            current.remove(key)
        } else {
            current[key] = customName.trim()
        }
        prefs.edit { putString("custom_game_names_json", JSONObject(current as Map<*, *>).toString()) }
    }

    fun recordSyncedTitle(
        titleId: String,
        contentHash: String,
        remoteTimestampMs: Long,
        localTimestampAtSyncMs: Long,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ) {
        val key = recordKey(console, titleId)
        val normalized = titleId.trim().uppercase()
        val all = getSyncedRecords().toMutableMap()
        all[key] = SyncedRecord(
            titleId = normalized,
            contentHash = contentHash,
            remoteTimestampMs = remoteTimestampMs,
            localTimestampAtSyncMs = localTimestampAtSyncMs,
            console = console
        )
        val root = JSONObject()
        all.forEach { (k, v) ->
            root.put(
                k,
                JSONObject().apply {
                    put("contentHash", v.contentHash)
                    put("remoteTimestampMs", v.remoteTimestampMs)
                    put("localTimestampAtSyncMs", v.localTimestampAtSyncMs)
                    put("console", v.console.storageKey)
                }
            )
        }
        prefs.edit { putString("synced_records_json", root.toString()) }
    }

    fun getSyncedRecords(): Map<String, SyncedRecord> {
        val raw = prefs.getString("synced_records_json", null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                root.keys().forEach { k ->
                    val item = root.optJSONObject(k) ?: return@forEach
                    val parsedConsole = if (k.contains(':')) {
                        ConsolePlatform.fromStorageKey(k.substringBefore(':'))
                            ?: ConsolePlatform.fromStorageKey(item.optString("console", ""))
                            ?: ConsolePlatform.SWITCH
                    } else {
                        ConsolePlatform.fromStorageKey(item.optString("console", ""))
                            ?: ConsolePlatform.SWITCH
                    }
                    val normalizedTitleId = if (k.contains(':')) {
                        k.substringAfter(':').uppercase()
                    } else {
                        k.uppercase()
                    }
                    val normalizedKey = recordKey(parsedConsole, normalizedTitleId)
                    put(
                        normalizedKey,
                        SyncedRecord(
                            titleId = normalizedTitleId,
                            contentHash = item.optString("contentHash", ""),
                            remoteTimestampMs = item.optLong("remoteTimestampMs", 0L),
                            localTimestampAtSyncMs = item.optLong("localTimestampAtSyncMs", 0L),
                            console = parsedConsole
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }
}
