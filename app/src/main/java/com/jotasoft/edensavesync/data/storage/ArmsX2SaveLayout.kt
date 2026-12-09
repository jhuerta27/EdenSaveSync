package com.jotasoft.edensavesync.data.storage

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Reglas de nomenclatura, validación y agrupación para las partidas de ARMSX2 (`come.nanodata.armsx2`):
 * - Tarjetas de memoria virtuales en `memcards/`: archivos `.ps2` (`MEMCARD_<ID>`), `.mcd` (`MEMCARD_<ID>_MCD`),
 *   `.mcr` (`MEMCARD_<ID>_MCR`) o tarjetas en formato carpeta (`MEMCARD_<ID>_DIR`) sin colisiones entre sí.
 * - Estados guardados rápidos en `sstates/`: archivos `.p2s` agrupados por serial de juego PS2
 *   (p. ej. `SLUS-20062 (A1B2C3D4).00.p2s` -> `SSTATE_SLUS-20062`).
 */
internal object ArmsX2SaveLayout {
    const val MEMCARDS_DIR = "memcards"
    const val SSTATES_DIR = "sstates"
    const val MEMCARD_PREFIX = "MEMCARD_"
    const val SSTATE_PREFIX = "SSTATE_"

    private const val MAX_KEY_LENGTH = 64
    private const val MIN_VALID_ZIP_BYTES = 22L
    private val MEMCARD_EXTENSIONS = setOf("ps2", "mcd", "mcr")
    private val IGNORED_SUFFIXES = listOf(".bak", ".backup", ".tmp", ".lock")
    private val PS2_SERIAL_PREFIX_REGEX = Regex("^([A-Za-z]{4})[-_](\\d{5})(?=[\\s._(-]|$)")
    private val SSTATE_SLOT_SUFFIX_REGEX = Regex("(\\.(?:\\d{1,3}|resume|auto))$", RegexOption.IGNORE_CASE)
    private val SSTATE_CRC_SUFFIX_REGEX = Regex("\\s*\\([0-9A-Fa-f]{6,8}\\)$")
    private val SANITIZE_KEY_REGEX = Regex("[^A-Z0-9_-]+")
    private val VALID_PS2_TITLE_ID_REGEX = Regex("^(?:MEMCARD|SSTATE)_[A-Z0-9][A-Z0-9_-]{0,63}$")

    enum class SaveCategory {
        MEMCARD,
        SAVE_STATE
    }

    fun categoryOf(titleId: String): SaveCategory? {
        val upper = titleId.trim().uppercase()
        if (!VALID_PS2_TITLE_ID_REGEX.matches(upper)) return null
        return when {
            upper.startsWith(MEMCARD_PREFIX) -> SaveCategory.MEMCARD
            upper.startsWith(SSTATE_PREFIX) -> SaveCategory.SAVE_STATE
            else -> null
        }
    }

    fun isValidPs2DriveTitleId(titleId: String): Boolean =
        VALID_PS2_TITLE_ID_REGEX.matches(titleId.trim().uppercase())

    fun extractInnerKey(titleId: String): String {
        val upper = titleId.trim().uppercase()
        return when {
            upper.startsWith(MEMCARD_PREFIX) -> upper.removePrefix(MEMCARD_PREFIX)
            upper.startsWith(SSTATE_PREFIX) -> upper.removePrefix(SSTATE_PREFIX)
            else -> upper
        }
    }

    fun extractCatalogSerial(titleId: String): String {
        val inner = extractInnerKey(titleId)
        return when {
            inner.endsWith("_DIR") -> inner.removeSuffix("_DIR")
            inner.endsWith("_MCD") -> inner.removeSuffix("_MCD")
            inner.endsWith("_MCR") -> inner.removeSuffix("_MCR")
            else -> inner
        }
    }

