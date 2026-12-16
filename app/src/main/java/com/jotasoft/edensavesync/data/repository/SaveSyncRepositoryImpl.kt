package com.jotasoft.edensavesync.data.repository

import android.content.Context
import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.data.scheduler.ScheduledSyncScheduler
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.GameSyncItem
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import com.jotasoft.edensavesync.domain.model.SyncRecommendation
import com.jotasoft.edensavesync.domain.model.SyncSummaryResult
import com.jotasoft.edensavesync.domain.repository.CloudSyncRepository
import com.jotasoft.edensavesync.domain.repository.EdenStorageRepository
import com.jotasoft.edensavesync.domain.repository.SaveSyncRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

@Singleton
class SaveSyncRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storageRepo: EdenStorageRepository,
    private val cloudRepo: CloudSyncRepository,
    private val prefs: AppPreferences
) : SaveSyncRepository {

    override suspend fun scanGames(): Pair<String, List<GameSyncItem>> = withContext(Dispatchers.IO) {
        val result = scanGamesWithDuplicates()
        result.profileId to result.games
    }

    private suspend fun scanGamesWithDuplicates(): ScanForSyncResult = coroutineScope {
        val configuredConsoles = storageRepo.getConfiguredConsoles()
        val remoteConsolesToScan = configuredConsoles.ifEmpty { ConsolePlatform.entries.toSet() }
        val catalogJob = async { GameTitleCatalog.ensureLoaded(context, prefs, remoteConsolesToScan) }
        val localDeferred = async {
            if (storageRepo.isFolderConfigured()) {
                storageRepo.scanLocalSaves()
            } else {
                "" to emptyList()
            }
        }
        val remoteDeferred = async {
            if (cloudRepo.isConfigured()) {
                cloudRepo.listRemoteSavesWithDuplicates(
                    consoles = remoteConsolesToScan,
                    createMissingConsoleFolders = configuredConsoles.isNotEmpty()
                )
            } else {
                RemoteSavesListing(saves = emptyList(), staleDuplicateFileIds = emptyList())
            }
        }

        catalogJob.await()
        val (profileId, localList) = localDeferred.await()
        val remoteListing = remoteDeferred.await()
        ScanForSyncResult(
            profileId = profileId,
            games = mergeLocalAndRemote(localList, remoteListing.saves),
            staleDuplicateFileIds = remoteListing.staleDuplicateFileIds
        )
    }

    override suspend fun syncAllRecommended(onProgress: (String) -> Unit): SyncSummaryResult =
        syncAllRecommended(ensureLocalStability = false, onProgress = onProgress)

    override suspend fun syncAllRecommended(
        ensureLocalStability: Boolean,
        onProgress: (String) -> Unit
    ): SyncSummaryResult = withContext(Dispatchers.IO) {
        SaveSyncOperations.syncAllRecommended(
            ensureLocalStability = ensureLocalStability,
            storageRepo = storageRepo,
            cloudRepo = cloudRepo,
            scanForSync = { scanGamesWithDuplicates() },
            uploadGame = ::uploadSingleGame,
            downloadGame = ::downloadSingleGame,
            onProgress = onProgress
        )
    }

    override suspend fun uploadSingleGame(item: GameSyncItem): Result<Unit> = withContext(Dispatchers.IO) {
        SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = context.cacheDir,
            storageRepo = storageRepo,
            cloudRepo = cloudRepo,
            deviceName = prefs.deviceName,
            onRecordSynced = { titleId, contentHash, remoteTs, localTs ->
                prefs.recordSyncedTitle(titleId, contentHash, remoteTs, localTs, item.console)
            }
        )
    }

    override suspend fun downloadSingleGame(item: GameSyncItem): Result<Unit> = withContext(Dispatchers.IO) {
        SaveSyncOperations.downloadSingleGame(
            item = item,
            cacheDir = context.cacheDir,
            storageRepo = storageRepo,
            cloudRepo = cloudRepo,
            getCustomGameNames = prefs::getCustomGameNames,
            setCustomGameName = { titleId, name ->
                prefs.setCustomGameName(titleId, name, item.console)
            },
            onRecordSynced = { titleId, contentHash, remoteTs, localTs ->
                prefs.recordSyncedTitle(titleId, contentHash, remoteTs, localTs, item.console)
            }
        )
    }

    override suspend fun restoreLatestBackup(item: GameSyncItem): Result<Unit> = withContext(Dispatchers.IO) {
        SaveSyncOperations.restoreLatestBackup(item, storageRepo)
    }

    override fun renameGame(titleId: String, customName: String, console: ConsolePlatform) =
        prefs.setCustomGameName(titleId, customName, console)

    private fun mergeLocalAndRemote(
        locals: List<LocalSaveGame>,
        remotes: List<RemoteSaveGame>
    ): List<GameSyncItem> = SaveReconciler.mergeLocalAndRemoteByConsole(
        locals = locals,
        remotes = remotes,
        syncedRecords = prefs.getSyncedRecords(),
        customNames = prefs.getCustomGameNames(),
        getLocalBackupCount = { console, titleId -> storageRepo.getLocalBackupCount(titleId, console) }
    )
}

