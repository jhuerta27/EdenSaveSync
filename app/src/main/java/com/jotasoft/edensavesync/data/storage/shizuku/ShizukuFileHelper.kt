package com.jotasoft.edensavesync.data.storage.shizuku

import com.jotasoft.edensavesync.data.storage.ArmsX1SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX2SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.data.storage.Ps1MemcardInspection
import com.jotasoft.edensavesync.data.storage.Ps1MemcardInspector
import com.jotasoft.edensavesync.data.storage.Ps2MemcardInspection
import com.jotasoft.edensavesync.data.storage.Ps2MemcardInspector
import com.jotasoft.edensavesync.data.storage.Ps3ParamSfoInspector
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Operaciones sobre archivos en carpetas de guardados accesibles mediante Shizuku
 * (`saves/<TITLE_ID>/` para Peanuts/Banana Native/Asterwake, `psxlab/cards/` + `psxlab/states/`
 * y `memcards/` + `sstates/` para ARMSX1, `memcards/` + `sstates/` para ARMSX2, y
 * `config/dev_hdd0/home/<user>/savedata/` + `config/savestates/` para ARMSX3).
 * Se ejecuta dentro de `ShizukuFileService` (proceso Shizuku) y también es testeable en JVM local.
 */
internal object ShizukuFileHelper {

    private val HEX_16_REGEX = Regex("^[0-9A-Fa-f]{16}$")
    private const val IO_BUFFER_SIZE = 32 * 1024
    const val ARMSX3_READONLY_PERMISSION_MARKER = "ARMSX3_SHIZUKU_READONLY_DIR"

