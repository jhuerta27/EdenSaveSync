package com.jotasoft.edensavesync.data.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EdenStorageManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        val EDEN_PACKAGES = listOf(
            "dev.eden.eden_emulator",
            "dev.eden.eden_emulator.ea",
            "org.yuzu.yuzu_emu"
        )
        const val PEANUTS_PACKAGE = "dev.nxnative.android.peanuts"
        const val BANANA_PACKAGE = "dev.bananative.android"
        const val ASTERWAKE_PACKAGE = "dev.asterwake.android"
        const val ARMSX2_PACKAGE = "come.nanodata.armsx2"
        private val HEX_16_REGEX = Regex("^[0-9A-Fa-f]{16}$")
        private val HEX_32_REGEX = Regex("^[0-9A-Fa-f]{32}$")
        private const val ZERO_USER_DIR = "0000000000000000"
        private const val IO_BUFFER_SIZE = 32 * 1024
    }

    fun detectInstalledEdenPackage(): String =
        EDEN_PACKAGES.firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        } ?: EDEN_PACKAGES.first()

    fun createOpenEdenFolderIntent(useEdenProvider: Boolean = false): Intent {
        val pkg = detectInstalledEdenPackage()
        val initialUri = if (useEdenProvider) {
            "content://$pkg.documents/tree/root".toUri()
        } else {
            val encodedPath = Uri.encode("Android/data/$pkg/files/nand/user/save")
            "content://com.android.externalstorage.documents/tree/primary%3A$encodedPath/document/primary%3A$encodedPath".toUri()
        }
        return createOpenTreeIntent(initialUri)
    }

    fun createOpenPeanutsFolderIntent(): Intent =
        createOpenFlatSavesFolderIntent(PEANUTS_PACKAGE)

    fun createOpenBananaFolderIntent(): Intent =
        createOpenFlatSavesFolderIntent(BANANA_PACKAGE)

    fun createOpenAsterwakeFolderIntent(): Intent =
        createOpenFlatSavesFolderIntent(ASTERWAKE_PACKAGE)

    fun createOpenArmsX2FolderIntent(): Intent {
        val encodedPath = Uri.encode("Android/data/$ARMSX2_PACKAGE/files")
        val initialUri =
            "content://com.android.externalstorage.documents/tree/primary%3A$encodedPath/document/primary%3A$encodedPath".toUri()
        return createOpenTreeIntent(initialUri)
    }

    private fun createOpenFlatSavesFolderIntent(packageName: String): Intent {
        val encodedPath = Uri.encode("Android/data/$packageName/files/saves")
        val initialUri =
            "content://com.android.externalstorage.documents/tree/primary%3A$encodedPath/document/primary%3A$encodedPath".toUri()
        return createOpenTreeIntent(initialUri)
    }

    private fun createOpenTreeIntent(initialUri: Uri): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
        }

    private fun resolveTitleContainers(rootDoc: DocumentFile, source: LocalSaveSource): List<DocumentFile> =
        when (source) {
            LocalSaveSource.EDEN -> resolveProfileContainers(rootDoc)
            LocalSaveSource.PEANUTS_NATIVE,
            LocalSaveSource.BANANA_NATIVE,
            LocalSaveSource.ASTERWAKE -> listOf(resolveFlatSavesDir(rootDoc))
            LocalSaveSource.ARMSX2 -> listOf(rootDoc)
        }

    private fun resolveFlatSavesDir(rootDoc: DocumentFile): DocumentFile {
        if (rootDoc.name.equals("saves", ignoreCase = true)) {
            return rootDoc
        }
        var current = rootDoc
        for (step in listOf("files", "saves")) {
            val child = current.findFileIgnoreCase(step)
            if (child != null && child.isDirectory) {
                current = child
            }
        }
        return current
    }

    private fun resolveProfileContainers(rootDoc: DocumentFile): List<DocumentFile> {
        val name = rootDoc.name.orEmpty()

        if (HEX_32_REGEX.matches(name) && !name.equals(ZERO_USER_DIR.repeat(2), ignoreCase = true)) {
            return listOf(rootDoc)
        }

        if (name.equals(ZERO_USER_DIR, ignoreCase = true)) {
            return findProfileDirsInsideZeroDir(rootDoc)
        }

        var current: DocumentFile? = rootDoc
        for (step in listOf("files", "nand", "user", "save", ZERO_USER_DIR)) {
            val child = current?.findFileIgnoreCase(step)
            if (child != null && child.isDirectory) {
                current = child
            }
        }

        if (current != null && current.name.equals(ZERO_USER_DIR, ignoreCase = true)) {
            return findProfileDirsInsideZeroDir(current)
        }

        val zeroChild = rootDoc.findFileIgnoreCase(ZERO_USER_DIR)
        if (zeroChild != null && zeroChild.isDirectory) {
            return findProfileDirsInsideZeroDir(zeroChild)
        }

        val directProfiles = findProfileDirsInsideZeroDir(rootDoc)
        if (directProfiles.isNotEmpty()) {
            return directProfiles
        }

        if (name.equals("save", ignoreCase = true)) {
            rootDoc.createDirectory(ZERO_USER_DIR)?.let { createdZero ->
                return findProfileDirsInsideZeroDir(createdZero)
            }
        }

        return listOf(rootDoc)
    }

    private fun findProfileDirsInsideZeroDir(container: DocumentFile): List<DocumentFile> =
        container.listFiles().filter {
            it.isDirectory &&
                HEX_32_REGEX.matches(it.name.orEmpty()) &&
                !it.name.equals(ZERO_USER_DIR.repeat(2), ignoreCase = true)
        }

    private fun findTitleDirectory(containerDir: DocumentFile, titleId: String): DocumentFile? =
        containerDir.findFileIgnoreCase(titleId)
            ?: containerDir.listFiles().firstOrNull {
                it.isDirectory && it.name.orEmpty().startsWith("$titleId (", ignoreCase = true)
            }

    fun scanLocalSaves(
        treeUri: Uri,
        source: LocalSaveSource = LocalSaveSource.EDEN
    ): Pair<String, List<LocalSaveGame>> {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return "" to emptyList()
        if (source == LocalSaveSource.ARMSX2) {
            return "" to scanArmsX2Saves(rootDoc)
        }
        val containers = resolveTitleContainers(rootDoc, source)
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()
        var primaryProfileId = if (source == LocalSaveSource.EDEN) {
            containers.firstOrNull()?.name.orEmpty()
        } else {
            ""
        }

        for (container in containers) {
            val profileId = if (source == LocalSaveSource.EDEN) container.name.orEmpty() else ""
            for (titleDir in container.listFiles()) {
                val titleName = titleDir.name.orEmpty().substringBefore(" (").trim().uppercase()
                if (!titleDir.isDirectory || !HEX_16_REGEX.matches(titleName)) continue

                val stats = computeDirectoryStats(titleDir)
                if (stats.fileCount == 0) continue

                val candidate = LocalSaveGame(
                    titleId = titleName,
                    userProfileId = profileId,
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = source
                )

                val existing = savesByTitle[titleName]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleName] = candidate
                    if (source == LocalSaveSource.EDEN) {
                        primaryProfileId = profileId
                    }
                }
            }
        }

        return primaryProfileId to savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    fun scanSingleTitleSave(
        treeUri: Uri,
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.EDEN
    ): LocalSaveGame? {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (source == LocalSaveSource.ARMSX2) {
            return scanSingleArmsX2Save(rootDoc, titleId)
        }
        val normalizedTitleId = titleId.uppercase()
        var latest: LocalSaveGame? = null

        for (container in resolveTitleContainers(rootDoc, source)) {
            val titleDir = findTitleDirectory(container, normalizedTitleId) ?: continue
            val stats = computeDirectoryStats(titleDir)
            if (stats.fileCount == 0) continue

            val candidate = LocalSaveGame(
                titleId = normalizedTitleId,
                userProfileId = if (source == LocalSaveSource.EDEN) container.name.orEmpty() else "",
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

    fun exportTitleSaveToZip(
        treeUri: Uri,
        titleId: String,
        targetZipFile: File,
        source: LocalSaveSource = LocalSaveSource.EDEN
    ): Boolean {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        if (source == LocalSaveSource.ARMSX2) {
            return exportArmsX2SaveToZip(rootDoc, titleId, targetZipFile)
        }
        val candidates = resolveTitleContainers(rootDoc, source).mapNotNull { findTitleDirectory(it, titleId) }
        val titleDir = when {
            candidates.isEmpty() -> return false
            candidates.size == 1 -> candidates.first()
            else -> candidates.maxByOrNull { countSaveFiles(it) } ?: return false
        }

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedFileCount = ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
            zipDocumentDirectory(titleDir, "", zos, buffer)
        }
        if (zippedFileCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    fun importTitleSaveFromZip(
        treeUri: Uri,
        titleId: String,
        sourceZipFile: File,
        source: LocalSaveSource = LocalSaveSource.EDEN
    ): Boolean {
        if (!sourceZipFile.exists() || sourceZipFile.length() <= 22L) return false

        val normalizedTitleId = titleId.uppercase()
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        if (source == LocalSaveSource.ARMSX2) {
            return importArmsX2SaveFromZip(treeUri, rootDoc, normalizedTitleId, sourceZipFile)
        }

        createLocalBackupIfPresent(treeUri, normalizedTitleId, source)

        val targetContainerDir = when (source) {
            LocalSaveSource.EDEN -> resolveOrCreateActiveProfileDir(rootDoc)
            LocalSaveSource.PEANUTS_NATIVE,
            LocalSaveSource.BANANA_NATIVE,
            LocalSaveSource.ASTERWAKE -> resolveFlatSavesDir(rootDoc)
            LocalSaveSource.ARMSX2 -> null
        } ?: return false

        targetContainerDir.listFiles().forEach { child ->
            if (child.isDirectory && child.name.orEmpty().startsWith("$normalizedTitleId (", ignoreCase = true)) {
                deleteRecursively(child)
            }
        }

        val targetTitleDir = targetContainerDir.findFileIgnoreCase(normalizedTitleId)
            ?: targetContainerDir.createDirectory(normalizedTitleId)
            ?: return false

        targetTitleDir.listFiles().forEach(::deleteRecursively)

        val dirCache = mutableMapOf("" to targetTitleDir)

        fun resolveDir(relativePath: String): DocumentFile? {
            val normalized = relativePath.trim('/', '\\').replace('\\', '/')
            if (normalized.isEmpty()) return targetTitleDir
            dirCache[normalized]?.let { return it }

            var currentPath = ""
            var currentDoc: DocumentFile = targetTitleDir

            for (part in normalized.split('/').filter { it.isNotEmpty() }) {
                currentPath = if (currentPath.isEmpty()) part else "$currentPath/$part"
                val cached = dirCache[currentPath]
                val nextDoc = if (cached != null) {
                    cached
                } else {
                    val existing = currentDoc.findFile(part)
                    if (existing != null) {
                        if (!existing.isDirectory) {
                            throw IllegalStateException(
                                "Conflicto de ruta: ya existe un archivo llamado '$part' donde se esperaba una carpeta."
                            )
                        }
                        existing
                    } else {
                        currentDoc.createDirectory(part) ?: return null
                    }
                }
                dirCache[currentPath] = nextDoc
                currentDoc = nextDoc
            }
            return currentDoc
        }

        ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            val buffer = ByteArray(IO_BUFFER_SIZE)
            while (entry != null) {
                val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                if (cleanPath.isNotEmpty() && !cleanPath.contains("..")) {
                    val entryPath = if (cleanPath.startsWith("$normalizedTitleId/", ignoreCase = true)) {
                        cleanPath.substring(normalizedTitleId.length + 1)
                    } else {
                        cleanPath
                    }

                    if (entryPath.isNotEmpty()) {
                        if (entry.isDirectory) {
                            resolveDir(entryPath)
                        } else {
                            val lastSlash = entryPath.lastIndexOf('/')
                            val dirPath = if (lastSlash >= 0) entryPath.substring(0, lastSlash) else ""
                            val fileName = if (lastSlash >= 0) entryPath.substring(lastSlash + 1) else entryPath

                            val parentDir = resolveDir(dirPath)
                                ?: throw IllegalStateException("No se pudo preparar el directorio $dirPath para $fileName")

                            val ext = fileName.substringAfterLast('.', "").lowercase()
                            val mimeType = if (ext.isNotEmpty()) {
                                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                            } else {
                                "application/octet-stream"
                            }

                            val targetDoc = parentDir.createFile(mimeType, fileName)
                                ?: parentDir.createFile("application/octet-stream", fileName)
                                ?: parentDir.findFile(fileName)
                                ?: throw IllegalStateException("No se pudo crear el archivo $fileName en $dirPath")

                            context.contentResolver.openOutputStream(targetDoc.uri, "w")?.use { out ->
                                var read: Int
                                while (zis.read(buffer).also { read = it } != -1) {
                                    out.write(buffer, 0, read)
                                }
                                out.flush()
                            } ?: throw IllegalStateException("No se pudo abrir el stream de escritura para $fileName")
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return true
    }

    private fun backupDirFor(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): File = if (console == ConsolePlatform.SWITCH) {
        File(context.filesDir, "backups/${titleId.uppercase()}")
    } else {
        File(context.filesDir, "backups/${console.storageKey}/${titleId.uppercase()}")
    }

    private fun maxBackupsFor(console: ConsolePlatform): Int = when (console) {
        ConsolePlatform.PS2 -> 2
        ConsolePlatform.SWITCH,
        ConsolePlatform.SWITCH_2 -> 5
    }

    private fun createLocalBackupIfPresent(treeUri: Uri, titleId: String, source: LocalSaveSource): File? =
        runCatching {
            val backupDir = backupDirFor(titleId, source.console).apply { mkdirs() }
            val backupFile = File(backupDir, "backup_${System.currentTimeMillis()}.zip")
            val exported = exportTitleSaveToZip(treeUri, titleId, backupFile, source)
            if (!exported || backupFile.length() <= 22L) {
                if (backupFile.exists()) backupFile.delete()
                null
            } else {
                backupDir.listFiles { f -> f.extension == "zip" }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(maxBackupsFor(source.console))
                    ?.forEach { it.delete() }
                backupFile
            }
        }.getOrNull()

    fun getLocalBackupCount(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): Int = backupDirFor(titleId, console).listFiles { f -> f.extension == "zip" }?.size ?: 0

    fun saveBackupFromZip(
        titleId: String,
        sourceBackupZip: File,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ) {
        runCatching {
            if (!sourceBackupZip.exists() || sourceBackupZip.length() <= 22L) return
            val backupDir = backupDirFor(titleId, console).apply { mkdirs() }
            val backupFile = File(backupDir, "backup_${System.currentTimeMillis()}.zip")
            sourceBackupZip.copyTo(backupFile, overwrite = true)
            backupDir.listFiles { f -> f.extension == "zip" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(maxBackupsFor(console))
                ?.forEach { it.delete() }
        }
    }

    fun getLatestLocalBackupFile(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): File? =
        backupDirFor(titleId, console)
            .listFiles { f -> f.extension == "zip" }
            ?.maxByOrNull { it.lastModified() }

    private fun resolveOrCreateActiveProfileDir(rootDoc: DocumentFile): DocumentFile? {
        val profiles = resolveProfileContainers(rootDoc)
        if (profiles.isNotEmpty()) {
            return profiles.maxByOrNull { profile ->
                profile.listFiles().count { it.isDirectory && HEX_16_REGEX.matches(it.name.orEmpty()) }
            } ?: profiles.first()
        }

        val zeroDir = rootDoc.findFileIgnoreCase(ZERO_USER_DIR) ?: rootDoc
        val defaultProfileName = "00000001000000000000000000000000"
        return zeroDir.findFileIgnoreCase(defaultProfileName)
            ?: zeroDir.createDirectory(defaultProfileName)
    }

    private fun deleteRecursively(doc: DocumentFile) {
        if (doc.isDirectory) {
            doc.listFiles().forEach(::deleteRecursively)
        }
        doc.delete()
    }

    private fun countSaveFiles(dir: DocumentFile): Int {
        var count = 0
        for (child in dir.listFiles()) {
            if (child.isDirectory) {
                count += countSaveFiles(child)
            } else if (!child.name.equals(".yuzu_save_size", ignoreCase = true)) {
                count++
            }
        }
        return count
    }

    private fun zipDocumentDirectory(
        dir: DocumentFile,
        parentPath: String,
        zos: ZipOutputStream,
        buffer: ByteArray
    ): Int {
        var fileCount = 0
        val children = dir.listFiles().sortedBy { it.name.orEmpty() }
        for (child in children) {
            val childName = child.name ?: continue
            val entryPath = if (parentPath.isEmpty()) childName else "$parentPath/$childName"
            if (child.isDirectory) {
                val dirEntry = ZipEntry("$entryPath/").apply {
                    val mod = child.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(dirEntry)
                zos.closeEntry()
                fileCount += zipDocumentDirectory(child, entryPath, zos, buffer)
            } else if (child.isFile) {
                val entry = ZipEntry(entryPath).apply {
                    val mod = child.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(entry)
                val inputStream = context.contentResolver.openInputStream(child.uri)
                    ?: throw IOException("No se pudo abrir $entryPath para lectura")
                inputStream.use { input ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        zos.write(buffer, 0, read)
                    }
                }
                zos.closeEntry()
                if (!childName.equals(".yuzu_save_size", ignoreCase = true)) {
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

    private fun resolveArmsX2Subdir(
        rootDoc: DocumentFile,
        category: ArmsX2SaveLayout.SaveCategory,
        createIfMissing: Boolean
    ): DocumentFile? {
        val targetName = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> ArmsX2SaveLayout.MEMCARDS_DIR
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> ArmsX2SaveLayout.SSTATES_DIR
        }
        val otherName = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> ArmsX2SaveLayout.SSTATES_DIR
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> ArmsX2SaveLayout.MEMCARDS_DIR
        }

        val rootName = rootDoc.name.orEmpty()
        if (rootName.equals(targetName, ignoreCase = true)) {
            return rootDoc
        }
        if (rootName.equals(otherName, ignoreCase = true)) {
            return null
        }

        // Comprobar primero si `rootDoc` ya contiene directamente `memcards/` o `sstates/`
        val directTarget = rootDoc.findFileIgnoreCase(targetName)
        if (directTarget != null && directTarget.isDirectory) return directTarget

        val hasDirectSiblingCategory = rootDoc.findFileIgnoreCase(otherName)?.isDirectory == true

        val filesBase = if (!hasDirectSiblingCategory && !rootName.equals("files", ignoreCase = true)) {
            val filesChild = rootDoc.findFileIgnoreCase("files")
            if (filesChild != null && filesChild.isDirectory) filesChild else rootDoc
        } else {
            rootDoc
        }

        val existing = filesBase.findFileIgnoreCase(targetName)
        if (existing != null && existing.isDirectory) return existing
        if (!createIfMissing) return null
        return filesBase.createDirectory(targetName)
    }

    private fun scanArmsX2Saves(rootDoc: DocumentFile): List<LocalSaveGame> {
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        val memcardsDir = resolveArmsX2Subdir(rootDoc, ArmsX2SaveLayout.SaveCategory.MEMCARD, createIfMissing = false)
        if (memcardsDir != null && memcardsDir.isDirectory) {
            for (child in memcardsDir.listFiles()) {
                val childName = child.name ?: continue
                val titleId = ArmsX2SaveLayout.memcardTitleIdForEntry(childName, child.isDirectory) ?: continue
                val stats = computeArmsX2MemcardStats(child)
                if (stats.fileCount == 0) continue
                val inspection = inspectArmsX2MemcardDoc(child)
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX2,
                    containedTitleIds = inspection.gameSerials,
                    isEmptyContainer = inspection.isValidPs2Image && inspection.isEmpty
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        val sstatesDir = resolveArmsX2Subdir(rootDoc, ArmsX2SaveLayout.SaveCategory.SAVE_STATE, createIfMissing = false)
        if (sstatesDir != null && sstatesDir.isDirectory) {
            val grouped = linkedMapOf<String, MutableList<DocumentFile>>()
            for (child in sstatesDir.listFiles()) {
                if (!child.isFile) continue
                val childName = child.name ?: continue
                val titleId = ArmsX2SaveLayout.saveStateTitleIdForFile(childName) ?: continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, docs) in grouped) {
                val stats = computeDocumentGroupStats(docs)
                if (stats.fileCount == 0) continue
                savesByTitle[titleId] = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX2
                )
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun scanSingleArmsX2Save(rootDoc: DocumentFile, titleId: String): LocalSaveGame? {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX2SaveLayout.categoryOf(normalized) ?: return null
        val subdir = resolveArmsX2Subdir(rootDoc, category, createIfMissing = false) ?: return null

        return when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> {
                var latest: LocalSaveGame? = null
                for (child in findArmsX2MemcardDocs(subdir, normalized)) {
                    val stats = computeArmsX2MemcardStats(child)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX2MemcardDoc(child)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX2,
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
                val docs = findArmsX2SaveStateDocs(subdir, normalized)
                if (docs.isEmpty()) return null
                val stats = computeDocumentGroupStats(docs)
                if (stats.fileCount == 0) return null
                LocalSaveGame(
                    titleId = normalized,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX2
                )
            }
        }
    }

    private fun exportArmsX2SaveToZip(rootDoc: DocumentFile, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX2SaveLayout.categoryOf(normalized) ?: return false
        val subdir = resolveArmsX2Subdir(rootDoc, category, createIfMissing = false) ?: return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedFileCount = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> {
                val candidates = findArmsX2MemcardDocs(subdir, normalized)
                val targetDoc = when {
                    candidates.isEmpty() -> return false
                    candidates.size == 1 -> candidates.first()
                    else -> candidates.maxByOrNull { computeArmsX2MemcardStats(it).lastModifiedMs } ?: return false
                }
                val entryName = targetDoc.name ?: return false
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    if (targetDoc.isDirectory) {
                        val dirEntry = ZipEntry("$entryName/").apply {
                            val mod = targetDoc.lastModified()
                            if (mod > 0L) time = mod
                        }
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                        zipDocumentDirectory(targetDoc, entryName, zos, buffer)
                    } else {
                        zipSingleDocumentFile(targetDoc, entryName, zos, buffer)
                    }
                }
            }
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> {
                val docs = findArmsX2SaveStateDocs(subdir, normalized).sortedBy { it.name.orEmpty() }
                if (docs.isEmpty()) return false
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    // Los archivos .p2s ya vienen comprimidos internamente; evitar recomprimirlos ahorra CPU y batería
                    zos.setLevel(Deflater.NO_COMPRESSION)
                    var count = 0
                    for (doc in docs) {
                        val entryName = doc.name ?: continue
                        count += zipSingleDocumentFile(doc, entryName, zos, buffer)
                    }
                    count
                }
            }
        }

        if (zippedFileCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    private fun importArmsX2SaveFromZip(
        treeUri: Uri,
        rootDoc: DocumentFile,
        normalizedTitleId: String,
        sourceZipFile: File
    ): Boolean {
        val category = ArmsX2SaveLayout.categoryOf(normalizedTitleId) ?: return false

        // Validar integridad, Zip-Slip y pertenencia exacta al `normalizedTitleId` antes de crear backup o borrar
        if (!ArmsX2SaveLayout.validateZipFile(sourceZipFile, normalizedTitleId, isArmsX2 = true)) {
            return false
        }

        val targetSubdir = resolveArmsX2Subdir(rootDoc, category, createIfMissing = true) ?: return false

        val existingToDelete = when (category) {
            ArmsX2SaveLayout.SaveCategory.MEMCARD -> findArmsX2MemcardDocs(targetSubdir, normalizedTitleId)
            ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> findArmsX2SaveStateDocs(targetSubdir, normalizedTitleId)
        }
        val replaceableLowerNames = existingToDelete.mapNotNull { it.name?.lowercase() }.toSet()
        val existingByLowerName = targetSubdir.listFiles()
            .mapNotNull { doc -> doc.name?.lowercase()?.let { it to doc } }
            .toMap()
        val incomingTopLevelNames = collectArmsX2ZipTopLevelNames(sourceZipFile, normalizedTitleId)
        for (incomingName in incomingTopLevelNames) {
            val lower = incomingName.lowercase()
            val conflicting = existingByLowerName[lower]
            if (conflicting != null && lower !in replaceableLowerNames) {
                throw IllegalStateException(
                    "Conflicto de ruta con '${conflicting.name}': ya existe otro formato de tarjeta/partida con el mismo nombre."
                )
            }
        }
        val backupFile = if (existingToDelete.isNotEmpty()) {
            createLocalBackupIfPresent(treeUri, normalizedTitleId, LocalSaveSource.ARMSX2)
        } else {
            null
        }

        existingToDelete.forEach(::deleteRecursively)

        try {
            extractArmsX2ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, sourceZipFile)
            return true
        } catch (ex: Exception) {
            // Rollback best-effort en SAF usando la copia de seguridad recién creada
            if (backupFile != null && backupFile.exists()) {
                runCatching {
                    val partialToClean = when (category) {
                        ArmsX2SaveLayout.SaveCategory.MEMCARD -> findArmsX2MemcardDocs(targetSubdir, normalizedTitleId)
                        ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> findArmsX2SaveStateDocs(targetSubdir, normalizedTitleId)
                    }
                    partialToClean.forEach(::deleteRecursively)
                    extractArmsX2ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, backupFile)
                }
            }
            throw ex
        }
    }

    private fun extractArmsX2ZipIntoDocumentSubdir(
        targetSubdir: DocumentFile,
        normalizedTitleId: String,
        sourceZipFile: File
    ) {
        val dirCache = mutableMapOf("" to targetSubdir)
        fun resolveDir(relativePath: String): DocumentFile? {
            val normalized = relativePath.trim('/', '\\').replace('\\', '/')
            if (normalized.isEmpty()) return targetSubdir
            dirCache[normalized]?.let { return it }

            var currentPath = ""
            var currentDoc: DocumentFile = targetSubdir
            for (part in normalized.split('/').filter { it.isNotEmpty() }) {
                currentPath = if (currentPath.isEmpty()) part else "$currentPath/$part"
                val cached = dirCache[currentPath]
                val nextDoc = if (cached != null) {
                    cached
                } else {
                    val existing = currentDoc.findFile(part)
                    if (existing != null) {
                        if (!existing.isDirectory) {
                            throw IllegalStateException(
                                "Conflicto de ruta: ya existe un archivo llamado '$part' donde se esperaba una carpeta."
                            )
                        }
                        existing
                    } else {
                        currentDoc.createDirectory(part) ?: return null
                    }
                }
                dirCache[currentPath] = nextDoc
                currentDoc = nextDoc
            }
            return currentDoc
        }

        ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            val buffer = ByteArray(IO_BUFFER_SIZE)
            while (entry != null) {
                val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                if (cleanPath.isNotEmpty() && ArmsX2SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX2SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX2SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
                    ) {
                        if (entry.isDirectory) {
                            resolveDir(entryPath)
                        } else {
                            val lastSlash = entryPath.lastIndexOf('/')
                            val dirPath = if (lastSlash >= 0) entryPath.substring(0, lastSlash) else ""
                            val fileName = if (lastSlash >= 0) entryPath.substring(lastSlash + 1) else entryPath

                            val parentDir = resolveDir(dirPath)
                                ?: throw IllegalStateException("No se pudo preparar el directorio $dirPath para $fileName")

                            val ext = fileName.substringAfterLast('.', "").lowercase()
                            val mimeType = if (ext.isNotEmpty()) {
                                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                            } else {
                                "application/octet-stream"
                            }

                            val existingConflict = parentDir.findFile(fileName)
                            if (existingConflict != null && existingConflict.isDirectory) {
                                throw IllegalStateException(
                                    "Conflicto de ruta: ya existe una carpeta llamada '$fileName' donde se esperaba un archivo."
                                )
                            }

                            var targetDoc = parentDir.createFile(mimeType, fileName)
                                ?: parentDir.createFile("application/octet-stream", fileName)
                                ?: parentDir.findFile(fileName)
                                ?: throw IllegalStateException("No se pudo crear el archivo $fileName en $dirPath")

                            // Proteger frente a proveedores SAF OEM que añaden `.bin` a extensiones desconocidas (.ps2/.p2s)
                            if (targetDoc.name != fileName) {
                                if (targetDoc.renameTo(fileName)) {
                                    targetDoc = parentDir.findFile(fileName) ?: targetDoc
                                }
                            }

                            context.contentResolver.openOutputStream(targetDoc.uri, "w")?.use { out ->
                                var read: Int
                                while (zis.read(buffer).also { read = it } != -1) {
                                    out.write(buffer, 0, read)
                                }
                                out.flush()
                            } ?: throw IllegalStateException("No se pudo abrir el stream de escritura para $fileName")
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun collectArmsX2ZipTopLevelNames(
        sourceZipFile: File,
        normalizedTitleId: String
    ): Set<String> = buildSet {
        ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                if (cleanPath.isNotEmpty() && ArmsX2SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX2SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX2SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
                    ) {
                        val topLevel = entryPath.substringBefore('/').trim()
                        if (topLevel.isNotEmpty()) add(topLevel)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun findArmsX2MemcardDocs(memcardsDir: DocumentFile, normalizedTitleId: String): List<DocumentFile> =
        memcardsDir.listFiles().filter { child ->
            val name = child.name ?: return@filter false
            ArmsX2SaveLayout.memcardTitleIdForEntry(name, child.isDirectory) == normalizedTitleId
        }

    private fun findArmsX2SaveStateDocs(sstatesDir: DocumentFile, normalizedTitleId: String): List<DocumentFile> =
        sstatesDir.listFiles().filter { child ->
            val name = child.name ?: return@filter false
            child.isFile && ArmsX2SaveLayout.saveStateTitleIdForFile(name) == normalizedTitleId
        }

    private fun zipSingleDocumentFile(
        doc: DocumentFile,
        entryPath: String,
        zos: ZipOutputStream,
        buffer: ByteArray
    ): Int {
        val entry = ZipEntry(entryPath).apply {
            val mod = doc.lastModified()
            if (mod > 0L) time = mod
        }
        zos.putNextEntry(entry)
        val inputStream = context.contentResolver.openInputStream(doc.uri)
            ?: throw IOException("No se pudo abrir $entryPath para lectura")
        inputStream.use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                zos.write(buffer, 0, read)
            }
        }
        zos.closeEntry()
        return 1
    }

    private fun inspectArmsX2MemcardDoc(doc: DocumentFile): Ps2MemcardInspection {
        if (doc.isDirectory) {
            val childDirNames = doc.listFiles()
                .filter { it.isDirectory }
                .mapNotNull { it.name }
            return Ps2MemcardInspector.inspectFolderEntryNames(childDirNames)
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(doc.uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    val size = doc.length().takeIf { it > 0L } ?: pfd.statSize
                    Ps2MemcardInspector.inspectFileChannel(fis.channel, size)
                }
            }
        }.getOrNull() ?: Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
    }

    private fun computeArmsX2MemcardStats(doc: DocumentFile): DirStats =
        if (doc.isDirectory) {
            computeDirectoryStats(doc, initialRelPrefix = doc.name.orEmpty())
        } else {
            computeDocumentGroupStats(listOf(doc))
        }

    private fun computeDocumentGroupStats(docs: List<DocumentFile>): DirStats {
        var maxModified = 0L
        var totalSize = 0L
        var count = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)

        for (doc in docs.sortedBy { it.name.orEmpty() }) {
            val name = doc.name ?: continue
            if (!doc.isFile) continue
            count++
            val len = doc.length()
            val mod = doc.lastModified()
            totalSize += len
            if (mod > maxModified) maxModified = mod

            digest.update(name.toByteArray(Charsets.UTF_8))
            digest.update(len.toString().toByteArray(Charsets.UTF_8))
            val inputStream = context.contentResolver.openInputStream(doc.uri)
                ?: throw IOException("No se pudo abrir $name para calcular hash")
            inputStream.use { input ->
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

    private fun computeDirectoryStats(dir: DocumentFile, initialRelPrefix: String = ""): DirStats {
        var maxModified = 0L
        var totalSize = 0L
        var count = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)

        fun walk(current: DocumentFile, relPrefix: String) {
            val children = current.listFiles().sortedBy { it.name.orEmpty() }
            for (child in children) {
                val name = child.name ?: continue
                val relPath = if (relPrefix.isEmpty()) name else "$relPrefix/$name"
                if (child.isDirectory) {
                    val dirMod = child.lastModified()
                    if (dirMod > maxModified) maxModified = dirMod
                    walk(child, relPath)
                } else {
                    val isYuzuMeta = name.equals(".yuzu_save_size", ignoreCase = true)
                    if (!isYuzuMeta) count++
                    val len = child.length()
                    val mod = child.lastModified()
                    totalSize += len
                    if (mod > maxModified && !isYuzuMeta) maxModified = mod

                    digest.update(relPath.toByteArray(Charsets.UTF_8))
                    digest.update(len.toString().toByteArray(Charsets.UTF_8))
                    val inputStream = context.contentResolver.openInputStream(child.uri)
                        ?: throw IOException("No se pudo abrir $relPath para calcular hash")
                    inputStream.use { input ->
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

    private fun DocumentFile.findFileIgnoreCase(targetName: String): DocumentFile? =
        findFile(targetName)
            ?: listFiles().firstOrNull { it.name.equals(targetName, ignoreCase = true) }
}
