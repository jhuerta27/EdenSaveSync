package com.jotasoft.edensavesync.data.storage

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Reglas de nomenclatura, validación y agrupación para las partidas de ARMSX3 (`com.armsx3` / `com.armsx3.play`),
 * basado en RPCS3:
 * - **Partidas guardadas (`config/dev_hdd0/home/<user>/savedata/<SAVE_DIR>/`)**:
 *   Cada juego puede tener una o varias carpetas de guardado con prefijo de Title ID PS3
 *   (p. ej. `BLUS30732-AUTO/`, `BLUS30732-00/` -> `SAVEDATA_BLUS30732`), conservando intacto
 *   el nombre exacto de cada carpeta dentro del ZIP porque PS3 identifica los guardados por
 *   `dirNamePrefix` / `SAVEDATA_DIRECTORY`.
 * - **Estados guardados (`config/savestates/<TITLE_ID>/`, y fallbacks `savestates/` o `sstates/`)**:
 *   Carpetas por Title ID PS3 con archivos `.SAVESTAT` / `.SAVESTAT.zst` / `.SAVESTAT.gz` y
 *   ranuras numeradas en `armsx3_slots/` (con sus miniaturas `.thumb`) -> `SSTATE_<TITLE_ID>`.
 */
internal object ArmsX3SaveLayout {
    const val CONFIG_DIR = "config"
    const val DEV_HDD0_DIR = "dev_hdd0"
    const val HOME_DIR = "home"
    const val DEFAULT_USER_ID = "00000001"
    const val SAVEDATA_DIR = "savedata"
    const val SAVESTATES_DIR = "savestates"
    const val LEGACY_SSTATES_DIR = "sstates"
    const val SLOTS_SUBDIR = "armsx3_slots"

    const val SAVEDATA_PREFIX = "SAVEDATA_"
    const val SSTATE_PREFIX = "SSTATE_"

    private const val MAX_KEY_LENGTH = 64
    private const val MIN_VALID_ZIP_BYTES = 22L

    private val SAVESTATE_SUFFIXES = listOf(".SAVESTAT.zst", ".SAVESTAT.gz", ".SAVESTAT")
    private val IGNORED_SUFFIXES = listOf(".bak", ".backup", ".tmp", ".lock")
    // Prefijos oficiales de PS3 (discos y PSN): permiten dígitos de ranura pegados sin separador
    // (p. ej. `BLUS3010900`, `BCUS9811100`, `BLES018070000`, `BCUS9817400`).
    private val OFFICIAL_PS3_SERIAL_PREFIX_REGEX =
        Regex("^((?:B[CL]|NP)[A-Z]{2}|MRTC|SCJC|XCUS)[-_]?(\\d{5})", RegexOption.IGNORE_CASE)
    private val GENERIC_PS3_SERIAL_PREFIX_REGEX = Regex("^([A-Za-z]{4})[-_]?(\\d{5})(?!\\d)")
    private val USER_ID_8_DIGITS_REGEX = Regex("^\\d{8}$")
    private val STRIP_SAVEDATA_HOME_PREFIX_REGEX = Regex(
        "^(?:config/)?(?:dev_hdd0/)?(?:home/\\d{8}/)?savedata/",
        RegexOption.IGNORE_CASE
    )
    private val STRIP_SAVESTATES_PREFIX_REGEX = Regex(
        "^(?:config/)?(?:savestates|sstates)/",
        RegexOption.IGNORE_CASE
    )
    private val SANITIZE_KEY_REGEX = Regex("[^A-Z0-9_-]+")
    private val VALID_PS3_TITLE_ID_REGEX = Regex("^(?:SAVEDATA|SSTATE)_[A-Z0-9][A-Z0-9_-]{0,63}$")

    enum class SaveCategory {
        SAVE_DATA,
        SAVE_STATE
    }

    fun isUserIdDirName(name: String): Boolean = USER_ID_8_DIGITS_REGEX.matches(name.trim())

    fun categoryOf(titleId: String): SaveCategory? {
        val upper = titleId.trim().uppercase()
        if (!VALID_PS3_TITLE_ID_REGEX.matches(upper)) return null
        return when {
            upper.startsWith(SAVEDATA_PREFIX) -> SaveCategory.SAVE_DATA
            upper.startsWith(SSTATE_PREFIX) -> SaveCategory.SAVE_STATE
            else -> null
        }
    }

    fun isValidPs3DriveTitleId(titleId: String): Boolean =
        VALID_PS3_TITLE_ID_REGEX.matches(titleId.trim().uppercase())

    fun extractInnerKey(titleId: String): String {
        val upper = titleId.trim().uppercase()
        return when {
            upper.startsWith(SAVEDATA_PREFIX) -> upper.removePrefix(SAVEDATA_PREFIX)
            upper.startsWith(SSTATE_PREFIX) -> upper.removePrefix(SSTATE_PREFIX)
            else -> upper
        }
    }

    fun extractCatalogSerial(titleId: String): String = extractInnerKey(titleId)

    fun extractPs3Serial(raw: String): String? {
        val trimmed = raw.trim()
        val match = OFFICIAL_PS3_SERIAL_PREFIX_REGEX.find(trimmed)
            ?: GENERIC_PS3_SERIAL_PREFIX_REGEX.find(trimmed)
            ?: return null
        return "${match.groupValues[1].uppercase()}${match.groupValues[2]}"
    }