    fun scanSaves(
        savesDir: File,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE
    ): List<LocalSaveGame> {
        if (!savesDir.exists() || !savesDir.isDirectory) return emptyList()
        val children = savesDir.listFiles() ?: return emptyList()
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        for (titleDir in children) {
            val titleName = titleDir.name.substringBefore(" (").trim().uppercase()
            if (!titleDir.isDirectory || !HEX_16_REGEX.matches(titleName)) continue

            val stats = computeDirectoryStats(titleDir)
            if (stats.fileCount == 0) continue

            val candidate = LocalSaveGame(
                titleId = titleName,
                userProfileId = "",
                lastModifiedMs = stats.lastModifiedMs,
                totalSizeBytes = stats.totalSizeBytes,
                fileCount = stats.fileCount,
                contentHash = stats.contentHash,
                source = source
            )

            val existing = savesByTitle[titleName]
            if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                savesByTitle[titleName] = candidate
            }
        }
        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    fun scanSingleSave(
        savesDir: File,
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE
    ): LocalSaveGame? {
        if (!savesDir.exists() || !savesDir.isDirectory) return null
        val normalized = titleId.uppercase()
        var latest: LocalSaveGame? = null

        for (titleDir in findAllTitleDirs(savesDir, normalized)) {
            val stats = computeDirectoryStats(titleDir)
            if (stats.fileCount == 0) continue

            val candidate = LocalSaveGame(
                titleId = normalized,
                userProfileId = "",
                lastModifiedMs = stats.lastModifiedMs,
                totalSizeBytes = stats.totalSizeBytes,
                fileCount = stats.fileCount,
                contentHash = stats.contentHash,
                source = source
            )
            if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                latest = candidate
            }
        }
        return latest
    }

    fun exportTitleSaveToZip(savesDir: File, titleId: String, targetZipFile: File): Boolean {
        val candidates = findAllTitleDirs(savesDir, titleId.uppercase())
        val titleDir = when {
            candidates.isEmpty() -> return false
            candidates.size == 1 -> candidates.first()
            else -> candidates.maxByOrNull { computeDirectoryStats(it).lastModifiedMs } ?: return false
        }
        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedCount = ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
            zipDirectory(titleDir, "", zos, buffer)
        }
        if (zippedCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    fun importTitleSaveFromZip(savesDir: File, titleId: String, sourceZipFile: File): Boolean {
        if (!sourceZipFile.exists() || sourceZipFile.length() <= 22L) return false
        val normalized = titleId.uppercase()
        if (!savesDir.exists() && !savesDir.mkdirs()) return false

        val timestamp = System.currentTimeMillis()
        // Extraer primero en un directorio temporal para no borrar la partida existente si el ZIP está corrupto o vacío
        val stagingDir = File(savesDir, ".tmp_${normalized}_$timestamp")
        if (!stagingDir.mkdirs()) return false

        var extractedFiles = 0
        var displacedTargetDir: File? = null
        var rollbackTargetDir: File? = null
        try {
            val canonicalStagingRoot = stagingDir.canonicalPath
            val canonicalStagingPrefix = canonicalStagingRoot + File.separator
            val buffer = ByteArray(IO_BUFFER_SIZE)

            ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        val entryPath = if (cleanPath.startsWith("$normalized/", ignoreCase = true)) {
                            cleanPath.substring(normalized.length + 1)
                        } else {
                            cleanPath
                        }
                        if (entryPath.isNotEmpty()) {
                            val outFile = File(stagingDir, entryPath)
                            val canonicalOut = outFile.canonicalPath
                            val isInsideStaging = canonicalOut == canonicalStagingRoot ||
                                canonicalOut.startsWith(canonicalStagingPrefix)
                            if (!isInsideStaging) {
                                return false
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                                    var read: Int
                                    while (zis.read(buffer).also { read = it } != -1) {
                                        out.write(buffer, 0, read)
                                    }
                                    out.flush()
                                }
                                if (entry.time > 0L) {
                                    outFile.setLastModified(entry.time)
                                }
                                extractedFiles++
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (extractedFiles == 0) {
                return false
            }

            // Desplazar carpetas heredadas "<TITLE_ID> (...)" antes de colocar la nueva partida
            val displacedLegacyDirs = mutableListOf<File>()
            savesDir.listFiles()?.forEachIndexed { index, child ->
                if (child.isDirectory && child.name.startsWith("$normalized (", ignoreCase = true)) {
                    val legacyTrash = File(savesDir, ".edensync_old_legacy_${normalized}_${timestamp}_$index")
                    if (child.renameTo(legacyTrash)) {
                        displacedLegacyDirs.add(legacyTrash)
                    } else {
                        runCatching { child.deleteRecursively() }
                    }
                }
            }

            val targetTitleDir = findTitleDir(savesDir, normalized) ?: File(savesDir, normalized)
            rollbackTargetDir = targetTitleDir
            if (targetTitleDir.exists()) {
                // Renombrar la carpeta existente en el mismo directorio padre antes de tocarla:
                // Banana Native / Peanuts Native crean subcarpetas (p. ej. slot_00) con modo 2750
                // (sin permiso de escritura de grupo para `shell`), lo que hace fallar deleteRecursively()
                // a mitad de borrado. rename(2) dentro de `saves/` (2770) sí tiene éxito y permite rollback.
                val candidateOldDir = File(savesDir, ".edensync_old_${normalized}_$timestamp")
                if (targetTitleDir.renameTo(candidateOldDir)) {
                    displacedTargetDir = candidateOldDir
                } else if (!targetTitleDir.deleteRecursively()) {
                    return false
                }
            }

            val placed = stagingDir.renameTo(targetTitleDir) ||
                stagingDir.copyRecursively(targetTitleDir, overwrite = true)

            if (!placed) {
                // Rollback: restaurar la partida original si falló la escritura de la nueva
                displacedTargetDir?.let { oldDir ->
                    if (targetTitleDir.exists()) {
                        runCatching { targetTitleDir.deleteRecursively() }
                    }
                    if (!targetTitleDir.exists()) {
                        oldDir.renameTo(targetTitleDir)
                    }
                }
                return false
            }

            // Limpieza best-effort de las carpetas desplazadas; si contienen subcarpetas 2750
            // que `shell` no puede borrar, se mueven a `.edensync_trash/` sin fallar la importación.
            displacedTargetDir?.let { cleanupDisplacedDir(savesDir, it) }
            displacedLegacyDirs.forEach { cleanupDisplacedDir(savesDir, it) }
            return true
        } catch (_: Exception) {
            val restoreTo = rollbackTargetDir
            val oldDir = displacedTargetDir
            if (restoreTo != null && oldDir != null && !restoreTo.exists() && oldDir.exists()) {
                runCatching { oldDir.renameTo(restoreTo) }
            }
            return false
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    fun scanArmsX1Saves(
        filesDir: File,
        source: LocalSaveSource = LocalSaveSource.ARMSX1
    ): List<LocalSaveGame> {
        if (!filesDir.exists() || !filesDir.isDirectory) return emptyList()
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        for (backend in ArmsX1SaveLayout.StorageBackend.entries) {
            val memcardsDir = resolveArmsX1Subdir(
                rootDir = filesDir,
                category = ArmsX1SaveLayout.SaveCategory.MEMCARD,
                backend = backend,
                createIfMissing = false
            )
            if (memcardsDir != null && memcardsDir.isDirectory) {
                for (entry in memcardsDir.listFiles().orEmpty()) {
                    val titleId = ArmsX1SaveLayout.memcardTitleIdForEntry(entry.name, entry.isDirectory, backend)
                        ?: continue
                    val stats = computeArmsX2MemcardStats(entry)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX1Memcard(entry)
                    val candidate = LocalSaveGame(
                        titleId = titleId,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source,
                        containedTitleIds = inspection.gameSerials,
                        isEmptyContainer = inspection.isValidPs1Image && inspection.isEmpty
                    )
                    val existing = savesByTitle[titleId]
                    if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                        savesByTitle[titleId] = candidate
                    }
                }
            }

            val statesDir = resolveArmsX1Subdir(
                rootDir = filesDir,
                category = ArmsX1SaveLayout.SaveCategory.SAVE_STATE,
                backend = backend,
                createIfMissing = false
            )
            if (statesDir != null && statesDir.isDirectory) {
                val grouped = linkedMapOf<String, MutableList<File>>()
                for (child in statesDir.listFiles().orEmpty()) {
                    if (!child.isFile) continue
                    val titleId = ArmsX1SaveLayout.saveStateTitleIdForFile(child.name, backend) ?: continue
                    grouped.getOrPut(titleId) { mutableListOf() }.add(child)
                }
                for ((titleId, files) in grouped) {
                    if (files.none { ArmsX1SaveLayout.isPrimarySaveStateFile(it.name, backend) }) continue
                    val stats = computeFileGroupStats(files)
                    if (stats.fileCount == 0) continue
                    val containedSerials = extractPs1StateSerials(files, backend)
                    savesByTitle[titleId] = LocalSaveGame(
                        titleId = titleId,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source,
                        containedTitleIds = containedSerials
                    )
                }
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    fun scanSingleArmsX1Save(
        filesDir: File,
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.ARMSX1
    ): LocalSaveGame? {
        if (!filesDir.exists() || !filesDir.isDirectory) return null
        val normalized = titleId.trim().uppercase()
        val category = ArmsX1SaveLayout.categoryOf(normalized) ?: return null
        val backend = ArmsX1SaveLayout.backendOf(normalized) ?: return null
        val subdir = resolveArmsX1Subdir(filesDir, category, backend, createIfMissing = false) ?: return null
        if (!subdir.isDirectory) return null

        return when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> {
                var latest: LocalSaveGame? = null
                for (entry in findArmsX1MemcardEntries(subdir, normalized, backend)) {
                    val stats = computeArmsX2MemcardStats(entry)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX1Memcard(entry)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source,
                        containedTitleIds = inspection.gameSerials,
                        isEmptyContainer = inspection.isValidPs1Image && inspection.isEmpty
                    )
                    if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                        latest = candidate
                    }
                }
                latest
            }
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> {
                val files = findArmsX1SaveStateFiles(subdir, normalized, backend)
                if (files.none { ArmsX1SaveLayout.isPrimarySaveStateFile(it.name, backend) }) return null
                val stats = computeFileGroupStats(files)
                if (stats.fileCount == 0) return null
                LocalSaveGame(
                    titleId = normalized,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source,
                    containedTitleIds = extractPs1StateSerials(files, backend)
                )
            }
        }
    }

    fun exportArmsX1SaveToZip(filesDir: File, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX1SaveLayout.categoryOf(normalized) ?: return false
        val backend = ArmsX1SaveLayout.backendOf(normalized) ?: return false
        val subdir = resolveArmsX1Subdir(filesDir, category, backend, createIfMissing = false) ?: return false
        if (!subdir.isDirectory) return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedCount = when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> {
                val candidates = findArmsX1MemcardEntries(subdir, normalized, backend)
                val targetEntry = when {
                    candidates.isEmpty() -> return false
                    candidates.size == 1 -> candidates.first()
                    else -> candidates.maxByOrNull { computeArmsX2MemcardStats(it).lastModifiedMs } ?: return false
                }
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    if (targetEntry.isDirectory) {
                        val dirEntry = ZipEntry("${targetEntry.name}/").apply {
                            val mod = targetEntry.lastModified()
                            if (mod > 0L) time = mod
                        }
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                        zipDirectory(targetEntry, targetEntry.name, zos, buffer)
                    } else {
                        zipSingleFile(targetEntry, targetEntry.name, zos, buffer)
                    }
                }
            }
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> {
                val files = findArmsX1SaveStateFiles(subdir, normalized, backend).sortedBy { it.name }
                if (files.none { ArmsX1SaveLayout.isPrimarySaveStateFile(it.name, backend) }) return false
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    // Los estados y miniaturas PNG ya están comprimidos internamente
                    zos.setLevel(Deflater.NO_COMPRESSION)
                    var count = 0
                    for (file in files) {
                        count += zipSingleFile(file, file.name, zos, buffer)
                    }
                    count
                }
            }
        }

        if (zippedCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    fun importArmsX1SaveFromZip(filesDir: File, titleId: String, sourceZipFile: File): Boolean {
        if (!sourceZipFile.exists() || sourceZipFile.length() <= 22L) return false
        val normalized = titleId.trim().uppercase()
        val category = ArmsX1SaveLayout.categoryOf(normalized) ?: return false
        val backend = ArmsX1SaveLayout.backendOf(normalized) ?: return false
        val targetSubdir = resolveArmsX1Subdir(filesDir, category, backend, createIfMissing = true) ?: return false

        val timestamp = System.currentTimeMillis()
        val stagingDir = File(targetSubdir, ".tmp_${normalized}_$timestamp")
        if (!stagingDir.mkdirs()) return false

        var displacedBackupDir: File? = null
        val displacedNames = mutableListOf<String>()
        val placedTargets = mutableListOf<File>()
        try {
            val canonicalStagingRoot = stagingDir.canonicalPath
            val canonicalStagingPrefix = canonicalStagingRoot + File.separator
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var extractedFiles = 0
            var primaryStateCount = 0

            ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        if (!ArmsX1SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                            return false
                        }
                        val entryPath = ArmsX1SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalized)
                        if (entryPath.isNotEmpty()) {
                            if (!ArmsX1SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalized)) {
                                return false
                            }
                            val outFile = File(stagingDir, entryPath)
                            val canonicalOut = outFile.canonicalPath
                            val isInsideStaging = canonicalOut == canonicalStagingRoot ||
                                canonicalOut.startsWith(canonicalStagingPrefix)
                            if (!isInsideStaging) {
                                return false
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                                    var read: Int
                                    while (zis.read(buffer).also { read = it } != -1) {
                                        out.write(buffer, 0, read)
                                    }
                                    out.flush()
                                }
                                if (entry.time > 0L) {
                                    outFile.setLastModified(entry.time)
                                }
                                extractedFiles++
                                if (category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE &&
                                    ArmsX1SaveLayout.isPrimarySaveStateFile(entryPath, backend)
                                ) {
                                    primaryStateCount++
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (extractedFiles == 0 ||
                (category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE && primaryStateCount == 0)
            ) {
                return false
            }

            val stagedTopLevel = stagingDir.listFiles().orEmpty().sortedBy { it.name }
            if (stagedTopLevel.isEmpty()) {
                return false
            }

            val allMatching = when (category) {
                ArmsX1SaveLayout.SaveCategory.MEMCARD -> findArmsX1MemcardEntries(targetSubdir, normalized, backend)
                ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> findArmsX1SaveStateFiles(targetSubdir, normalized, backend)
            }
            val incomingLowerNames = stagedTopLevel.mapTo(HashSet()) { it.name.lowercase() }
            // Si varias tarjetas distintas colisionan en el mismo ID normalizado (p. ej. `my card.mcd` y `my_card.mcd`),
            // reemplazar únicamente la que coincide por nombre con el ZIP entrante para no borrar la otra sin respaldo.
            val existingToReplace = if (category == ArmsX1SaveLayout.SaveCategory.MEMCARD && allMatching.size > 1) {
                allMatching.filter { it.name.lowercase() in incomingLowerNames }
            } else {
                allMatching
            }
            val replaceableLowerNames = existingToReplace.mapTo(HashSet()) { it.name.lowercase() }
            val existingByLowerName = targetSubdir.listFiles().orEmpty()
                .associateBy { it.name.lowercase() }
            for (stagedItem in stagedTopLevel) {
                val lowerName = stagedItem.name.lowercase()
                if (existingByLowerName[lowerName] != null && lowerName !in replaceableLowerNames) {
                    return false
                }
            }

            if (existingToReplace.isNotEmpty()) {
                val oldContainer = File(targetSubdir, ".edensync_old_${normalized}_$timestamp")
                if (!oldContainer.mkdirs()) return false
                displacedBackupDir = oldContainer
                for (existing in existingToReplace) {
                    if (!displaceExistingEntry(existing, oldContainer, displacedNames)) {
                        rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                        return false
                    }
                }
            }

            for (stagedItem in stagedTopLevel) {
                val dest = File(targetSubdir, stagedItem.name)
                if (dest.exists()) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
                placedTargets.add(dest)
                val moved = stagedItem.renameTo(dest) ||
                    runCatching {
                        stagedItem.copyRecursively(dest, overwrite = true)
                    }.getOrDefault(false)
                if (!moved) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
            }

            displacedBackupDir?.let { cleanupDisplacedDir(targetSubdir, it) }
            return true
        } catch (_: Exception) {
            rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
            return false
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    private fun resolveArmsX1Subdir(
        rootDir: File,
        category: ArmsX1SaveLayout.SaveCategory,
        backend: ArmsX1SaveLayout.StorageBackend,
        createIfMissing: Boolean
    ): File? {
        val rootName = rootDir.name
        when {
            rootName.equals(ArmsX1SaveLayout.PSXLAB_CARDS_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.PSXLAB &&
                    category == ArmsX1SaveLayout.SaveCategory.MEMCARD &&
                    (rootDir.exists() || (createIfMissing && rootDir.mkdirs()))
                ) rootDir else null
            rootName.equals(ArmsX1SaveLayout.PSXLAB_STATES_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.PSXLAB &&
                    category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE &&
                    (rootDir.exists() || (createIfMissing && rootDir.mkdirs()))
                ) rootDir else null
            rootName.equals(ArmsX1SaveLayout.MEMCARDS_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.CLASSIC &&
                    category == ArmsX1SaveLayout.SaveCategory.MEMCARD &&
                    (rootDir.exists() || (createIfMissing && rootDir.mkdirs()))
                ) rootDir else null
            rootName.equals(ArmsX1SaveLayout.SSTATES_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.CLASSIC &&
                    category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE &&
                    (rootDir.exists() || (createIfMissing && rootDir.mkdirs()))
                ) rootDir else null
            rootName.equals(ArmsX1SaveLayout.PSXLAB_DIR, ignoreCase = true) -> {
                if (backend != ArmsX1SaveLayout.StorageBackend.PSXLAB) return null
                val childName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.PSXLAB_CARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.PSXLAB_STATES_DIR
                }
                return findOrCreateChildDir(rootDir, childName, createIfMissing)
            }
        }

        val hasDirectSaveLayout = rootDir.listFiles()?.any {
            it.isDirectory && (
                it.name.equals(ArmsX1SaveLayout.PSXLAB_DIR, ignoreCase = true) ||
                    it.name.equals(ArmsX1SaveLayout.MEMCARDS_DIR, ignoreCase = true) ||
                    it.name.equals(ArmsX1SaveLayout.SSTATES_DIR, ignoreCase = true)
                )
        } == true

        val filesBase = if (!hasDirectSaveLayout && !rootName.equals("files", ignoreCase = true)) {
            val filesChild = File(rootDir, "files")
            if (filesChild.isDirectory) filesChild else rootDir
        } else {
            rootDir
        }

        return when (backend) {
            ArmsX1SaveLayout.StorageBackend.PSXLAB -> {
                val psxlabDir = findOrCreateChildDir(filesBase, ArmsX1SaveLayout.PSXLAB_DIR, createIfMissing)
                    ?: return null
                val leafName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.PSXLAB_CARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.PSXLAB_STATES_DIR
                }
                findOrCreateChildDir(psxlabDir, leafName, createIfMissing)
            }
            ArmsX1SaveLayout.StorageBackend.CLASSIC -> {
                val leafName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.MEMCARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.SSTATES_DIR
                }
                findOrCreateChildDir(filesBase, leafName, createIfMissing)
            }
        }
    }

    private fun findOrCreateChildDir(parent: File, childName: String, createIfMissing: Boolean): File? {
        val existing = parent.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(childName, ignoreCase = true)
        }
        if (existing != null) return existing
        if (!createIfMissing) return null
        if (!parent.exists() && !parent.mkdirs()) return null
        val created = File(parent, childName)
        return if (created.exists() || created.mkdirs()) created else null
    }

    private fun findArmsX1MemcardEntries(
        memcardsDir: File,
        normalizedTitleId: String,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<File> = memcardsDir.listFiles().orEmpty().filter { child ->
        ArmsX1SaveLayout.memcardTitleIdForEntry(child.name, child.isDirectory, backend) == normalizedTitleId
    }

    private fun findArmsX1SaveStateFiles(
        statesDir: File,
        normalizedTitleId: String,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<File> = statesDir.listFiles().orEmpty().filter { child ->
        child.isFile && ArmsX1SaveLayout.saveStateTitleIdForFile(child.name, backend) == normalizedTitleId
    }

    private fun inspectArmsX1Memcard(entry: File): Ps1MemcardInspection =
        if (entry.isDirectory) {
            val childNames = entry.listFiles()
                ?.map { it.name }
                .orEmpty()
            Ps1MemcardInspector.inspectFolderEntryNames(childNames)
        } else {
            Ps1MemcardInspector.inspectFile(entry)
        }

    private fun extractPs1StateSerials(
        files: List<File>,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<String> {
        if (backend != ArmsX1SaveLayout.StorageBackend.PSXLAB) return emptyList()
        val serial = files
            .sortedBy { it.name }
            .filter { ArmsX1SaveLayout.isPsxLabBinaryStateFile(it.name) }
            .firstNotNullOfOrNull(Ps1MemcardInspector::inspectPsxLabStateFile)
        return listOfNotNull(serial)
    }

    private fun displaceExistingEntry(
        existing: File,
        oldContainer: File,
        displacedNames: MutableList<String>
    ): Boolean {
        val destOld = File(oldContainer, existing.name)
        if (existing.renameTo(destOld)) {
            displacedNames.add(existing.name)
            return true
        }
        val copied = runCatching { existing.copyRecursively(destOld, overwrite = true) }.getOrDefault(false)
        if (!copied) {
            if (destOld.exists()) runCatching { destOld.deleteRecursively() }
            return false
        }
        displacedNames.add(existing.name)
        return existing.deleteRecursively()
    }

    fun scanArmsX3Saves(
        filesDir: File,
        source: LocalSaveSource = LocalSaveSource.ARMSX3
    ): List<LocalSaveGame> {
        if (!filesDir.exists() || !filesDir.isDirectory) return emptyList()
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        // 1. Partidas PS3 en config/dev_hdd0/home/<user>/savedata/
        for (savedataDir in resolveArmsX3SaveDataDirs(filesDir)) {
            val grouped = linkedMapOf<String, MutableList<File>>()
            for (child in savedataDir.listFiles().orEmpty()) {
                if (!child.isDirectory) continue
                val titleId = ArmsX3SaveLayout.saveDataTitleIdForDir(child.name) ?: continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, dirs) in grouped) {
                val stats = computeDirectoriesGroupStats(dirs)
                if (stats.fileCount == 0) continue
                val metadata = extractPs3SaveDataMetadata(dirs)
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = savedataDir.parentFile?.name?.takeIf(ArmsX3SaveLayout::isUserIdDirName).orEmpty(),
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source,
                    containedTitleIds = metadata.containedTitleIds,
                    detectedTitle = metadata.detectedTitle
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        // 2. Estados guardados PS3 en config/savestates/<TITLE_ID>/ (y fallbacks savestates/ / sstates/)
        for (statesRoot in resolveArmsX3SaveStateRoots(filesDir)) {
            val grouped = linkedMapOf<String, MutableList<File>>()
            for (child in statesRoot.listFiles().orEmpty()) {
                if (!child.isDirectory) continue
                val titleId = ArmsX3SaveLayout.saveStateTitleIdForDir(child.name) ?: continue
                if (!containsPs3SaveStateFile(child)) continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, dirs) in grouped) {
                val stats = computeDirectoriesGroupStats(dirs)
                if (stats.fileCount == 0) continue
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    fun scanSingleArmsX3Save(
        filesDir: File,
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.ARMSX3
    ): LocalSaveGame? {
        if (!filesDir.exists() || !filesDir.isDirectory) return null
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return null

        return when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                var latest: LocalSaveGame? = null
                for (savedataDir in resolveArmsX3SaveDataDirs(filesDir)) {
                    val dirs = findArmsX3SaveDataDirs(savedataDir, normalized)
                    if (dirs.isEmpty()) continue
                    val stats = computeDirectoriesGroupStats(dirs)
                    if (stats.fileCount == 0) continue
                    val metadata = extractPs3SaveDataMetadata(dirs)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = savedataDir.parentFile?.name?.takeIf(ArmsX3SaveLayout::isUserIdDirName).orEmpty(),
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source,
                        containedTitleIds = metadata.containedTitleIds,
                        detectedTitle = metadata.detectedTitle
                    )
                    if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                        latest = candidate
                    }
                }
                latest
            }
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                var latest: LocalSaveGame? = null
                for (statesRoot in resolveArmsX3SaveStateRoots(filesDir)) {
                    val dirs = findArmsX3SaveStateDirs(statesRoot, normalized).filter(::containsPs3SaveStateFile)
                    if (dirs.isEmpty()) continue
                    val stats = computeDirectoriesGroupStats(dirs)
                    if (stats.fileCount == 0) continue
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source
                    )
                    if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                        latest = candidate
                    }
                }
                latest
            }
        }
    }

    fun exportArmsX3SaveToZip(filesDir: File, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return false

        val dirsToZip = when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                resolveArmsX3SaveDataDirs(filesDir)
                    .map { findArmsX3SaveDataDirs(it, normalized) }
                    .filter { it.isNotEmpty() }
                    .maxByOrNull { computeDirectoriesGroupStats(it).lastModifiedMs }
                    .orEmpty()
            }
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                resolveArmsX3SaveStateRoots(filesDir)
                    .map { findArmsX3SaveStateDirs(it, normalized).filter(::containsPs3SaveStateFile) }
                    .filter { it.isNotEmpty() }
                    .maxByOrNull { computeDirectoriesGroupStats(it).lastModifiedMs }
                    .orEmpty()
            }
        }.sortedBy { it.name }

        if (dirsToZip.isEmpty()) return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedCount = ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
            if (category == ArmsX3SaveLayout.SaveCategory.SAVE_STATE && areAllPs3StatesPreCompressed(dirsToZip)) {
                // Evitar recomprimir si todos los save states ya son .SAVESTAT.zst / .gz
                zos.setLevel(Deflater.NO_COMPRESSION)
            }
            var count = 0
            for (dir in dirsToZip) {
                val dirEntry = ZipEntry("${dir.name}/").apply {
                    val mod = dir.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(dirEntry)
                zos.closeEntry()
                count += zipDirectory(dir, dir.name, zos, buffer)
            }
            count
        }

        if (zippedCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    fun importArmsX3SaveFromZip(filesDir: File, titleId: String, sourceZipFile: File): Boolean {
        if (!sourceZipFile.exists() || sourceZipFile.length() <= 22L) return false
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return false
        val targetSubdir = resolveArmsX3ImportDir(filesDir, category, normalized) ?: return false

        val timestamp = System.currentTimeMillis()
        val stagingDir = File(targetSubdir, ".tmp_${normalized}_$timestamp")
        if (!stagingDir.mkdirs()) return false

        var displacedBackupDir: File? = null
        val displacedNames = mutableListOf<String>()
        val placedTargets = mutableListOf<File>()
        try {
            val canonicalStagingRoot = stagingDir.canonicalPath
            val canonicalStagingPrefix = canonicalStagingRoot + File.separator
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var extractedFiles = 0
            var primaryStateCount = 0

            ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        if (!ArmsX3SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                            return false
                        }
                        val entryPath = ArmsX3SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalized)
                        if (entryPath.isNotEmpty()) {
                            if (!ArmsX3SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalized)) {
                                return false
                            }
                            val outFile = File(stagingDir, entryPath)
                            val canonicalOut = outFile.canonicalPath
                            val isInsideStaging = canonicalOut == canonicalStagingRoot ||
                                canonicalOut.startsWith(canonicalStagingPrefix)
                            if (!isInsideStaging) {
                                return false
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                                    var read: Int
                                    while (zis.read(buffer).also { read = it } != -1) {
                                        out.write(buffer, 0, read)
                                    }
                                    out.flush()
                                }
                                if (entry.time > 0L) {
                                    outFile.setLastModified(entry.time)
                                }
                                extractedFiles++
                                if (category == ArmsX3SaveLayout.SaveCategory.SAVE_STATE &&
                                    ArmsX3SaveLayout.isSaveStateFileName(outFile.name)
                                ) {
                                    primaryStateCount++
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (extractedFiles == 0 ||
                (category == ArmsX3SaveLayout.SaveCategory.SAVE_STATE && primaryStateCount == 0)
            ) {
                return false
            }

            val stagedTopLevel = stagingDir.listFiles().orEmpty().sortedBy { it.name }
            if (stagedTopLevel.isEmpty()) {
                return false
            }

            val existingToReplace = when (category) {
                ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> findArmsX3SaveDataDirs(targetSubdir, normalized)
                ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> findArmsX3SaveStateDirs(targetSubdir, normalized)
            }
            val replaceableLowerNames = existingToReplace.mapTo(HashSet()) { it.name.lowercase() }
            val existingByLowerName = targetSubdir.listFiles().orEmpty()
                .associateBy { it.name.lowercase() }
            for (stagedItem in stagedTopLevel) {
                val lowerName = stagedItem.name.lowercase()
                if (existingByLowerName[lowerName] != null && lowerName !in replaceableLowerNames) {
                    return false
                }
            }

            if (existingToReplace.isNotEmpty()) {
                val oldContainer = File(targetSubdir, ".edensync_old_${normalized}_$timestamp")
                if (!oldContainer.mkdirs()) return false
                displacedBackupDir = oldContainer
                for (existing in existingToReplace) {
                    if (!displaceExistingEntry(existing, oldContainer, displacedNames)) {
                        rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                        return false
                    }
                }
            }

            for (stagedItem in stagedTopLevel) {
                val dest = File(targetSubdir, stagedItem.name)
                if (dest.exists()) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
                placedTargets.add(dest)
                val moved = stagedItem.renameTo(dest) ||
                    runCatching {
                        stagedItem.copyRecursively(dest, overwrite = true)
                    }.getOrDefault(false)
                if (!moved) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
            }

            displacedBackupDir?.let { cleanupDisplacedDir(targetSubdir, it) }
            return true
        } catch (_: Exception) {
            rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
            return false
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    /**
     * Comprueba si el directorio de destino de ARMSX3 (o un ancestro existente como `dev_hdd0`)
     * carece de permiso de escritura para el proceso actual (p. ej. Shizuku `shell` UID 2000
     * frente a directorios `drwxr-s---` / `02750` creados por RPCS3 en `Android/data/com.armsx3`).
     */
    fun isArmsX3ImportDirReadOnly(filesDir: File, titleId: String): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return false
        val targetSubdir = resolveArmsX3ImportDir(filesDir, category, normalized)
        if (targetSubdir != null) {
            return targetSubdir.isDirectory && !canCreateChildDir(targetSubdir)
        }
        if (!filesDir.exists() || !filesDir.isDirectory) return false
        val filesBase = resolveArmsX3FilesBase(filesDir)
        val probeDirs = buildList {
            when (category) {
                ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                    addAll(resolveArmsX3SaveDataDirs(filesDir))
                    val configDir = findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)
                    val configHdd0 = configDir?.let {
                        findOrCreateChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
                    }
                    val directHdd0 = findOrCreateChildDir(filesBase, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
                    val hdd0 = configHdd0 ?: directHdd0
                    val home = hdd0?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false) }
                    if (home != null) add(home)
                    if (hdd0 != null) add(hdd0)
                    if (configDir != null) add(configDir)
                }
                ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                    addAll(resolveArmsX3SaveStateRoots(filesDir))
                    findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)?.let(::add)
                }
            }
            add(filesBase)
        }
        return probeDirs.any { it.isDirectory && !canCreateChildDir(it) }
    }

    private fun canCreateChildDir(dir: File): Boolean {
        if (!dir.canWrite()) return false
        val probe = File(dir, ".edensync_probe_${System.nanoTime()}")
        return if (probe.mkdir()) {
            probe.delete()
            true
        } else {
            false
        }
    }

    private fun resolveArmsX3FilesBase(rootDir: File): File {
        val rootName = rootDir.name
        val hasDirectLayout = rootDir.listFiles()?.any {
            it.isDirectory && (
                it.name.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) ||
                    it.name.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) ||
                    it.name.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                    it.name.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true)
                )
        } == true
        return if (!hasDirectLayout && !rootName.equals("files", ignoreCase = true)) {
            val filesChild = File(rootDir, "files")
            if (filesChild.isDirectory) filesChild else rootDir
        } else {
            rootDir
        }
    }

    private fun resolveArmsX3SaveDataDirs(rootDir: File): List<File> {
        val rootName = rootDir.name
        when {
            rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ->
                return if (rootDir.isDirectory) listOf(rootDir) else emptyList()
            rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) ->
                return emptyList()
            ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                return listOfNotNull(findOrCreateChildDir(rootDir, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false))
            rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ->
                return collectUserSaveDataDirs(rootDir)
            rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) -> {
                val home = findOrCreateChildDir(rootDir, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false)
                    ?: return emptyList()
                return collectUserSaveDataDirs(home)
            }
            rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) -> {
                val hdd0 = findOrCreateChildDir(rootDir, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
                    ?: return emptyList()
                val home = findOrCreateChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false)
                    ?: return emptyList()
                return collectUserSaveDataDirs(home)
            }
        }

        val filesBase = resolveArmsX3FilesBase(rootDir)
        val candidates = mutableListOf<File>()
        findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)
            ?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false) }
            ?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false) }
            ?.let { candidates.addAll(collectUserSaveDataDirs(it)) }
        findOrCreateChildDir(filesBase, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
            ?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false) }
            ?.let { candidates.addAll(collectUserSaveDataDirs(it)) }
        return candidates.distinctBy { it.absolutePath }
    }

    private fun collectUserSaveDataDirs(homeDir: File): List<File> =
        homeDir.listFiles().orEmpty()
            .filter { it.isDirectory && ArmsX3SaveLayout.isUserIdDirName(it.name) }
            .sortedBy { it.name }
            .mapNotNull { userDir ->
                findOrCreateChildDir(userDir, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false)
            }

    private fun resolveArmsX3SaveStateRoots(rootDir: File): List<File> {
        val rootName = rootDir.name
        when {
            rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) ->
                return if (rootDir.isDirectory) listOf(rootDir) else emptyList()
            rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ||
                ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                return emptyList()
            rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) ->
                return listOfNotNull(
                    findOrCreateChildDir(rootDir, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false)
                )
        }

        val filesBase = resolveArmsX3FilesBase(rootDir)
        return buildList {
            findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)
                ?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false) }
                ?.let(::add)
            findOrCreateChildDir(filesBase, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false)?.let(::add)
            findOrCreateChildDir(filesBase, ArmsX3SaveLayout.LEGACY_SSTATES_DIR, createIfMissing = false)?.let(::add)
        }.distinctBy { it.absolutePath }
    }

    private fun resolveArmsX3ImportDir(
        rootDir: File,
        category: ArmsX3SaveLayout.SaveCategory,
        normalizedTitleId: String
    ): File? {
        val rootName = rootDir.name
        return when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                val existingDirs = resolveArmsX3SaveDataDirs(rootDir)
                existingDirs
                    .mapNotNull { dir ->
                        val matches = findArmsX3SaveDataDirs(dir, normalizedTitleId)
                        if (matches.isEmpty()) null else dir to computeDirectoriesGroupStats(matches).lastModifiedMs
                    }
                    .maxByOrNull { it.second }
                    ?.first
                    ?.let { return it }

                if (existingDirs.isNotEmpty()) {
                    return selectPreferredSaveDataDir(existingDirs)
                }

                when {
                    rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ->
                        if (rootDir.exists() || rootDir.mkdirs()) rootDir else null
                    rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) -> null
                    ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                        findOrCreateChildDir(rootDir, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = true)
                    rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ->
                        resolveOrCreateUserSaveDataDir(rootDir)
                    rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) -> {
                        val home = findOrCreateChildDir(rootDir, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDir(home)
                    }
                    rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) -> {
                        val hdd0 = findOrCreateChildDir(rootDir, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = true)
                            ?: return null
                        val home = findOrCreateChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDir(home)
                    }
                    else -> {
                        val filesBase = resolveArmsX3FilesBase(rootDir)
                        val existingDirectHdd0 = findOrCreateChildDir(
                            filesBase,
                            ArmsX3SaveLayout.DEV_HDD0_DIR,
                            createIfMissing = false
                        )
                        val existingConfigHdd0 = findOrCreateChildDir(
                            filesBase,
                            ArmsX3SaveLayout.CONFIG_DIR,
                            createIfMissing = false
                        )?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false) }
                        val hdd0 = existingConfigHdd0
                            ?: existingDirectHdd0
                            ?: findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = true)
                                ?.let { findOrCreateChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = true) }
                            ?: return null
                        val home = findOrCreateChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDir(home)
                    }
                }
            }
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                val existingRoots = resolveArmsX3SaveStateRoots(rootDir)
                existingRoots
                    .mapNotNull { root ->
                        val matches = findArmsX3SaveStateDirs(root, normalizedTitleId).filter(::containsPs3SaveStateFile)
                        if (matches.isEmpty()) null else root to computeDirectoriesGroupStats(matches).lastModifiedMs
                    }
                    .maxByOrNull { it.second }
                    ?.first
                    ?.let { return it }

                if (existingRoots.isNotEmpty()) {
                    return existingRoots.first()
                }

                when {
                    rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) ->
                        if (rootDir.exists() || rootDir.mkdirs()) rootDir else null
                    rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ||
                        ArmsX3SaveLayout.isUserIdDirName(rootName) -> null
                    rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) ->
                        findOrCreateChildDir(rootDir, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = true)
                    else -> {
                        val filesBase = resolveArmsX3FilesBase(rootDir)
                        val config = findOrCreateChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = true)
                            ?: return null
                        findOrCreateChildDir(config, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = true)
                    }
                }
            }
        }
    }

    private fun selectPreferredSaveDataDir(dirs: List<File>): File =
        dirs.maxWith(
            compareBy<File> { dir ->
                dir.listFiles().orEmpty().count { it.isDirectory && !ArmsX3SaveLayout.isIgnoredEntryName(it.name) }
            }.thenBy { dir ->
                if (dir.parentFile?.name == ArmsX3SaveLayout.DEFAULT_USER_ID) 1 else 0
            }.thenByDescending { dir ->
                dir.parentFile?.name.orEmpty()
            }
        )

    private fun resolveOrCreateUserSaveDataDir(homeDir: File): File? {
        val userDirs = homeDir.listFiles().orEmpty()
            .filter { it.isDirectory && ArmsX3SaveLayout.isUserIdDirName(it.name) }
        val existingUser = userDirs.maxWithOrNull(
            compareBy<File> { user ->
                val sd = findOrCreateChildDir(user, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false)
                sd?.listFiles().orEmpty().count { it.isDirectory && !ArmsX3SaveLayout.isIgnoredEntryName(it.name) }
            }.thenBy { user ->
                if (user.name == ArmsX3SaveLayout.DEFAULT_USER_ID) 1 else 0
            }.thenByDescending { it.name }
        )
        val userDir = existingUser
            ?: findOrCreateChildDir(homeDir, ArmsX3SaveLayout.DEFAULT_USER_ID, createIfMissing = true)
            ?: return null
        return findOrCreateChildDir(userDir, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = true)
    }

    private fun areAllPs3StatesPreCompressed(dirs: List<File>): Boolean {
        var foundAnyState = false
        fun check(dir: File): Boolean {
            for (child in dir.listFiles().orEmpty()) {
                if (child.isDirectory) {
                    if (!check(child)) return false
                } else if (ArmsX3SaveLayout.isSaveStateFileName(child.name)) {
                    foundAnyState = true
                    if (!ArmsX3SaveLayout.isCompressedSaveStateFileName(child.name)) return false
                }
            }
            return true
        }
        return dirs.all(::check) && foundAnyState
    }

    private fun findArmsX3SaveDataDirs(savedataDir: File, normalizedTitleId: String): List<File> =
        savedataDir.listFiles().orEmpty().filter { child ->
            child.isDirectory && ArmsX3SaveLayout.saveDataTitleIdForDir(child.name) == normalizedTitleId
        }

    private fun findArmsX3SaveStateDirs(statesRoot: File, normalizedTitleId: String): List<File> =
        statesRoot.listFiles().orEmpty().filter { child ->
            child.isDirectory && ArmsX3SaveLayout.saveStateTitleIdForDir(child.name) == normalizedTitleId
        }

    private fun containsPs3SaveStateFile(gameStateDir: File): Boolean {
        val direct = gameStateDir.listFiles().orEmpty()
        if (direct.any { it.isFile && ArmsX3SaveLayout.isSaveStateFileName(it.name) }) return true
        val slotsDir = direct.firstOrNull {
            it.isDirectory && it.name.equals(ArmsX3SaveLayout.SLOTS_SUBDIR, ignoreCase = true)
        }
        return slotsDir?.listFiles().orEmpty().any { it.isFile && ArmsX3SaveLayout.isSaveStateFileName(it.name) }
    }

    private data class Ps3SaveDataMetadata(
        val containedTitleIds: List<String>,
        val detectedTitle: String?
    )

    private fun extractPs3SaveDataMetadata(dirs: List<File>): Ps3SaveDataMetadata {
        val serials = linkedSetOf<String>()
        var detectedTitle: String? = null
        for (dir in dirs.sortedBy { it.name }) {
            val sfoFile = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.equals("PARAM.SFO", ignoreCase = true)
            } ?: continue
            val sfo = Ps3ParamSfoInspector.readFile(sfoFile)
            val rawId = sfo["TITLE_ID"]?.takeIf { it.isNotBlank() }
                ?: sfo["SAVEDATA_DIRECTORY"]?.takeIf { it.isNotBlank() }
            rawId?.let(ArmsX3SaveLayout::extractPs3Serial)?.let(serials::add)
            if (detectedTitle == null) {
                detectedTitle = Ps3ParamSfoInspector.sanitizeGameTitle(sfo["TITLE"])
            }
        }
        return Ps3SaveDataMetadata(
            containedTitleIds = serials.toList(),
            detectedTitle = detectedTitle
        )
    }

    private fun computeDirectoriesGroupStats(dirs: List<File>): DirStats {
        var maxModified = 0L
        var totalSize = 0L
        var count = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)

        fun walk(current: File, relPrefix: String) {
            val children = current.listFiles()?.sortedBy { it.name }.orEmpty()
            for (child in children) {
                val relPath = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (child.isDirectory) {
                    val dirMod = child.lastModified()
                    if (dirMod > maxModified) maxModified = dirMod
                    walk(child, relPath)
                } else {
                    count++
                    val len = child.length()
                    val mod = child.lastModified()
                    totalSize += len
                    if (mod > maxModified) maxModified = mod

                    digest.update(relPath.toByteArray(Charsets.UTF_8))
                    digest.update(len.toString().toByteArray(Charsets.UTF_8))
                    BufferedInputStream(FileInputStream(child)).use { input ->
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            digest.update(buffer, 0, read)
                        }
                    }
                }
            }
        }

        for (dir in dirs.sortedBy { it.name }) {
            if (!dir.isDirectory) continue
            val rootMod = dir.lastModified()
            if (rootMod > maxModified) maxModified = rootMod
            walk(dir, dir.name)
        }
        val hashHex = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
        return DirStats(
            lastModifiedMs = maxModified,
            totalSizeBytes = totalSize,
            fileCount = count,
            contentHash = hashHex
        )
    }

    fun scanArmsX2Saves(
        filesDir: File,
        source: LocalSaveSource = LocalSaveSource.ARMSX2
    ): List<LocalSaveGame> {
        if (!filesDir.exists() || !filesDir.isDirectory) return emptyList()
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        val memcardsDir = resolveArmsX2Subdir(filesDir, ArmsX2SaveLayout.SaveCategory.MEMCARD, createIfMissing = false)
        if (memcardsDir != null && memcardsDir.isDirectory) {
            for (entry in memcardsDir.listFiles().orEmpty()) {
                val titleId = ArmsX2SaveLayout.memcardTitleIdForEntry(entry.name, entry.isDirectory) ?: continue
                val stats = computeArmsX2MemcardStats(entry)
                if (stats.fileCount == 0) continue
                val inspection = inspectArmsX2Memcard(entry)
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source,
                    containedTitleIds = inspection.gameSerials,
                    isEmptyContainer = inspection.isValidPs2Image && inspection.isEmpty
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        val sstatesDir = resolveArmsX2Subdir(filesDir, ArmsX2SaveLayout.SaveCategory.SAVE_STATE, createIfMissing = false)
        if (sstatesDir != null && sstatesDir.isDirectory) {
            val grouped = linkedMapOf<String, MutableList<File>>()
            for (child in sstatesDir.listFiles().orEmpty()) {
                if (!child.isFile) continue
                val titleId = ArmsX2SaveLayout.saveStateTitleIdForFile(child.name) ?: continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, files) in grouped) {
                val stats = computeFileGroupStats(files)
                if (stats.fileCount == 0) continue
                savesByTitle[titleId] = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source
                )
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    fun scanSingleArmsX2Save(
        filesDir: File,
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.ARMSX2
    ): LocalSaveGame? {
        if (!filesDir.exists() || !filesDir.isDirectory) return null
        val normalized = titleId.trim().uppercase()
        val category = ArmsX2SaveLayout.categoryOf(normalized) ?: return null
        val subdir = resolveArmsX2Subdir(filesDir, category, createIfMissing = false) ?: return null
        if (!subdir.isDirectory) return null

        return when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> {
                var latest: LocalSaveGame? = null
                for (entry in findArmsX2MemcardEntries(subdir, normalized)) {
                    val stats = computeArmsX2MemcardStats(entry)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX2Memcard(entry)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = source,
                        containedTitleIds = inspection.gameSerials,
                        isEmptyContainer = inspection.isValidPs2Image && inspection.isEmpty
                    )
                    if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                        latest = candidate
                    }
                }
                latest
            }
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> {
                val files = findArmsX2SaveStateFiles(subdir, normalized)
                if (files.isEmpty()) return null
                val stats = computeFileGroupStats(files)
                if (stats.fileCount == 0) return null
                LocalSaveGame(
                    titleId = normalized,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source
                )
            }
        }
    }

    fun exportArmsX2SaveToZip(filesDir: File, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX2SaveLayout.categoryOf(normalized) ?: return false
        val subdir = resolveArmsX2Subdir(filesDir, category, createIfMissing = false) ?: return false
        if (!subdir.isDirectory) return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedCount = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> {
                val candidates = findArmsX2MemcardEntries(subdir, normalized)
                val targetEntry = when {
                    candidates.isEmpty() -> return false
                    candidates.size == 1 -> candidates.first()
                    else -> candidates.maxByOrNull { computeArmsX2MemcardStats(it).lastModifiedMs } ?: return false
                }
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    if (targetEntry.isDirectory) {
                        val dirEntry = ZipEntry("${targetEntry.name}/").apply {
                            val mod = targetEntry.lastModified()
                            if (mod > 0L) time = mod
                        }
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                        zipDirectory(targetEntry, targetEntry.name, zos, buffer)
                    } else {
                        zipSingleFile(targetEntry, targetEntry.name, zos, buffer)
                    }
                }
            }
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> {
                val files = findArmsX2SaveStateFiles(subdir, normalized).sortedBy { it.name }
                if (files.isEmpty()) return false
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    // Los archivos .p2s ya vienen comprimidos internamente; evitar recomprimirlos ahorra CPU y batería
                    zos.setLevel(Deflater.NO_COMPRESSION)
                    var count = 0
                    for (file in files) {
                        count += zipSingleFile(file, file.name, zos, buffer)
                    }
                    count
                }
            }
        }

        if (zippedCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    fun importArmsX2SaveFromZip(filesDir: File, titleId: String, sourceZipFile: File): Boolean {
        if (!sourceZipFile.exists() || sourceZipFile.length() <= 22L) return false
        val normalized = titleId.trim().uppercase()
        val category = ArmsX2SaveLayout.categoryOf(normalized) ?: return false
        val targetSubdir = resolveArmsX2Subdir(filesDir, category, createIfMissing = true) ?: return false

        val timestamp = System.currentTimeMillis()
        val stagingDir = File(targetSubdir, ".tmp_${normalized}_$timestamp")
        if (!stagingDir.mkdirs()) return false

        var displacedBackupDir: File? = null
        val displacedNames = mutableListOf<String>()
        val placedTargets = mutableListOf<File>()
        try {
            val canonicalStagingRoot = stagingDir.canonicalPath
            val canonicalStagingPrefix = canonicalStagingRoot + File.separator
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var extractedFiles = 0

            ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        if (!ArmsX2SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                            return false
                        }
                        val entryPath = ArmsX2SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalized)
                        if (entryPath.isNotEmpty()) {
                            if (!ArmsX2SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalized)) {
                                return false
                            }
                            val outFile = File(stagingDir, entryPath)
                            val canonicalOut = outFile.canonicalPath
                            val isInsideStaging = canonicalOut == canonicalStagingRoot ||
                                canonicalOut.startsWith(canonicalStagingPrefix)
                            if (!isInsideStaging) {
                                return false
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                                    var read: Int
                                    while (zis.read(buffer).also { read = it } != -1) {
                                        out.write(buffer, 0, read)
                                    }
                                    out.flush()
                                }
                                if (entry.time > 0L) {
                                    outFile.setLastModified(entry.time)
                                }
                                extractedFiles++
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (extractedFiles == 0) {
                return false
            }

            val stagedTopLevel = stagingDir.listFiles().orEmpty().sortedBy { it.name }
            if (stagedTopLevel.isEmpty()) {
                return false
            }

            // Todas las entradas ya están validadas para pertenecer a `normalized`, por lo que
            // únicamente se reemplazan los elementos existentes pertenecientes al mismo `titleId`.
            val existingToReplace = when (category) {
                ArmsX2SaveLayout.SaveCategory.MEMCARD -> findArmsX2MemcardEntries(targetSubdir, normalized)
                ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> findArmsX2SaveStateFiles(targetSubdir, normalized)
            }
            val replaceableLowerNames = existingToReplace.mapTo(HashSet()) { it.name.lowercase() }
            val existingByLowerName = targetSubdir.listFiles().orEmpty()
                .associateBy { it.name.lowercase() }
            for (stagedItem in stagedTopLevel) {
                val lowerName = stagedItem.name.lowercase()
                if (existingByLowerName[lowerName] != null && lowerName !in replaceableLowerNames) {
                    // Evitar sobrescribir un archivo/carpeta perteneciente a otro titleId o formato
                    // (p. ej. archivo `Mcd001.ps2` vs Folder Memory Card `Mcd001.ps2/`).
                    return false
                }
            }

            if (existingToReplace.isNotEmpty()) {
                val oldContainer = File(targetSubdir, ".edensync_old_${normalized}_$timestamp")
                if (!oldContainer.mkdirs()) return false
                displacedBackupDir = oldContainer
                for (existing in existingToReplace) {
                    val destOld = File(oldContainer, existing.name)
                    if (existing.renameTo(destOld)) {
                        displacedNames.add(existing.name)
                    } else if (!existing.deleteRecursively()) {
                        rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                        return false
                    }
                }
            }

            for (stagedItem in stagedTopLevel) {
                val dest = File(targetSubdir, stagedItem.name)
                if (dest.exists()) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
                // Registrar antes de copiar para que cualquier copia parcial también se limpie en rollback
                placedTargets.add(dest)
                val moved = stagedItem.renameTo(dest) ||
                    runCatching {
                        stagedItem.copyRecursively(dest, overwrite = true)
                    }.getOrDefault(false)
                if (!moved) {
                    rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
                    return false
                }
            }

            displacedBackupDir?.let { cleanupDisplacedDir(targetSubdir, it) }
            return true
        } catch (_: Exception) {
            rollbackArmsX2Import(targetSubdir, placedTargets, displacedBackupDir, displacedNames)
            return false
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    internal fun rollbackArmsX2Import(
        targetSubdir: File,
        placedTargets: List<File>,
        displacedBackupDir: File?,
        displacedNames: List<String>
    ) {
        placedTargets.forEach { placed ->
            if (placed.exists()) {
                runCatching { placed.deleteRecursively() }
            }
        }
        if (displacedBackupDir != null && displacedBackupDir.exists()) {
            for (name in displacedNames) {
                val oldEntry = File(displacedBackupDir, name)
                val originalLoc = File(targetSubdir, name)
                if (!oldEntry.exists()) continue
                runCatching {
                    if (originalLoc.exists()) {
                        originalLoc.deleteRecursively()
                    }
                    val restored = !originalLoc.exists() && oldEntry.renameTo(originalLoc)
                    if (!restored && oldEntry.copyRecursively(originalLoc, overwrite = true)) {
                        oldEntry.deleteRecursively()
                    }
                }
            }
            if (displacedBackupDir.listFiles().isNullOrEmpty()) {
                runCatching { displacedBackupDir.delete() }
            }
        }
    }

    private fun resolveArmsX2Subdir(
        rootDir: File,
        category: ArmsX2SaveLayout.SaveCategory,
        createIfMissing: Boolean
    ): File? {
        val targetName = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> ArmsX2SaveLayout.MEMCARDS_DIR
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> ArmsX2SaveLayout.SSTATES_DIR
        }
        val otherName = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> ArmsX2SaveLayout.SSTATES_DIR
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> ArmsX2SaveLayout.MEMCARDS_DIR
        }

        if (rootDir.name.equals(targetName, ignoreCase = true)) {
            return if (rootDir.exists() || (createIfMissing && rootDir.mkdirs())) rootDir else null
        }
        if (rootDir.name.equals(otherName, ignoreCase = true)) {
            return null
        }

        // Comprobar primero si `rootDir` ya contiene directamente `memcards/` o `sstates/`
        val directTarget = rootDir.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(targetName, ignoreCase = true)
        }
        if (directTarget != null) return directTarget

        val hasDirectSiblingCategory = rootDir.listFiles()?.any {
            it.isDirectory && it.name.equals(otherName, ignoreCase = true)
        } == true

        val filesBase = if (!hasDirectSiblingCategory && !rootDir.name.equals("files", ignoreCase = true)) {
            val filesChild = File(rootDir, "files")
            if (filesChild.isDirectory) filesChild else rootDir
        } else {
            rootDir
        }

        val existing = filesBase.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(targetName, ignoreCase = true)
        }
        if (existing != null) return existing
        if (!createIfMissing) return null

        if (!filesBase.exists() && !filesBase.mkdirs()) return null
        val created = File(filesBase, targetName)
        return if (created.exists() || created.mkdirs()) created else null
    }

    private fun findArmsX2MemcardEntries(memcardsDir: File, normalizedTitleId: String): List<File> =
        memcardsDir.listFiles().orEmpty().filter { child ->
            ArmsX2SaveLayout.memcardTitleIdForEntry(child.name, child.isDirectory) == normalizedTitleId
        }

    private fun findArmsX2SaveStateFiles(sstatesDir: File, normalizedTitleId: String): List<File> =
        sstatesDir.listFiles().orEmpty().filter { child ->
            child.isFile && ArmsX2SaveLayout.saveStateTitleIdForFile(child.name) == normalizedTitleId
        }

    private fun zipSingleFile(
        file: File,
        entryPath: String,
        zos: ZipOutputStream,
        buffer: ByteArray
    ): Int {
        val entry = ZipEntry(entryPath).apply {
            val mod = file.lastModified()
            if (mod > 0L) time = mod
        }
        zos.putNextEntry(entry)
        BufferedInputStream(FileInputStream(file)).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                zos.write(buffer, 0, read)
            }
        }
        zos.closeEntry()
        return 1
    }

    private fun inspectArmsX2Memcard(entry: File): Ps2MemcardInspection =
        if (entry.isDirectory) {
            val childDirNames = entry.listFiles()
                ?.filter { it.isDirectory }
                ?.map { it.name }
                .orEmpty()
            Ps2MemcardInspector.inspectFolderEntryNames(childDirNames)
        } else {
            Ps2MemcardInspector.inspectFile(entry)
        }

    private fun computeArmsX2MemcardStats(entry: File): DirStats =
        if (entry.isDirectory) {
            computeDirectoryStats(entry, initialRelPrefix = entry.name)
        } else {
            computeFileGroupStats(listOf(entry))
        }

    private fun computeFileGroupStats(files: List<File>): DirStats {
        var maxModified = 0L
        var totalSize = 0L
        var count = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)

        for (file in files.sortedBy { it.name }) {
            if (!file.isFile) continue
            count++
            val len = file.length()
            val mod = file.lastModified()
            totalSize += len
            if (mod > maxModified) maxModified = mod

            digest.update(file.name.toByteArray(Charsets.UTF_8))
            digest.update(len.toString().toByteArray(Charsets.UTF_8))
            BufferedInputStream(FileInputStream(file)).use { input ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    digest.update(buffer, 0, read)
                }
            }
        }

        val hashHex = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
        return DirStats(
            lastModifiedMs = maxModified,
            totalSizeBytes = totalSize,
            fileCount = count,
            contentHash = hashHex
        )
    }

    private fun cleanupDisplacedDir(savesDir: File, displacedDir: File) {
        if (!displacedDir.exists()) return
        if (runCatching { displacedDir.deleteRecursively() }.getOrDefault(false) && !displacedDir.exists()) {
            return
        }
        // Si alguna subcarpeta interna carece de permiso g+w (p. ej. slot_00 con 2750 creado por
        // Banana Native), agrupar el residuo oculto bajo `.edensync_trash/` para no ensuciar `saves/`.
        runCatching {
            val trashRoot = File(savesDir, ".edensync_trash")
            if (trashRoot.exists() || trashRoot.mkdirs()) {
                displacedDir.renameTo(File(trashRoot, displacedDir.name))
            }
        }
    }

    fun toJsonArray(saves: List<LocalSaveGame>): String = JSONArray().apply {
        saves.forEach { put(toJsonObject(it)) }
    }.toString()

    fun fromJsonArray(
        raw: String?,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE
    ): List<LocalSaveGame> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(fromJsonObject(obj, source))
            }
        }
    }

    fun toJsonObject(save: LocalSaveGame): JSONObject = JSONObject().apply {
        put("titleId", save.titleId)
        if (save.userProfileId.isNotBlank()) {
            put("userProfileId", save.userProfileId)
        }
        put("lastModifiedMs", save.lastModifiedMs)
        put("totalSizeBytes", save.totalSizeBytes)
        put("fileCount", save.fileCount)
        put("contentHash", save.contentHash)
        if (save.containedTitleIds.isNotEmpty()) {
            put("containedTitleIds", JSONArray(save.containedTitleIds))
        }
        if (save.isEmptyContainer) {
            put("isEmptyContainer", true)
        }
        if (!save.detectedTitle.isNullOrBlank()) {
            put("detectedTitle", save.detectedTitle)
        }
    }

    fun fromJsonObject(
        obj: JSONObject,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE
    ): LocalSaveGame {
        val contained = obj.optJSONArray("containedTitleIds")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }.orEmpty()
        return LocalSaveGame(
            titleId = obj.getString("titleId"),
            userProfileId = obj.optString("userProfileId", ""),
            lastModifiedMs = obj.optLong("lastModifiedMs", 0L),
            totalSizeBytes = obj.optLong("totalSizeBytes", 0L),
            fileCount = obj.optInt("fileCount", 0),
            contentHash = obj.optString("contentHash", ""),
            source = source,
            containedTitleIds = contained,
            isEmptyContainer = obj.optBoolean("isEmptyContainer", false),
            detectedTitle = obj.optString("detectedTitle", "").trim().takeIf { it.isNotEmpty() }
        )
    }

    private fun findTitleDir(savesDir: File, normalizedTitleId: String): File? =
        savesDir.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(normalizedTitleId, ignoreCase = true)
        }

    private fun findAllTitleDirs(savesDir: File, normalizedTitleId: String): List<File> =
        savesDir.listFiles()?.filter {
            it.isDirectory && (
                it.name.equals(normalizedTitleId, ignoreCase = true) ||
                    it.name.startsWith("$normalizedTitleId (", ignoreCase = true)
                )
        }.orEmpty()

    private fun zipDirectory(
        dir: File,
        parentPath: String,
        zos: ZipOutputStream,
        buffer: ByteArray
    ): Int {
        var fileCount = 0
        val children = dir.listFiles()?.sortedBy { it.name }.orEmpty()
        for (child in children) {
            val entryPath = if (parentPath.isEmpty()) child.name else "$parentPath/${child.name}"
            if (child.isDirectory) {
                val dirEntry = ZipEntry("$entryPath/").apply {
                    val mod = child.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(dirEntry)
                zos.closeEntry()
                fileCount += zipDirectory(child, entryPath, zos, buffer)
            } else if (child.isFile) {
                val entry = ZipEntry(entryPath).apply {
                    val mod = child.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(entry)
                BufferedInputStream(FileInputStream(child)).use { input ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        zos.write(buffer, 0, read)
                    }
                }
                zos.closeEntry()
                if (!child.name.equals(".yuzu_save_size", ignoreCase = true)) {
                    fileCount++
                }
            }
        }
        return fileCount
    }

    private data class DirStats(
        val lastModifiedMs: Long,
        val totalSizeBytes: Long,
        val fileCount: Int,
        val contentHash: String
    )

    // Mismo algoritmo SHA-256 que EdenStorageManager.computeDirectoryStats para garantizar hashes idénticos
    private fun computeDirectoryStats(dir: File, initialRelPrefix: String = ""): DirStats {
        var maxModified = 0L
        var totalSize = 0L
        var count = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)

        fun walk(current: File, relPrefix: String) {
            val children = current.listFiles()?.sortedBy { it.name }.orEmpty()
            for (child in children) {
                val relPath = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (child.isDirectory) {
                    val dirMod = child.lastModified()
                    if (dirMod > maxModified) maxModified = dirMod
                    walk(child, relPath)
                } else {
                    val isYuzuMeta = child.name.equals(".yuzu_save_size", ignoreCase = true)
                    if (!isYuzuMeta) count++
                    val len = child.length()
                    val mod = child.lastModified()
                    totalSize += len
                    if (mod > maxModified && !isYuzuMeta) maxModified = mod

                    digest.update(relPath.toByteArray(Charsets.UTF_8))
                    digest.update(len.toString().toByteArray(Charsets.UTF_8))
                    BufferedInputStream(FileInputStream(child)).use { input ->
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            digest.update(buffer, 0, read)
                        }
                    }
                }
            }
        }

        walk(dir, initialRelPrefix)
        if (maxModified == 0L) {
            val rootMod = dir.lastModified()
            if (rootMod > 0L) maxModified = rootMod
        }
        val hashHex = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
        return DirStats(
            lastModifiedMs = maxModified,
            totalSizeBytes = totalSize,
            fileCount = count,
            contentHash = hashHex
        )
    }
}
