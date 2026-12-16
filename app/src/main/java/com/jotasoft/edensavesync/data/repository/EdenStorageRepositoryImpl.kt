package com.jotasoft.edensavesync.data.repository

import android.net.Uri
import androidx.core.net.toUri
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.data.storage.EdenStorageManager
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileClient
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.domain.model.SyncedRecord
import com.jotasoft.edensavesync.domain.repository.EdenStorageRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

@Singleton
class EdenStorageRepositoryImpl @Inject constructor(
    private val storageManager: EdenStorageManager,
    private val shizukuFileClient: ShizukuFileClient,
    private val prefs: AppPreferences
) : EdenStorageRepository {

    @Volatile
    private var lastScanWarning: String? = null

    override fun isFolderConfigured(): Boolean = getConfiguredSources().isNotEmpty()

    override fun getConfiguredSources(): Set<LocalSaveSource> = buildSet {
        if (prefs.edenTreeUri != null) add(LocalSaveSource.EDEN)
        if (prefs.peanutsTreeUri != null) add(LocalSaveSource.PEANUTS_NATIVE)
        if (prefs.bananaTreeUri != null) add(LocalSaveSource.BANANA_NATIVE)
        if (prefs.asterwakeTreeUri != null) add(LocalSaveSource.ASTERWAKE)
        if (prefs.armsX1TreeUri != null) add(LocalSaveSource.ARMSX1)
        if (prefs.armsX2TreeUri != null) add(LocalSaveSource.ARMSX2)
        if (prefs.armsX3TreeUri != null) add(LocalSaveSource.ARMSX3)
    }

    override fun getFolderUriString(source: LocalSaveSource): String? =
        treeUriFor(source)?.toString()

    override fun setFolderUriString(uriString: String?, source: LocalSaveSource) {
        val parsed = uriString?.takeIf { it.isNotBlank() }?.toUri()
        when (source) {
            LocalSaveSource.EDEN -> prefs.edenTreeUri = parsed
            LocalSaveSource.PEANUTS_NATIVE -> prefs.peanutsTreeUri = parsed
            LocalSaveSource.BANANA_NATIVE -> prefs.bananaTreeUri = parsed
            LocalSaveSource.ASTERWAKE -> prefs.asterwakeTreeUri = parsed
            LocalSaveSource.ARMSX1 -> prefs.armsX1TreeUri = parsed
            LocalSaveSource.ARMSX2 -> prefs.armsX2TreeUri = parsed
            LocalSaveSource.ARMSX3 -> prefs.armsX3TreeUri = parsed
        }
    }

    override fun consumeLastScanWarning(): String? {
        val warning = lastScanWarning
        lastScanWarning = null
        return warning
    }

    override suspend fun scanLocalSaves(): Pair<String, List<LocalSaveGame>> =
        withContext(Dispatchers.IO) {
            val configured = getConfiguredSources()
            if (configured.isEmpty()) {
                lastScanWarning = null
                return@withContext "" to emptyList()
            }

            val outcome = MultiSourceStorageHelper.scanAllSources(
                configuredSources = configured,
                syncedRecords = prefs.getSyncedRecords()
            ) { source ->
                val uri = treeUriFor(source) ?: return@scanAllSources "" to emptyList()
                if (ShizukuFileClient.supportsShizuku(source) && ShizukuFileClient.isShizukuUri(uri)) {
                    "" to shizukuFileClient.scanLocalSaves(source, uri)
                } else {
                    storageManager.scanLocalSaves(uri, source)
                }
            }
            lastScanWarning = outcome.warningMessage
            outcome.edenProfileId to outcome.saves
        }

    override suspend fun scanSingleSave(
        titleId: String,
        console: ConsolePlatform
    ): LocalSaveGame? =
        withContext(Dispatchers.IO) {
            val configured = getConfiguredSources(console)
            if (configured.isEmpty()) return@withContext null

            val candidates = mutableListOf<LocalSaveGame>()
            var scannedCount = 0
            for (source in configured) {
                val uri = treeUriFor(source) ?: continue
                try {
                    val save = if (ShizukuFileClient.supportsShizuku(source) && ShizukuFileClient.isShizukuUri(uri)) {
                        shizukuFileClient.scanSingleSave(titleId, source, uri)
                    } else {
                        storageManager.scanSingleTitleSave(uri, titleId, source)
                    }
                    scannedCount++
                    if (save != null) candidates.add(save)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
            val recordKey = AppPreferences.recordKey(console, titleId)
            SaveReconciler.selectLatestLocalSave(
                candidates = candidates,
                configuredSourceCount = scannedCount.coerceAtLeast(1),
                syncedRecord = prefs.getSyncedRecords()[recordKey]
            )
        }

    override suspend fun exportSaveToZip(
        titleId: String,
        destZipFile: File,
        preferredSource: LocalSaveSource?,
        console: ConsolePlatform
    ): Boolean = withContext(Dispatchers.IO) {
        val targetConsole = preferredSource?.console ?: console
        val configured = getConfiguredSources(targetConsole)
        if (configured.isEmpty()) return@withContext false

        val orderedSources = buildList {
            if (preferredSource != null && preferredSource in configured) {
                add(preferredSource)
            }
            configured.filterTo(this) { it != preferredSource }
        }

        for (source in orderedSources) {
            val uri = treeUriFor(source) ?: continue
            val exported = try {
                if (ShizukuFileClient.supportsShizuku(source) && ShizukuFileClient.isShizukuUri(uri)) {
                    shizukuFileClient.exportSaveToZip(titleId, destZipFile, source, uri)
                } else {
                    storageManager.exportTitleSaveToZip(uri, titleId, destZipFile, source)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            }
            if (exported) return@withContext true
        }
        false
    }

    override suspend fun importSaveFromZip(
        titleId: String,
        srcZipFile: File,
        targets: Set<LocalSaveSource>,
        console: ConsolePlatform
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val scopedTargets = targets.filter { it.console == console && treeUriFor(it) != null }
        if (scopedTargets.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("No hay carpetas locales vinculadas para escribir $titleId (${console.driveFolderName})")
            )
        }

        val failedDetails = mutableListOf<String>()
        for (source in scopedTargets) {
            val uri = treeUriFor(source) ?: continue
            val errorMsg = try {
                val ok = if (ShizukuFileClient.supportsShizuku(source) && ShizukuFileClient.isShizukuUri(uri)) {
                    shizukuFileClient.importSaveFromZip(titleId, srcZipFile, source, uri) { backupZip ->
                        storageManager.saveBackupFromZip(titleId, backupZip, source.console)
                    }
                } else {
                    storageManager.importTitleSaveFromZip(uri, titleId, srcZipFile, source)
                }
                if (ok) null else MultiSourceStorageHelper.sourceLabel(source)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                "${MultiSourceStorageHelper.sourceLabel(source)} (${e.message ?: "error de acceso"})"
            }
            if (errorMsg != null) {
                failedDetails.add(errorMsg)
            }
        }

        if (failedDetails.isEmpty()) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException(
                    "No se pudo escribir la partida de $titleId en: ${failedDetails.joinToString(", ")}"
                )
            )
        }
    }

    override suspend fun restoreLatestBackup(
        titleId: String,
        console: ConsolePlatform
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val latestBackup = storageManager.getLatestLocalBackupFile(titleId, console)
                ?: return@withContext Result.failure(
                    IllegalStateException("No existe copia de seguridad local para $titleId")
                )
            importSaveFromZip(
                titleId = titleId,
                srcZipFile = latestBackup,
                targets = getConfiguredSources(console),
                console = console
            )
        }

    override fun getLocalBackupCount(titleId: String, console: ConsolePlatform): Int =
        storageManager.getLocalBackupCount(titleId, console)

    private fun treeUriFor(source: LocalSaveSource): Uri? = when (source) {
        LocalSaveSource.EDEN -> prefs.edenTreeUri
        LocalSaveSource.PEANUTS_NATIVE -> prefs.peanutsTreeUri
        LocalSaveSource.BANANA_NATIVE -> prefs.bananaTreeUri
        LocalSaveSource.ASTERWAKE -> prefs.asterwakeTreeUri
        LocalSaveSource.ARMSX1 -> prefs.armsX1TreeUri
        LocalSaveSource.ARMSX2 -> prefs.armsX2TreeUri
        LocalSaveSource.ARMSX3 -> prefs.armsX3TreeUri
    }
}