internal data class ScanForSyncResult(
    val profileId: String,
    val games: List<GameSyncItem>,
    val staleDuplicateFileIds: List<String> = emptyList()
)

internal object SaveSyncOperations {

    suspend fun syncAllRecommended(
        ensureLocalStability: Boolean,
        storageRepo: EdenStorageRepository,
        cloudRepo: CloudSyncRepository,
        scanForSync: suspend () -> ScanForSyncResult,
        uploadGame: suspend (GameSyncItem) -> Result<Unit>,
        downloadGame: suspend (GameSyncItem) -> Result<Unit>,
        delayProvider: suspend (Long) -> Unit = { delay(it) },
        nowProvider: () -> Long = { System.currentTimeMillis() },
        onProgress: (String) -> Unit = {}
    ): SyncSummaryResult {
        if (!storageRepo.isFolderConfigured() || !cloudRepo.isConfigured()) {
            return SyncSummaryResult(0, 0, 0, emptyList())
        }

        val scanResult = try {
            scanForSync()
        } catch (ex: Exception) {
            if (ex is CancellationException) throw ex
            val detail = ex.message?.takeIf { it.isNotBlank() } ?: "Error consultando Google Drive"
            return SyncSummaryResult(
                uploadedCount = 0,
                downloadedCount = 0,
                skippedCount = 0,
                errors = listOf(detail)
            )
        }

        val games = scanResult.games
        val scanWarning = storageRepo.consumeLastScanWarning()
        val toUpload = games.filter { it.recommendation == SyncRecommendation.UPLOAD_TO_CLOUD }
        val toDownload = games.filter {
            it.recommendation == SyncRecommendation.DOWNLOAD_FROM_CLOUD &&
                storageRepo.getConfiguredSources(it.console).isNotEmpty()
        }

        var uploaded = 0
        var downloaded = 0
        var deferred = 0
        val errors = mutableListOf<String>()
        if (!scanWarning.isNullOrBlank()) {
            errors.add(scanWarning)
        }

        for (item in toUpload) {
            val uploadTarget = if (ensureLocalStability) {
                val initialLocal = item.localSave ?: continue
                val now = nowProvider()
                val remainingCooldown = if (initialLocal.lastModifiedMs > 0L) {
                    (ScheduledSyncScheduler.AUTO_UPLOAD_COOLDOWN_MS - (now - initialLocal.lastModifiedMs) + 250L)
                        .coerceIn(2_000L, ScheduledSyncScheduler.AUTO_UPLOAD_COOLDOWN_MS + 250L)
                } else {
                    2_000L
                }
                delayProvider(remainingCooldown)
                val recheckedLocal = storageRepo.scanSingleSave(item.titleId, item.console)
                if (!ScheduledSyncScheduler.isLocalSaveStableForAutoUpload(
                        initial = initialLocal,
                        rechecked = recheckedLocal,
                        nowMs = nowProvider()
                    )
                ) {
                    deferred++
                    continue
                }
                item.copy(localSave = recheckedLocal)
            } else {
                item
            }

            onProgress("Subiendo ${uploadTarget.displayName} a Google Drive...")
            uploadGame(uploadTarget).fold(
                onSuccess = { uploaded++ },
                onFailure = { ex ->
                    if (ex is CancellationException) throw ex
                    errors.add("${uploadTarget.displayName}: ${ex.message}")
                }
            )
        }

        for (item in toDownload) {
            onProgress("Descargando ${item.displayName} desde Google Drive...")
            downloadGame(item).fold(
                onSuccess = { downloaded++ },
                onFailure = { ex ->
                    if (ex is CancellationException) throw ex
                    errors.add("${item.displayName}: ${ex.message}")
                }
            )
        }

        if (scanResult.staleDuplicateFileIds.isNotEmpty()) {
            try {
                cloudRepo.trashRemoteFiles(scanResult.staleDuplicateFileIds)
            } catch (ex: Exception) {
                if (ex is CancellationException) throw ex
            }
        }

        return SyncSummaryResult(
            uploadedCount = uploaded,
            downloadedCount = downloaded,
            skippedCount = (games.size - (uploaded + downloaded + deferred)).coerceAtLeast(0),
            errors = errors,
            deferredCount = deferred
        )
    }