    fun isIgnoredEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".")) return true
        val lower = name.lowercase()
        return IGNORED_SUFFIXES.any { lower.endsWith(it) }
    }

    fun isCompressedSaveStateFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        return lower.endsWith(".savestat.zst") || lower.endsWith(".savestat.gz")
    }

    fun isSaveStateFileName(fileName: String): Boolean {
        if (isIgnoredEntryName(fileName)) return false
        val trimmed = fileName.trim()
        return SAVESTATE_SUFFIXES.any { trimmed.endsWith(it, ignoreCase = true) }
    }

    fun isSafeRelativeZipPath(cleanPath: String): Boolean {
        val trimmed = cleanPath.removeSuffix("/")
        if (trimmed.isBlank()) return false
        return trimmed.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    fun saveDataTitleIdForDir(dirName: String): String? {
        if (isIgnoredEntryName(dirName)) return null
        val trimmed = dirName.trim()
        val serial = extractPs3Serial(trimmed)
        if (serial != null) {
            return "$SAVEDATA_PREFIX$serial".takeIf(::isValidPs3DriveTitleId)
        }
        val key = normalizeKey(trimmed, maxLength = MAX_KEY_LENGTH) ?: return null
        return "$SAVEDATA_PREFIX$key".takeIf(::isValidPs3DriveTitleId)
    }

    fun saveStateTitleIdForDir(dirName: String): String? {
        if (isIgnoredEntryName(dirName)) return null
        val trimmed = dirName.trim()
        val serial = extractPs3Serial(trimmed)
        if (serial != null) {
            return "$SSTATE_PREFIX$serial".takeIf(::isValidPs3DriveTitleId)
        }
        val key = normalizeKey(trimmed, maxLength = MAX_KEY_LENGTH) ?: return null
        return "$SSTATE_PREFIX$key".takeIf(::isValidPs3DriveTitleId)
    }

    fun stripCategoryPrefixesFromZipEntry(cleanPath: String, normalizedTitleId: String): String {
        var path = cleanPath
        if (path.startsWith("$normalizedTitleId/", ignoreCase = true)) {
            path = path.substring(normalizedTitleId.length + 1)
        }
        when (categoryOf(normalizedTitleId)) {
            SaveCategory.SAVE_DATA -> {
                if (normalizedTitleId != "${SAVEDATA_PREFIX}SAVEDATA") {
                    path = STRIP_SAVEDATA_HOME_PREFIX_REGEX.replaceFirst(path, "")
                }
            }
            SaveCategory.SAVE_STATE -> {
                if (normalizedTitleId != "${SSTATE_PREFIX}SAVESTATES" &&
                    normalizedTitleId != "${SSTATE_PREFIX}SSTATES"
                ) {
                    path = STRIP_SAVESTATES_PREFIX_REGEX.replaceFirst(path, "")
                }
            }
            null -> Unit
        }
        return path
    }

    fun isValidZipEntryForTarget(
        entryPath: String,
        isDirectory: Boolean,
        normalizedTitleId: String
    ): Boolean {
        val category = categoryOf(normalizedTitleId) ?: return false
        val trimmed = entryPath.trim('/')
        if (trimmed.isEmpty() || !isSafeRelativeZipPath(trimmed)) return false

        // Tanto los guardados PS3 como los savestates viven dentro de su carpeta raíz (<SAVE_DIR>/ o <TITLE_ID>/)
        if (!isDirectory && !trimmed.contains('/')) return false
        val topSegment = trimmed.substringBefore('/')
        return when (category) {
            SaveCategory.SAVE_DATA -> saveDataTitleIdForDir(topSegment) == normalizedTitleId
            SaveCategory.SAVE_STATE -> saveStateTitleIdForDir(topSegment) == normalizedTitleId
        }
    }

    fun validateZipFile(zipFile: File, titleId: String): Boolean {
        if (!zipFile.exists() || !zipFile.isFile || zipFile.length() <= MIN_VALID_ZIP_BYTES) return false
        val normalized = titleId.trim().uppercase()
        val category = categoryOf(normalized) ?: return false

        return runCatching {
            var validFileCount = 0
            var primaryStateCount = 0
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val cleanPath = entry.name.trimStart('/', '\\').replace('\\', '/')
                    if (cleanPath.isNotEmpty()) {
                        if (!isSafeRelativeZipPath(cleanPath)) return@runCatching false
                        val entryPath = stripCategoryPrefixesFromZipEntry(cleanPath, normalized)
                        if (entryPath.isNotEmpty()) {
                            if (!isValidZipEntryForTarget(entryPath, entry.isDirectory, normalized)) {
                                return@runCatching false
                            }
                            if (!entry.isDirectory) {
                                validFileCount++
                                if (category == SaveCategory.SAVE_STATE) {
                                    val fileName = entryPath.substringAfterLast('/')
                                    if (isSaveStateFileName(fileName)) {
                                        primaryStateCount++
                                    }
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            if (category == SaveCategory.SAVE_STATE) {
                primaryStateCount > 0
            } else {
                validFileCount > 0
            }
        }.getOrDefault(false)
    }

    private fun normalizeKey(raw: String, maxLength: Int = MAX_KEY_LENGTH): String? {
        if (maxLength <= 0) return null
        val cleaned = raw.trim()
            .uppercase()
            .replace(SANITIZE_KEY_REGEX, "_")
            .trim('_', '-')
            .take(maxLength)
            .trim('_', '-')
        return cleaned.takeIf { it.isNotEmpty() && it.first().isLetterOrDigit() }
    }
}