internal object MultiSourceStorageHelper {

    data class ScanOutcome(
        val edenProfileId: String,
        val saves: List<LocalSaveGame>,
        val warningMessage: String?
    )

    suspend fun scanAllSources(
        configuredSources: Set<LocalSaveSource>,
        syncedRecords: Map<String, SyncedRecord>,
        scanSource: suspend (LocalSaveSource) -> Pair<String, List<LocalSaveGame>>
    ): ScanOutcome {
        var edenProfileId = ""
        val candidatesByConsoleAndTitle = mutableMapOf<Pair<ConsolePlatform, String>, MutableList<LocalSaveGame>>()
        val warnings = mutableListOf<String>()
        val succeededSourcesByConsole = mutableMapOf<ConsolePlatform, Int>()

        for (source in configuredSources) {
            try {
                val (profileId, saves) = scanSource(source)
                succeededSourcesByConsole[source.console] =
                    (succeededSourcesByConsole[source.console] ?: 0) + 1
                if (source == LocalSaveSource.EDEN && profileId.isNotBlank()) {
                    edenProfileId = profileId
                }
                for (save in saves) {
                    val key = save.console to save.titleId.uppercase()
                    candidatesByConsoleAndTitle.getOrPut(key) { mutableListOf() }.add(save)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val detail = e.message?.takeIf { it.isNotBlank() } ?: "Error"
                warnings.add("${sourceLabel(source)}: $detail")
            }
        }

        val merged = candidatesByConsoleAndTitle.mapNotNull { (consoleAndTitle, candidates) ->
            val (console, titleId) = consoleAndTitle
            val effectiveSourceCount = (succeededSourcesByConsole[console] ?: 1).coerceAtLeast(1)
            val recordKey = AppPreferences.recordKey(console, titleId)
            SaveReconciler.selectLatestLocalSave(
                candidates = candidates,
                configuredSourceCount = effectiveSourceCount,
                syncedRecord = syncedRecords[recordKey]
            )
        }.sortedByDescending { it.lastModifiedMs }

        return ScanOutcome(
            edenProfileId = edenProfileId,
            saves = merged,
            warningMessage = warnings.takeIf { it.isNotEmpty() }?.joinToString(" • ")
        )
    }

    fun sourceLabel(source: LocalSaveSource): String = when (source) {
        LocalSaveSource.EDEN -> "Eden"
        LocalSaveSource.PEANUTS_NATIVE -> "Peanuts Native"
        LocalSaveSource.BANANA_NATIVE -> "Banana Native"
        LocalSaveSource.ASTERWAKE -> "Asterwake"
        LocalSaveSource.ARMSX1 -> "ARMSX1"
        LocalSaveSource.ARMSX2 -> "ARMSX2"
        LocalSaveSource.ARMSX3 -> "ARMSX3"
    }
}