    suspend fun uploadSingleGame(
        item: GameSyncItem,
        cacheDir: File,
        storageRepo: EdenStorageRepository,
        cloudRepo: CloudSyncRepository,
        deviceName: String,
        onRecordSynced: (titleId: String, contentHash: String, remoteTs: Long, localTs: Long) -> Unit
    ): Result<Unit> = runCatching {
        val local = item.localSave
            ?: throw IllegalStateException("No existe partida local para ${item.displayName}")
        if (local.fileCount == 0 || local.totalSizeBytes == 0L) {
            throw IllegalStateException("No se puede subir una partida vacía sin archivos para ${item.displayName}")
        }
        val tempZip = File(cacheDir, "upload_${item.console.storageKey}_${item.titleId}.zip")
        try {
            if (!storageRepo.exportSaveToZip(item.titleId, tempZip, local.source, item.console)) {
                throw IllegalStateException("No se pudo empaquetar la partida local de ${item.titleId}")
            }
            val remote = cloudRepo.uploadSaveZip(
                localSave = local,
                gameName = item.displayName,
                deviceName = deviceName,
                zipFile = tempZip,
                existingDriveFileId = item.remoteSave?.driveFileId
            )
            // Registrar inmediatamente el estado sincronizado con Drive para evitar subidas duplicadas
            // si falla la réplica posterior hacia otra carpeta local de la misma consola.
            onRecordSynced(
                item.titleId,
                local.contentHash,
                remote.lastModifiedMs,
                if (local.lastModifiedMs > 0L) local.lastModifiedMs else remote.lastModifiedMs
            )
            // Si hay otras carpetas locales vinculadas de LA MISMA CONSOLA (p. ej. Eden <-> Peanuts Native),
            // replicar la versión más reciente para que queden igualadas sin afectar a otras consolas.
            val otherLocalTargets = storageRepo.getConfiguredSources(item.console) - local.source
            if (otherLocalTargets.isNotEmpty()) {
                storageRepo.importSaveFromZip(
                    titleId = item.titleId,
                    srcZipFile = tempZip,
                    targets = otherLocalTargets,
                    console = item.console
                ).onFailure { mirrorErr ->
                    if (mirrorErr is CancellationException) throw mirrorErr
                    throw IllegalStateException(
                        "Subida a Google Drive completada, pero falló la réplica local: ${mirrorErr.message}",
                        mirrorErr
                    )
                }
            }
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun downloadSingleGame(
        item: GameSyncItem,
        cacheDir: File,
        storageRepo: EdenStorageRepository,
        cloudRepo: CloudSyncRepository,
        getCustomGameNames: () -> Map<String, String>,
        setCustomGameName: (String, String) -> Unit,
        onRecordSynced: (titleId: String, contentHash: String, remoteTs: Long, localTs: Long) -> Unit
    ): Result<Unit> = runCatching {
        val remote = item.remoteSave
            ?: throw IllegalStateException("No existe partida en la nube para ${item.displayName}")
        val consoleTargets = storageRepo.getConfiguredSources(item.console)
        if (consoleTargets.isEmpty()) {
            throw IllegalStateException(
                "No hay ninguna carpeta local vinculada para ${item.console.driveFolderName}"
            )
        }
        val local = item.localSave
        val tempZip = File(cacheDir, "download_${item.console.storageKey}_${item.titleId}.zip")
        try {
            // Si una carpeta local de esta consola ya coincide exactamente con Drive y solo falta
            // replicar a otra carpeta local de la misma consola, replicar localmente sin descargar de nuevo.
            val otherLocalTargets = if (local != null) {
                consoleTargets - local.source
            } else {
                emptySet()
            }
            val canMirrorLocally = local != null &&
                local.contentHash.isNotBlank() &&
                local.contentHash == remote.contentHash &&
                !local.isMirroredAcrossAllConfiguredSources &&
                otherLocalTargets.isNotEmpty() &&
                storageRepo.exportSaveToZip(item.titleId, tempZip, local.source, item.console)

            if (canMirrorLocally) {
                storageRepo.importSaveFromZip(
                    titleId = item.titleId,
                    srcZipFile = tempZip,
                    targets = otherLocalTargets,
                    console = item.console
                ).getOrThrow()
            } else {
                cloudRepo.downloadSaveZip(remote.driveFileId, tempZip)
                storageRepo.importSaveFromZip(
                    titleId = item.titleId,
                    srcZipFile = tempZip,
                    targets = consoleTargets,
                    console = item.console
                ).getOrThrow()
            }
            val updatedLocal = storageRepo.scanSingleSave(item.titleId, item.console)
            val recordKey = AppPreferences.recordKey(item.console, item.titleId)
            if (remote.gameName.isNotBlank() &&
                !SaveReconciler.isFallbackGameName(remote.gameName) &&
                GameTitleCatalog.resolveTitle(item.titleId, item.console) == null &&
                SaveReconciler.resolvePs1SaveStateTitleFromContained(
                    item.console,
                    item.titleId,
                    remote.containedTitleIds
                ) == null &&
                SaveReconciler.resolvePs3SaveDataTitleFromContained(
                    item.console,
                    item.titleId,
                    remote.containedTitleIds
                ) == null &&
                updatedLocal?.detectedTitle.isNullOrBlank() &&
                getCustomGameNames()[recordKey].isNullOrBlank()
            ) {
                setCustomGameName(item.titleId, remote.gameName)
            }
            val effectiveHash = updatedLocal?.contentHash?.takeIf { it.isNotBlank() } ?: remote.contentHash
            val effectiveLocalTs = updatedLocal?.lastModifiedMs?.takeIf { it > 0L } ?: remote.lastModifiedMs
            onRecordSynced(item.titleId, effectiveHash, remote.lastModifiedMs, effectiveLocalTs)
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun restoreLatestBackup(
        item: GameSyncItem,
        storageRepo: EdenStorageRepository
    ): Result<Unit> = runCatching {
        storageRepo.restoreLatestBackup(item.titleId, item.console).getOrThrow()
    }.onFailure { if (it is CancellationException) throw it }
}
