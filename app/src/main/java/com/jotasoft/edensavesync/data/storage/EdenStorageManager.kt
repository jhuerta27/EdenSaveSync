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
        const val ARMSX1_PACKAGE = "com.nanodata.armsx"
        const val ARMSX2_PACKAGE = "come.nanodata.armsx2"
        val ARMSX3_PACKAGES = listOf(
            "com.armsx3",
            "com.armsx3.play"
        )
        private val HEX_16_REGEX = Regex("^[0-9A-Fa-f]{16}$")
        private val HEX_32_REGEX = Regex("^[0-9A-Fa-f]{32}$")
        private const val ZERO_USER_DIR = "0000000000000000"
        private const val IO_BUFFER_SIZE = 32 * 1024
    }

    fun detectInstalledEdenPackage(): String =
        EDEN_PACKAGES.firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        } ?: EDEN_PACKAGES.first()

    fun detectInstalledArmsX3Package(): String =
        ARMSX3_PACKAGES.firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        } ?: ARMSX3_PACKAGES.first()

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

    fun createOpenArmsX1FolderIntent(): Intent {
        val encodedPath = Uri.encode("Android/data/$ARMSX1_PACKAGE/files")
        val initialUri =
            "content://com.android.externalstorage.documents/tree/primary%3A$encodedPath/document/primary%3A$encodedPath".toUri()
        return createOpenTreeIntent(initialUri)
    }

    fun createOpenArmsX2FolderIntent(): Intent {
        val encodedPath = Uri.encode("Android/data/$ARMSX2_PACKAGE/files")
        val initialUri =
            "content://com.android.externalstorage.documents/tree/primary%3A$encodedPath/document/primary%3A$encodedPath".toUri()
        return createOpenTreeIntent(initialUri)
    }

    fun createOpenArmsX3FolderIntent(): Intent {
        val pkg = detectInstalledArmsX3Package()
        val encodedPath = Uri.encode("Android/data/$pkg/files")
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
            LocalSaveSource.ARMSX1,
            LocalSaveSource.ARMSX2,
            LocalSaveSource.ARMSX3 -> listOf(rootDoc)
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
        if (source == LocalSaveSource.ARMSX1) {
            return "" to scanArmsX1Saves(rootDoc)
        }
        if (source == LocalSaveSource.ARMSX2) {
            return "" to scanArmsX2Saves(rootDoc)
        }
        if (source == LocalSaveSource.ARMSX3) {
            return "" to scanArmsX3Saves(rootDoc)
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
        if (source == LocalSaveSource.ARMSX1) {
            return scanSingleArmsX1Save(rootDoc, titleId)
        }
        if (source == LocalSaveSource.ARMSX2) {
            return scanSingleArmsX2Save(rootDoc, titleId)
        }
        if (source == LocalSaveSource.ARMSX3) {
            return scanSingleArmsX3Save(rootDoc, titleId)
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
        if (source == LocalSaveSource.ARMSX1) {
            return exportArmsX1SaveToZip(rootDoc, titleId, targetZipFile)
        }
        if (source == LocalSaveSource.ARMSX2) {
            return exportArmsX2SaveToZip(rootDoc, titleId, targetZipFile)
        }
        if (source == LocalSaveSource.ARMSX3) {
            return exportArmsX3SaveToZip(rootDoc, titleId, targetZipFile)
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
        if (source == LocalSaveSource.ARMSX1) {
            return importArmsX1SaveFromZip(treeUri, rootDoc, normalizedTitleId, sourceZipFile)
        }
        if (source == LocalSaveSource.ARMSX2) {
            return importArmsX2SaveFromZip(treeUri, rootDoc, normalizedTitleId, sourceZipFile)
        }
        if (source == LocalSaveSource.ARMSX3) {
            return importArmsX3SaveFromZip(treeUri, rootDoc, normalizedTitleId, sourceZipFile)
        }

        createLocalBackupIfPresent(treeUri, normalizedTitleId, source)

        val targetContainerDir = when (source) {
            LocalSaveSource.EDEN -> resolveOrCreateActiveProfileDir(rootDoc)
            LocalSaveSource.PEANUTS_NATIVE,
            LocalSaveSource.BANANA_NATIVE,
            LocalSaveSource.ASTERWAKE -> resolveFlatSavesDir(rootDoc)
            LocalSaveSource.ARMSX1,
            LocalSaveSource.ARMSX2,
            LocalSaveSource.ARMSX3 -> null
        } ?: return false

        targetContainerDir.listFiles().forEach { child ->
            if (child.isDirectory && child.name.orEmpty().startsWith("$normalizedTitleId (", ignoreCase = true)) {
                deleteRecursively(child)
            }
        }

        val targetTitleDir = targetContainerDir.findFileIgnoreCase(normalizedTitleId)
            ?: targetContainerDir.createDirectory(normalizedTitleId)
            ?: return false

        targetTitleDir.listFiles().forEach { deleteRecursively(it) }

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
        ConsolePlatform.PS1,
        ConsolePlatform.PS2,
        ConsolePlatform.PS3 -> 2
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

    private fun deleteRecursively(doc: DocumentFile): Boolean {
        var allDeleted = true
        if (doc.isDirectory) {
            for (child in doc.listFiles()) {
                if (!deleteRecursively(child)) {
                    allDeleted = false
                }
            }
        }
        return doc.delete() && allDeleted
    }

    private fun createExactDocumentFile(
        parentDir: DocumentFile,
        mimeType: String,
        fileName: String,
        dirPath: String
    ): DocumentFile {
        val existingConflict = parentDir.findFile(fileName)
        if (existingConflict != null) {
            if (existingConflict.isDirectory) {
                throw IllegalStateException(
                    "Conflicto de ruta: ya existe una carpeta llamada '$fileName' donde se esperaba un archivo."
                )
            }
            if (!existingConflict.delete()) {
                throw IllegalStateException("No se pudo reemplazar el archivo existente '$fileName' en $dirPath")
            }
        }

        var targetDoc = parentDir.createFile(mimeType, fileName)
            ?: parentDir.createFile("application/octet-stream", fileName)
            ?: throw IllegalStateException("No se pudo crear el archivo $fileName en $dirPath")

        // Proteger frente a proveedores SAF OEM que añaden `.bin` o sufijos ` (1)`
        if (!targetDoc.name.equals(fileName, ignoreCase = true)) {
            if (targetDoc.renameTo(fileName)) {
                targetDoc = parentDir.findFile(fileName) ?: targetDoc
            }
        }
        if (!targetDoc.name.equals(fileName, ignoreCase = true)) {
            runCatching { targetDoc.delete() }
            throw IllegalStateException(
                "El proveedor SAF creó '${targetDoc.name}' en lugar de '$fileName'."
            )
        }
        return targetDoc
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

    private fun resolveArmsX1Subdir(
        rootDoc: DocumentFile,
        category: ArmsX1SaveLayout.SaveCategory,
        backend: ArmsX1SaveLayout.StorageBackend,
        createIfMissing: Boolean
    ): DocumentFile? {
        val rootName = rootDoc.name.orEmpty()
        when {
            rootName.equals(ArmsX1SaveLayout.PSXLAB_CARDS_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.PSXLAB &&
                    category == ArmsX1SaveLayout.SaveCategory.MEMCARD
                ) rootDoc else null
            rootName.equals(ArmsX1SaveLayout.PSXLAB_STATES_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.PSXLAB &&
                    category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE
                ) rootDoc else null
            rootName.equals(ArmsX1SaveLayout.MEMCARDS_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.CLASSIC &&
                    category == ArmsX1SaveLayout.SaveCategory.MEMCARD
                ) rootDoc else null
            rootName.equals(ArmsX1SaveLayout.SSTATES_DIR, ignoreCase = true) ->
                return if (backend == ArmsX1SaveLayout.StorageBackend.CLASSIC &&
                    category == ArmsX1SaveLayout.SaveCategory.SAVE_STATE
                ) rootDoc else null
            rootName.equals(ArmsX1SaveLayout.PSXLAB_DIR, ignoreCase = true) -> {
                if (backend != ArmsX1SaveLayout.StorageBackend.PSXLAB) return null
                val childName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.PSXLAB_CARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.PSXLAB_STATES_DIR
                }
                return findOrCreateDocumentChildDir(rootDoc, childName, createIfMissing)
            }
        }

        val hasDirectSaveLayout = rootDoc.findFileIgnoreCase(ArmsX1SaveLayout.PSXLAB_DIR)?.isDirectory == true ||
            rootDoc.findFileIgnoreCase(ArmsX1SaveLayout.MEMCARDS_DIR)?.isDirectory == true ||
            rootDoc.findFileIgnoreCase(ArmsX1SaveLayout.SSTATES_DIR)?.isDirectory == true

        val filesBase = if (!hasDirectSaveLayout && !rootName.equals("files", ignoreCase = true)) {
            val filesChild = rootDoc.findFileIgnoreCase("files")
            if (filesChild != null && filesChild.isDirectory) filesChild else rootDoc
        } else {
            rootDoc
        }

        return when (backend) {
            ArmsX1SaveLayout.StorageBackend.PSXLAB -> {
                val psxlabDir = findOrCreateDocumentChildDir(filesBase, ArmsX1SaveLayout.PSXLAB_DIR, createIfMissing)
                    ?: return null
                val leafName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.PSXLAB_CARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.PSXLAB_STATES_DIR
                }
                findOrCreateDocumentChildDir(psxlabDir, leafName, createIfMissing)
            }
            ArmsX1SaveLayout.StorageBackend.CLASSIC -> {
                val leafName = when (category) {
                    ArmsX1SaveLayout.SaveCategory.MEMCARD -> ArmsX1SaveLayout.MEMCARDS_DIR
                    ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> ArmsX1SaveLayout.SSTATES_DIR
                }
                findOrCreateDocumentChildDir(filesBase, leafName, createIfMissing)
            }
        }
    }

    private fun findOrCreateDocumentChildDir(
        parent: DocumentFile,
        childName: String,
        createIfMissing: Boolean
    ): DocumentFile? {
        val existing = parent.findFileIgnoreCase(childName)
        if (existing != null && existing.isDirectory) return existing
        if (!createIfMissing) return null
        return parent.createDirectory(childName)
    }

    private fun scanArmsX1Saves(rootDoc: DocumentFile): List<LocalSaveGame> {
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        for (backend in ArmsX1SaveLayout.StorageBackend.entries) {
            val memcardsDir = resolveArmsX1Subdir(
                rootDoc = rootDoc,
                category = ArmsX1SaveLayout.SaveCategory.MEMCARD,
                backend = backend,
                createIfMissing = false
            )
            if (memcardsDir != null && memcardsDir.isDirectory) {
                for (child in memcardsDir.listFiles()) {
                    val childName = child.name ?: continue
                    val titleId = ArmsX1SaveLayout.memcardTitleIdForEntry(childName, child.isDirectory, backend)
                        ?: continue
                    val stats = computeArmsX2MemcardStats(child)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX1MemcardDoc(child)
                    val candidate = LocalSaveGame(
                        titleId = titleId,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX1,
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
                rootDoc = rootDoc,
                category = ArmsX1SaveLayout.SaveCategory.SAVE_STATE,
                backend = backend,
                createIfMissing = false
            )
            if (statesDir != null && statesDir.isDirectory) {
                val grouped = linkedMapOf<String, MutableList<DocumentFile>>()
                for (child in statesDir.listFiles()) {
                    if (!child.isFile) continue
                    val childName = child.name ?: continue
                    val titleId = ArmsX1SaveLayout.saveStateTitleIdForFile(childName, backend) ?: continue
                    grouped.getOrPut(titleId) { mutableListOf() }.add(child)
                }
                for ((titleId, docs) in grouped) {
                    if (docs.none { doc -> doc.name?.let { ArmsX1SaveLayout.isPrimarySaveStateFile(it, backend) } == true }) {
                        continue
                    }
                    val stats = computeDocumentGroupStats(docs)
                    if (stats.fileCount == 0) continue
                    val containedSerials = extractPs1StateDocSerials(docs, backend)
                    savesByTitle[titleId] = LocalSaveGame(
                        titleId = titleId,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX1,
                        containedTitleIds = containedSerials
                    )
                }
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun scanSingleArmsX1Save(rootDoc: DocumentFile, titleId: String): LocalSaveGame? {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX1SaveLayout.categoryOf(normalized) ?: return null
        val backend = ArmsX1SaveLayout.backendOf(normalized) ?: return null
        val subdir = resolveArmsX1Subdir(rootDoc, category, backend, createIfMissing = false) ?: return null

        return when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> {
                var latest: LocalSaveGame? = null
                for (child in findArmsX1MemcardDocs(subdir, normalized, backend)) {
                    val stats = computeArmsX2MemcardStats(child)
                    if (stats.fileCount == 0) continue
                    val inspection = inspectArmsX1MemcardDoc(child)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX1,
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
                val docs = findArmsX1SaveStateDocs(subdir, normalized, backend)
                if (docs.none { doc -> doc.name?.let { ArmsX1SaveLayout.isPrimarySaveStateFile(it, backend) } == true }) {
                    return null
                }
                val stats = computeDocumentGroupStats(docs)
                if (stats.fileCount == 0) return null
                LocalSaveGame(
                    titleId = normalized,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX1,
                    containedTitleIds = extractPs1StateDocSerials(docs, backend)
                )
            }
        }
    }

    private fun exportArmsX1SaveToZip(rootDoc: DocumentFile, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX1SaveLayout.categoryOf(normalized) ?: return false
        val backend = ArmsX1SaveLayout.backendOf(normalized) ?: return false
        val subdir = resolveArmsX1Subdir(rootDoc, category, backend, createIfMissing = false) ?: return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedFileCount = when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> {
                val candidates = findArmsX1MemcardDocs(subdir, normalized, backend)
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
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> {
                val docs = findArmsX1SaveStateDocs(subdir, normalized, backend).sortedBy { it.name.orEmpty() }
                if (docs.none { doc -> doc.name?.let { ArmsX1SaveLayout.isPrimarySaveStateFile(it, backend) } == true }) {
                    return false
                }
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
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

    private fun importArmsX1SaveFromZip(
        @Suppress("UNUSED_PARAMETER") treeUri: Uri,
        rootDoc: DocumentFile,
        normalizedTitleId: String,
        sourceZipFile: File
    ): Boolean {
        val category = ArmsX1SaveLayout.categoryOf(normalizedTitleId) ?: return false
        val backend = ArmsX1SaveLayout.backendOf(normalizedTitleId) ?: return false

        if (!ArmsX1SaveLayout.validateZipFile(sourceZipFile, normalizedTitleId)) {
            return false
        }

        val targetSubdir = resolveArmsX1Subdir(rootDoc, category, backend, createIfMissing = true) ?: return false

        val allMatching = when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> findArmsX1MemcardDocs(targetSubdir, normalizedTitleId, backend)
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> findArmsX1SaveStateDocs(targetSubdir, normalizedTitleId, backend)
        }
        val incomingTopLevelNames = collectArmsX1ZipTopLevelNames(sourceZipFile, normalizedTitleId)
        val incomingLowerNames = incomingTopLevelNames.mapTo(HashSet()) { it.lowercase() }
        val existingToDelete = if (category == ArmsX1SaveLayout.SaveCategory.MEMCARD && allMatching.size > 1) {
            allMatching.filter { it.name?.lowercase() in incomingLowerNames }
        } else {
            allMatching
        }
        val replaceableLowerNames = existingToDelete.mapNotNull { it.name?.lowercase() }.toSet()
        val existingByLowerName = targetSubdir.listFiles()
            .mapNotNull { doc -> doc.name?.lowercase()?.let { it to doc } }
            .toMap()
        for (incomingName in incomingTopLevelNames) {
            val lower = incomingName.lowercase()
            val conflicting = existingByLowerName[lower]
            if (conflicting != null && lower !in replaceableLowerNames) {
                throw IllegalStateException(
                    "Conflicto de ruta con '${conflicting.name}': ya existe otro formato de tarjeta/partida con el mismo nombre."
                )
            }
        }
        val hasExportableExisting = when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> existingToDelete.any { computeArmsX2MemcardStats(it).fileCount > 0 }
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> existingToDelete.any { doc ->
                doc.name?.let { ArmsX1SaveLayout.isPrimarySaveStateFile(it, backend) } == true
            }
        }
        val backupFile = if (hasExportableExisting) {
            createLocalBackupFromDocs(
                titleId = normalizedTitleId,
                console = ConsolePlatform.PS1
            ) { backupZip ->
                exportArmsX1DocsToZip(existingToDelete, category, backupZip)
            } ?: throw IllegalStateException(
                "No se pudo crear la copia de seguridad local previa para $normalizedTitleId; se cancela la importación."
            )
        } else {
            null
        }

        try {
            if (existingToDelete.any { !deleteRecursively(it) }) {
                throw IllegalStateException(
                    "No se pudieron eliminar por completo los archivos anteriores de $normalizedTitleId."
                )
            }
            extractArmsX1ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, sourceZipFile)
            return true
        } catch (ex: Exception) {
            if (backupFile != null && backupFile.exists()) {
                runCatching {
                    val partialToClean = when (category) {
                        ArmsX1SaveLayout.SaveCategory.MEMCARD ->
                            findArmsX1MemcardDocs(targetSubdir, normalizedTitleId, backend)
                                .filter { it.name?.lowercase() in incomingLowerNames }
                        ArmsX1SaveLayout.SaveCategory.SAVE_STATE ->
                            findArmsX1SaveStateDocs(targetSubdir, normalizedTitleId, backend)
                    }
                    partialToClean.forEach { deleteRecursively(it) }
                    extractArmsX1ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, backupFile)
                }
            }
            throw ex
        }
    }

    private fun extractArmsX1ZipIntoDocumentSubdir(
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
                if (cleanPath.isNotEmpty() && ArmsX1SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX1SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX1SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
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

                            val targetDoc = createExactDocumentFile(parentDir, mimeType, fileName, dirPath)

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

    private fun createLocalBackupFromDocs(
        titleId: String,
        console: ConsolePlatform,
        exporter: (File) -> Boolean
    ): File? = runCatching {
        val backupDir = backupDirFor(titleId, console).apply { mkdirs() }
        val backupFile = File(backupDir, "backup_${System.currentTimeMillis()}.zip")
        val exported = exporter(backupFile)
        if (!exported || backupFile.length() <= 22L) {
            if (backupFile.exists()) backupFile.delete()
            null
        } else {
            backupDir.listFiles { f -> f.extension == "zip" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(maxBackupsFor(console))
                ?.forEach { it.delete() }
            backupFile
        }
    }.getOrNull()

    private fun exportArmsX1DocsToZip(
        docs: List<DocumentFile>,
        category: ArmsX1SaveLayout.SaveCategory,
        targetZipFile: File
    ): Boolean {
        if (docs.isEmpty()) return false
        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedFileCount = when (category) {
            ArmsX1SaveLayout.SaveCategory.MEMCARD -> {
                val targetDoc = if (docs.size == 1) {
                    docs.first()
                } else {
                    docs.maxByOrNull { computeArmsX2MemcardStats(it).lastModifiedMs } ?: return false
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
            ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
                    zos.setLevel(Deflater.NO_COMPRESSION)
                    var count = 0
                    for (doc in docs.sortedBy { it.name.orEmpty() }) {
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

    private fun collectArmsX1ZipTopLevelNames(
        sourceZipFile: File,
        normalizedTitleId: String
    ): Set<String> = buildSet {
        ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                if (cleanPath.isNotEmpty() && ArmsX1SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX1SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX1SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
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

    private fun findArmsX1MemcardDocs(
        memcardsDir: DocumentFile,
        normalizedTitleId: String,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<DocumentFile> = memcardsDir.listFiles().filter { child ->
        val name = child.name ?: return@filter false
        ArmsX1SaveLayout.memcardTitleIdForEntry(name, child.isDirectory, backend) == normalizedTitleId
    }

    private fun findArmsX1SaveStateDocs(
        statesDir: DocumentFile,
        normalizedTitleId: String,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<DocumentFile> = statesDir.listFiles().filter { child ->
        val name = child.name ?: return@filter false
        child.isFile && ArmsX1SaveLayout.saveStateTitleIdForFile(name, backend) == normalizedTitleId
    }

    private fun inspectArmsX1MemcardDoc(doc: DocumentFile): Ps1MemcardInspection {
        if (doc.isDirectory) {
            val childNames = doc.listFiles().mapNotNull { it.name }
            return Ps1MemcardInspector.inspectFolderEntryNames(childNames)
        }
        return runCatching {
            val size = doc.length()
            if (size >= Ps1MemcardInspector.RAW_MEMCARD_SIZE) {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    Ps1MemcardInspector.inspectInputStream(input, size)
                }
            } else {
                context.contentResolver.openFileDescriptor(doc.uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val effectiveSize = size.takeIf { it > 0L } ?: pfd.statSize
                        Ps1MemcardInspector.inspectInputStream(fis, effectiveSize)
                    }
                }
            }
        }.getOrNull() ?: Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
    }

    private fun extractPs1StateDocSerials(
        docs: List<DocumentFile>,
        backend: ArmsX1SaveLayout.StorageBackend
    ): List<String> {
        if (backend != ArmsX1SaveLayout.StorageBackend.PSXLAB) return emptyList()
        val serial = docs
            .sortedBy { it.name.orEmpty() }
            .filter { doc -> doc.name?.let(ArmsX1SaveLayout::isPsxLabBinaryStateFile) == true }
            .firstNotNullOfOrNull { stateDoc ->
                runCatching {
                    context.contentResolver.openInputStream(stateDoc.uri)?.use { input ->
                        Ps1MemcardInspector.inspectPsxLabStateStream(BufferedInputStream(input, 512))
                    }
                }.getOrNull()
            }
        return listOfNotNull(serial)
    }

    private fun resolveArmsX3FilesBaseDoc(rootDoc: DocumentFile): DocumentFile {
        val rootName = rootDoc.name.orEmpty()
        val hasDirectLayout = rootDoc.findFileIgnoreCase(ArmsX3SaveLayout.CONFIG_DIR)?.isDirectory == true ||
            rootDoc.findFileIgnoreCase(ArmsX3SaveLayout.DEV_HDD0_DIR)?.isDirectory == true ||
            rootDoc.findFileIgnoreCase(ArmsX3SaveLayout.SAVESTATES_DIR)?.isDirectory == true ||
            rootDoc.findFileIgnoreCase(ArmsX3SaveLayout.LEGACY_SSTATES_DIR)?.isDirectory == true
        return if (!hasDirectLayout && !rootName.equals("files", ignoreCase = true)) {
            val filesChild = rootDoc.findFileIgnoreCase("files")
            if (filesChild != null && filesChild.isDirectory) filesChild else rootDoc
        } else {
            rootDoc
        }
    }

    private fun resolveArmsX3SaveDataDocs(rootDoc: DocumentFile): List<Pair<String, DocumentFile>> {
        val rootName = rootDoc.name.orEmpty()
        when {
            rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ->
                return listOf("" to rootDoc)
            rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) ->
                return emptyList()
            ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                return listOfNotNull(
                    findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false)
                        ?.let { rootName to it }
                )
            rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ->
                return collectUserSaveDataDocs(rootDoc)
            rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) -> {
                val home = findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false)
                    ?: return emptyList()
                return collectUserSaveDataDocs(home)
            }
            rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) -> {
                val hdd0 = findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
                    ?: return emptyList()
                val home = findOrCreateDocumentChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false)
                    ?: return emptyList()
                return collectUserSaveDataDocs(home)
            }
        }

        val filesBase = resolveArmsX3FilesBaseDoc(rootDoc)
        val candidates = mutableListOf<Pair<String, DocumentFile>>()
        findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)
            ?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false) }
            ?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false) }
            ?.let { candidates.addAll(collectUserSaveDataDocs(it)) }
        findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false)
            ?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.HOME_DIR, createIfMissing = false) }
            ?.let { candidates.addAll(collectUserSaveDataDocs(it)) }
        return candidates.distinctBy { it.second.uri.toString() }
    }

    private fun collectUserSaveDataDocs(homeDoc: DocumentFile): List<Pair<String, DocumentFile>> =
        homeDoc.listFiles()
            .filter { it.isDirectory && ArmsX3SaveLayout.isUserIdDirName(it.name.orEmpty()) }
            .sortedBy { it.name.orEmpty() }
            .mapNotNull { userDoc ->
                val userId = userDoc.name.orEmpty()
                findOrCreateDocumentChildDir(userDoc, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false)
                    ?.let { userId to it }
            }

    private fun resolveArmsX3SaveStateRootDocs(rootDoc: DocumentFile): List<DocumentFile> {
        val rootName = rootDoc.name.orEmpty()
        when {
            rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) ->
                return listOf(rootDoc)
            rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) ||
                rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ||
                ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                return emptyList()
            rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) ->
                return listOfNotNull(
                    findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false)
                )
        }

        val filesBase = resolveArmsX3FilesBaseDoc(rootDoc)
        return buildList {
            findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = false)
                ?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false) }
                ?.let(::add)
            findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = false)?.let(::add)
            findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.LEGACY_SSTATES_DIR, createIfMissing = false)?.let(::add)
        }.distinctBy { it.uri.toString() }
    }

    private fun resolveArmsX3ImportDoc(
        rootDoc: DocumentFile,
        category: ArmsX3SaveLayout.SaveCategory,
        normalizedTitleId: String
    ): DocumentFile? {
        val rootName = rootDoc.name.orEmpty()
        return when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                val existingDocs = resolveArmsX3SaveDataDocs(rootDoc)
                existingDocs
                    .mapNotNull { (_, dir) ->
                        val matches = findArmsX3SaveDataDocs(dir, normalizedTitleId)
                        if (matches.isEmpty()) null else dir to computeDocumentDirectoriesGroupStats(matches).lastModifiedMs
                    }
                    .maxByOrNull { it.second }
                    ?.first
                    ?.let { return it }

                if (existingDocs.isNotEmpty()) {
                    return selectPreferredSaveDataDoc(existingDocs)
                }

                when {
                    rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) -> rootDoc
                    rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) -> null
                    ArmsX3SaveLayout.isUserIdDirName(rootName) ->
                        findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = true)
                    rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ->
                        resolveOrCreateUserSaveDataDoc(rootDoc)
                    rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) -> {
                        val home = findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDoc(home)
                    }
                    rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) -> {
                        val hdd0 = findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = true)
                            ?: return null
                        val home = findOrCreateDocumentChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDoc(home)
                    }
                    else -> {
                        val filesBase = resolveArmsX3FilesBaseDoc(rootDoc)
                        val existingDirectHdd0 = findOrCreateDocumentChildDir(
                            filesBase,
                            ArmsX3SaveLayout.DEV_HDD0_DIR,
                            createIfMissing = false
                        )
                        val existingConfigHdd0 = findOrCreateDocumentChildDir(
                            filesBase,
                            ArmsX3SaveLayout.CONFIG_DIR,
                            createIfMissing = false
                        )?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = false) }
                        val hdd0 = existingConfigHdd0
                            ?: existingDirectHdd0
                            ?: findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = true)
                                ?.let { findOrCreateDocumentChildDir(it, ArmsX3SaveLayout.DEV_HDD0_DIR, createIfMissing = true) }
                            ?: return null
                        val home = findOrCreateDocumentChildDir(hdd0, ArmsX3SaveLayout.HOME_DIR, createIfMissing = true)
                            ?: return null
                        resolveOrCreateUserSaveDataDoc(home)
                    }
                }
            }
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                val existingRoots = resolveArmsX3SaveStateRootDocs(rootDoc)
                existingRoots
                    .mapNotNull { root ->
                        val matches = findArmsX3SaveStateDocs(root, normalizedTitleId).filter(::containsPs3SaveStateDoc)
                        if (matches.isEmpty()) null else root to computeDocumentDirectoriesGroupStats(matches).lastModifiedMs
                    }
                    .maxByOrNull { it.second }
                    ?.first
                    ?.let { return it }

                if (existingRoots.isNotEmpty()) {
                    return existingRoots.first()
                }

                when {
                    rootName.equals(ArmsX3SaveLayout.SAVESTATES_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.LEGACY_SSTATES_DIR, ignoreCase = true) -> rootDoc
                    rootName.equals(ArmsX3SaveLayout.SAVEDATA_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.DEV_HDD0_DIR, ignoreCase = true) ||
                        rootName.equals(ArmsX3SaveLayout.HOME_DIR, ignoreCase = true) ||
                        ArmsX3SaveLayout.isUserIdDirName(rootName) -> null
                    rootName.equals(ArmsX3SaveLayout.CONFIG_DIR, ignoreCase = true) ->
                        findOrCreateDocumentChildDir(rootDoc, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = true)
                    else -> {
                        val filesBase = resolveArmsX3FilesBaseDoc(rootDoc)
                        val config = findOrCreateDocumentChildDir(filesBase, ArmsX3SaveLayout.CONFIG_DIR, createIfMissing = true)
                            ?: return null
                        findOrCreateDocumentChildDir(config, ArmsX3SaveLayout.SAVESTATES_DIR, createIfMissing = true)
                    }
                }
            }
        }
    }

    private fun selectPreferredSaveDataDoc(docs: List<Pair<String, DocumentFile>>): DocumentFile =
        docs.maxWith(
            compareBy<Pair<String, DocumentFile>> { (_, dir) ->
                dir.listFiles().count { it.isDirectory && !ArmsX3SaveLayout.isIgnoredEntryName(it.name.orEmpty()) }
            }.thenBy { (userId, _) ->
                if (userId == ArmsX3SaveLayout.DEFAULT_USER_ID) 1 else 0
            }.thenByDescending { (userId, _) ->
                userId
            }
        ).second

    private fun resolveOrCreateUserSaveDataDoc(homeDoc: DocumentFile): DocumentFile? {
        val userDocs = homeDoc.listFiles()
            .filter { it.isDirectory && ArmsX3SaveLayout.isUserIdDirName(it.name.orEmpty()) }
        val existingUser = userDocs.maxWithOrNull(
            compareBy<DocumentFile> { user ->
                val sd = findOrCreateDocumentChildDir(user, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = false)
                sd?.listFiles()?.count { it.isDirectory && !ArmsX3SaveLayout.isIgnoredEntryName(it.name.orEmpty()) } ?: 0
            }.thenBy { user ->
                if (user.name == ArmsX3SaveLayout.DEFAULT_USER_ID) 1 else 0
            }.thenByDescending { it.name.orEmpty() }
        )
        val userDoc = existingUser
            ?: findOrCreateDocumentChildDir(homeDoc, ArmsX3SaveLayout.DEFAULT_USER_ID, createIfMissing = true)
            ?: return null
        return findOrCreateDocumentChildDir(userDoc, ArmsX3SaveLayout.SAVEDATA_DIR, createIfMissing = true)
    }

    private fun scanArmsX3Saves(rootDoc: DocumentFile): List<LocalSaveGame> {
        val savesByTitle = mutableMapOf<String, LocalSaveGame>()

        for ((userId, savedataDoc) in resolveArmsX3SaveDataDocs(rootDoc)) {
            val grouped = linkedMapOf<String, MutableList<DocumentFile>>()
            for (child in savedataDoc.listFiles()) {
                if (!child.isDirectory) continue
                val childName = child.name ?: continue
                val titleId = ArmsX3SaveLayout.saveDataTitleIdForDir(childName) ?: continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, docs) in grouped) {
                val stats = computeDocumentDirectoriesGroupStats(docs)
                if (stats.fileCount == 0) continue
                val metadata = extractPs3SaveDataDocMetadata(docs)
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = userId,
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX3,
                    containedTitleIds = metadata.containedTitleIds,
                    detectedTitle = metadata.detectedTitle
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        for (statesRootDoc in resolveArmsX3SaveStateRootDocs(rootDoc)) {
            val grouped = linkedMapOf<String, MutableList<DocumentFile>>()
            for (child in statesRootDoc.listFiles()) {
                if (!child.isDirectory) continue
                val childName = child.name ?: continue
                val titleId = ArmsX3SaveLayout.saveStateTitleIdForDir(childName) ?: continue
                if (!containsPs3SaveStateDoc(child)) continue
                grouped.getOrPut(titleId) { mutableListOf() }.add(child)
            }
            for ((titleId, docs) in grouped) {
                val stats = computeDocumentDirectoriesGroupStats(docs)
                if (stats.fileCount == 0) continue
                val candidate = LocalSaveGame(
                    titleId = titleId,
                    userProfileId = "",
                    lastModifiedMs = stats.lastModifiedMs,
                    totalSizeBytes = stats.totalSizeBytes,
                    fileCount = stats.fileCount,
                    contentHash = stats.contentHash,
                    source = LocalSaveSource.ARMSX3
                )
                val existing = savesByTitle[titleId]
                if (existing == null || candidate.lastModifiedMs > existing.lastModifiedMs) {
                    savesByTitle[titleId] = candidate
                }
            }
        }

        return savesByTitle.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun scanSingleArmsX3Save(rootDoc: DocumentFile, titleId: String): LocalSaveGame? {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return null

        return when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                var latest: LocalSaveGame? = null
                for ((userId, savedataDoc) in resolveArmsX3SaveDataDocs(rootDoc)) {
                    val docs = findArmsX3SaveDataDocs(savedataDoc, normalized)
                    if (docs.isEmpty()) continue
                    val stats = computeDocumentDirectoriesGroupStats(docs)
                    if (stats.fileCount == 0) continue
                    val metadata = extractPs3SaveDataDocMetadata(docs)
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = userId,
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX3,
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
                for (statesRootDoc in resolveArmsX3SaveStateRootDocs(rootDoc)) {
                    val docs = findArmsX3SaveStateDocs(statesRootDoc, normalized).filter(::containsPs3SaveStateDoc)
                    if (docs.isEmpty()) continue
                    val stats = computeDocumentDirectoriesGroupStats(docs)
                    if (stats.fileCount == 0) continue
                    val candidate = LocalSaveGame(
                        titleId = normalized,
                        userProfileId = "",
                        lastModifiedMs = stats.lastModifiedMs,
                        totalSizeBytes = stats.totalSizeBytes,
                        fileCount = stats.fileCount,
                        contentHash = stats.contentHash,
                        source = LocalSaveSource.ARMSX3
                    )
                    if (latest == null || candidate.lastModifiedMs > latest.lastModifiedMs) {
                        latest = candidate
                    }
                }
                latest
            }
        }
    }

    private fun exportArmsX3SaveToZip(rootDoc: DocumentFile, titleId: String, targetZipFile: File): Boolean {
        val normalized = titleId.trim().uppercase()
        val category = ArmsX3SaveLayout.categoryOf(normalized) ?: return false

        val docsToZip = when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> {
                resolveArmsX3SaveDataDocs(rootDoc)
                    .map { (_, dir) -> findArmsX3SaveDataDocs(dir, normalized) }
                    .filter { it.isNotEmpty() }
                    .maxByOrNull { computeDocumentDirectoriesGroupStats(it).lastModifiedMs }
                    .orEmpty()
            }
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> {
                resolveArmsX3SaveStateRootDocs(rootDoc)
                    .map { findArmsX3SaveStateDocs(it, normalized).filter(::containsPs3SaveStateDoc) }
                    .filter { it.isNotEmpty() }
                    .maxByOrNull { computeDocumentDirectoriesGroupStats(it).lastModifiedMs }
                    .orEmpty()
            }
        }.sortedBy { it.name.orEmpty() }

        if (docsToZip.isEmpty()) return false
        return exportArmsX3DocsToZip(docsToZip, category, targetZipFile)
    }

    private fun exportArmsX3DocsToZip(
        docsToZip: List<DocumentFile>,
        category: ArmsX3SaveLayout.SaveCategory,
        targetZipFile: File
    ): Boolean {
        if (docsToZip.isEmpty()) return false

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val zippedCount = ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZipFile))).use { zos ->
            if (category == ArmsX3SaveLayout.SaveCategory.SAVE_STATE && areAllPs3StateDocsPreCompressed(docsToZip)) {
                zos.setLevel(Deflater.NO_COMPRESSION)
            }
            var count = 0
            for (doc in docsToZip.sortedBy { it.name.orEmpty() }) {
                val entryName = doc.name ?: continue
                val dirEntry = ZipEntry("$entryName/").apply {
                    val mod = doc.lastModified()
                    if (mod > 0L) time = mod
                }
                zos.putNextEntry(dirEntry)
                zos.closeEntry()
                count += zipDocumentDirectory(doc, entryName, zos, buffer)
            }
            count
        }

        if (zippedCount == 0 || !targetZipFile.exists() || targetZipFile.length() <= 22L) {
            targetZipFile.delete()
            return false
        }
        return true
    }

    private fun areAllPs3StateDocsPreCompressed(dirs: List<DocumentFile>): Boolean {
        var foundAnyState = false
        fun check(dir: DocumentFile): Boolean {
            for (child in dir.listFiles()) {
                val name = child.name.orEmpty()
                if (child.isDirectory) {
                    if (!check(child)) return false
                } else if (ArmsX3SaveLayout.isSaveStateFileName(name)) {
                    foundAnyState = true
                    if (!ArmsX3SaveLayout.isCompressedSaveStateFileName(name)) return false
                }
            }
            return true
        }
        return dirs.all(::check) && foundAnyState
    }

    private fun importArmsX3SaveFromZip(
        @Suppress("UNUSED_PARAMETER") treeUri: Uri,
        rootDoc: DocumentFile,
        normalizedTitleId: String,
        sourceZipFile: File
    ): Boolean {
        val category = ArmsX3SaveLayout.categoryOf(normalizedTitleId) ?: return false
        if (!ArmsX3SaveLayout.validateZipFile(sourceZipFile, normalizedTitleId)) {
            return false
        }

        val targetSubdir = resolveArmsX3ImportDoc(rootDoc, category, normalizedTitleId) ?: return false

        val existingToDelete = when (category) {
            ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> findArmsX3SaveDataDocs(targetSubdir, normalizedTitleId)
            ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> findArmsX3SaveStateDocs(targetSubdir, normalizedTitleId)
        }
        val replaceableLowerNames = existingToDelete.mapNotNull { it.name?.lowercase() }.toSet()
        val existingByLowerName = targetSubdir.listFiles()
            .mapNotNull { doc -> doc.name?.lowercase()?.let { it to doc } }
            .toMap()
        val incomingTopLevelNames = collectArmsX3ZipTopLevelNames(sourceZipFile, normalizedTitleId)
        for (incomingName in incomingTopLevelNames) {
            val lower = incomingName.lowercase()
            val conflicting = existingByLowerName[lower]
            if (conflicting != null && lower !in replaceableLowerNames) {
                throw IllegalStateException(
                    "Conflicto de ruta con '${conflicting.name}': ya existe otro elemento con el mismo nombre."
                )
            }
        }
        val hasExportableExisting = existingToDelete.isNotEmpty() &&
            computeDocumentDirectoriesGroupStats(existingToDelete).fileCount > 0
        val backupFile = if (hasExportableExisting) {
            createLocalBackupFromDocs(
                titleId = normalizedTitleId,
                console = ConsolePlatform.PS3
            ) { backupZip ->
                exportArmsX3DocsToZip(existingToDelete, category, backupZip)
            } ?: throw IllegalStateException(
                "No se pudo crear la copia de seguridad local previa para $normalizedTitleId; se cancela la importación."
            )
        } else {
            null
        }

        try {
            if (existingToDelete.any { !deleteRecursively(it) }) {
                throw IllegalStateException(
                    "No se pudieron eliminar por completo los archivos anteriores de $normalizedTitleId."
                )
            }
            extractArmsX3ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, sourceZipFile)
            return true
        } catch (ex: Exception) {
            if (backupFile != null && backupFile.exists()) {
                runCatching {
                    val partialToClean = when (category) {
                        ArmsX3SaveLayout.SaveCategory.SAVE_DATA ->
                            findArmsX3SaveDataDocs(targetSubdir, normalizedTitleId)
                        ArmsX3SaveLayout.SaveCategory.SAVE_STATE ->
                            findArmsX3SaveStateDocs(targetSubdir, normalizedTitleId)
                    }
                    partialToClean.forEach { deleteRecursively(it) }
                    extractArmsX3ZipIntoDocumentSubdir(targetSubdir, normalizedTitleId, backupFile)
                }
            }
            throw ex
        }
    }

    private fun extractArmsX3ZipIntoDocumentSubdir(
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
                if (cleanPath.isNotEmpty() && ArmsX3SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX3SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX3SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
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

                            val targetDoc = createExactDocumentFile(parentDir, mimeType, fileName, dirPath)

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

    private fun collectArmsX3ZipTopLevelNames(
        sourceZipFile: File,
        normalizedTitleId: String
    ): Set<String> = buildSet {
        ZipInputStream(BufferedInputStream(FileInputStream(sourceZipFile))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                if (cleanPath.isNotEmpty() && ArmsX3SaveLayout.isSafeRelativeZipPath(cleanPath)) {
                    val entryPath = ArmsX3SaveLayout.stripCategoryPrefixesFromZipEntry(cleanPath, normalizedTitleId)
                    if (entryPath.isNotEmpty() &&
                        ArmsX3SaveLayout.isValidZipEntryForTarget(entryPath, entry.isDirectory, normalizedTitleId)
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

    private fun findArmsX3SaveDataDocs(savedataDoc: DocumentFile, normalizedTitleId: String): List<DocumentFile> =
        savedataDoc.listFiles().filter { child ->
            val name = child.name ?: return@filter false
            child.isDirectory && ArmsX3SaveLayout.saveDataTitleIdForDir(name) == normalizedTitleId
        }

    private fun findArmsX3SaveStateDocs(statesRootDoc: DocumentFile, normalizedTitleId: String): List<DocumentFile> =
        statesRootDoc.listFiles().filter { child ->
            val name = child.name ?: return@filter false
            child.isDirectory && ArmsX3SaveLayout.saveStateTitleIdForDir(name) == normalizedTitleId
        }

    private fun containsPs3SaveStateDoc(gameStateDoc: DocumentFile): Boolean {
        val direct = gameStateDoc.listFiles()
        if (direct.any { it.isFile && ArmsX3SaveLayout.isSaveStateFileName(it.name.orEmpty()) }) return true
        val slotsDoc = direct.firstOrNull {
            it.isDirectory && it.name.equals(ArmsX3SaveLayout.SLOTS_SUBDIR, ignoreCase = true)
        }
        return slotsDoc?.listFiles().orEmpty().any {
            it.isFile && ArmsX3SaveLayout.isSaveStateFileName(it.name.orEmpty())
        }
    }

    private data class Ps3SaveDataDocMetadata(
        val containedTitleIds: List<String>,
        val detectedTitle: String?
    )

    private fun extractPs3SaveDataDocMetadata(docs: List<DocumentFile>): Ps3SaveDataDocMetadata {
        val serials = linkedSetOf<String>()
        var detectedTitle: String? = null
        for (dir in docs.sortedBy { it.name.orEmpty() }) {
            val sfoDoc = dir.findFileIgnoreCase("PARAM.SFO") ?: continue
            if (!sfoDoc.isFile) continue
            val sfo = runCatching {
                context.contentResolver.openInputStream(sfoDoc.uri)?.use(Ps3ParamSfoInspector::readStream)
            }.getOrNull().orEmpty()
            val rawId = sfo["TITLE_ID"]?.takeIf { it.isNotBlank() }
                ?: sfo["SAVEDATA_DIRECTORY"]?.takeIf { it.isNotBlank() }
            rawId?.let(ArmsX3SaveLayout::extractPs3Serial)?.let(serials::add)
            if (detectedTitle == null) {
                detectedTitle = Ps3ParamSfoInspector.sanitizeGameTitle(sfo["TITLE"])
            }
        }
        return Ps3SaveDataDocMetadata(
            containedTitleIds = serials.toList(),
            detectedTitle = detectedTitle
        )
    }

    private fun computeDocumentDirectoriesGroupStats(dirs: List<DocumentFile>): DirStats {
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
                    count++
                    val len = child.length()
                    val mod = child.lastModified()
                    totalSize += len
                    if (mod > maxModified) maxModified = mod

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

        for (dir in dirs.sortedBy { it.name.orEmpty() }) {
            val name = dir.name ?: continue
            if (!dir.isDirectory) continue
            val rootMod = dir.lastModified()
            if (rootMod > maxModified) maxModified = rootMod
            walk(dir, name)
        }
        val hashHex = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
        return DirStats(
            lastModifiedMs = maxModified,
            totalSizeBytes = totalSize,
            fileCount = count,
            contentHash = hashHex
        )
    }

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

        existingToDelete.forEach { deleteRecursively(it) }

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
                    partialToClean.forEach { deleteRecursively(it) }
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