    fun isIgnoredEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".")) return true
        val lower = name.lowercase()
        return IGNORED_SUFFIXES.any { lower.endsWith(it) }
    }

    fun isSafeRelativeZipPath(cleanPath: String): Boolean {
        if (cleanPath.isBlank()) return false
        return cleanPath.split('/').none { it == ".." }
    }

    fun memcardTitleIdForEntry(entryName: String, isDirectory: Boolean): String? {
        if (isIgnoredEntryName(entryName)) return null
        val trimmed = entryName.trim()
        val ext = trimmed.substringAfterLast('.', "").lowercase()
        val stem = if (isDirectory) {
            if (ext in MEMCARD_EXTENSIONS) trimmed.substringBeforeLast('.') else trimmed
        } else {
            if (ext !in MEMCARD_EXTENSIONS) return null
            trimmed.substringBeforeLast('.')
        }
        val suffix = when {
            isDirectory -> "_DIR"
            ext == "ps2" -> ""
            else -> "_${ext.uppercase()}"
        }
        val normalizedKey = normalizeKey(stem, maxLength = MAX_KEY_LENGTH - suffix.length) ?: return null
        val candidate = "$MEMCARD_PREFIX$normalizedKey$suffix"
        return candidate.takeIf(::isValidPs2DriveTitleId)
    }

    fun saveStateTitleIdForFile(fileName: String): String? {
        if (isIgnoredEntryName(fileName)) return null
        val trimmed = fileName.trim()
        if (!trimmed.endsWith(".p2s", ignoreCase = true)) return null

        val serialMatch = PS2_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null) {
            val prefix = serialMatch.groupValues[1].uppercase()
            val digits = serialMatch.groupValues[2]
            return "$SSTATE_PREFIX$prefix-$digits".takeIf(::isValidPs2DriveTitleId)
        }

        var stem = trimmed.dropLast(4).trim()
        stem = SSTATE_SLOT_SUFFIX_REGEX.replace(stem, "").trim()
        stem = SSTATE_CRC_SUFFIX_REGEX.replace(stem, "").trim()
        val normalizedKey = normalizeKey(stem, maxLength = MAX_KEY_LENGTH) ?: return null
        return "$SSTATE_PREFIX$normalizedKey".takeIf(::isValidPs2DriveTitleId)
    }

    fun stripCategoryPrefixesFromZipEntry(cleanPath: String, normalizedTitleId: String): String {
        var path = cleanPath
        if (path.startsWith("$normalizedTitleId/", ignoreCase = true)) {
            path = path.substring(normalizedTitleId.length + 1)
        }
        when (categoryOf(normalizedTitleId)) {
            SaveCategory.MEMCARD -> {
                // Evitar recortar `memcards/` cuando la propia Folder Memory Card se llama `memcards`
                if (normalizedTitleId != "${MEMCARD_PREFIX}MEMCARDS_DIR" &&
                    path.startsWith("$MEMCARDS_DIR/", ignoreCase = true)
                ) {
                    path = path.substring(MEMCARDS_DIR.length + 1)
                }
            }
            SaveCategory.SAVE_STATE -> {
                if (path.startsWith("$SSTATES_DIR/", ignoreCase = true)) {
                    path = path.substring(SSTATES_DIR.length + 1)
                }
            }
            null -> Unit
        }
        return path
    }

    /**
     * Valida que una entrada descomprimida del ZIP pertenezca realmente al `normalizedTitleId` objetivo
     * para evitar borrados cruzados de otras tarjetas/juegos o carpetas huérfanas dentro de `sstates/`.
     */
    fun isValidZipEntryForTarget(
        entryPath: String,
        isDirectory: Boolean,
        normalizedTitleId: String
    ): Boolean {
        val category = categoryOf(normalizedTitleId) ?: return false
        val trimmed = entryPath.trim('/')
        if (trimmed.isEmpty() || !isSafeRelativeZipPath(trimmed)) return false

        return when (category) {
            SaveCategory.MEMCARD -> {
                val topSegment = trimmed.substringBefore('/')
                val isFolderEntry = isDirectory || trimmed.contains('/')
                memcardTitleIdForEntry(topSegment, isDirectory = isFolderEntry) == normalizedTitleId
            }
            SaveCategory.SAVE_STATE -> {
                if (isDirectory || trimmed.contains('/')) return false
                saveStateTitleIdForFile(trimmed) == normalizedTitleId
            }
        }
    }

    /**
     * Valida localmente la integridad y pertenencia de un archivo ZIP antes de crear backups o
     * iniciar operaciones destructivas sobre el destino.
     */
    fun validateZipFile(zipFile: File, titleId: String, isArmsX2: Boolean): Boolean {
        if (!zipFile.exists() || !zipFile.isFile || zipFile.length() <= MIN_VALID_ZIP_BYTES) return false
        val normalized = titleId.trim().uppercase()
        if (isArmsX2 && categoryOf(normalized) == null) return false

        return runCatching {
            var validFileCount = 0
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        if (!isSafeRelativeZipPath(cleanPath)) return@runCatching false
                        val entryPath = if (isArmsX2) {
                            stripCategoryPrefixesFromZipEntry(cleanPath, normalized)
                        } else if (cleanPath.startsWith("$normalized/", ignoreCase = true)) {
                            cleanPath.substring(normalized.length + 1)
                        } else {
                            cleanPath
                        }
                        if (entryPath.isNotEmpty()) {
                            if (isArmsX2 && !isValidZipEntryForTarget(entryPath, entry.isDirectory, normalized)) {
                                return@runCatching false
                            }
                            if (!entry.isDirectory) {
                                validFileCount++
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            validFileCount > 0
        }.getOrDefault(false)
    }

    private fun normalizeKey(raw: String, maxLength: Int = MAX_KEY_LENGTH): String? {
        if (maxLength <= 0) return null
        val trimmed = raw.trim()
        val serialMatch = PS2_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null && serialMatch.range.last == trimmed.length - 1) {
            val serial = "${serialMatch.groupValues[1].uppercase()}-${serialMatch.groupValues[2]}"
            if (serial.length <= maxLength) return serial
        }
        val cleaned = trimmed
            .uppercase()
            .replace(SANITIZE_KEY_REGEX, "_")
            .trim('_', '-')
            .take(maxLength)
            .trim('_', '-')
        return cleaned.takeIf { it.isNotEmpty() && it.first().isLetterOrDigit() }
    }
}
