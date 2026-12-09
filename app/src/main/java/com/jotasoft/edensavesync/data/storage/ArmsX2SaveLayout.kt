package com.jotasoft.edensavesync.data.storage

/**
 * Reglas de nomenclatura y agrupación para las partidas de ARMSX2 (`come.nanodata.armsx2`):
 * - Tarjetas de memoria virtuales en `memcards/`: archivos `.ps2` / `.mcd` / `.mcr` o carpetas de tarjeta
 *   de memoria (Folder Memory Card), normalizados con prefijo `MEMCARD_<ID>`.
 * - Estados guardados rápidos en `sstates/`: archivos `.p2s` agrupados por serial de juego PS2
 *   (p. ej. `SLUS-20062 (A1B2C3D4).00.p2s` -> `SSTATE_SLUS-20062`).
 */
internal object ArmsX2SaveLayout {
    const val MEMCARDS_DIR = "memcards"
    const val SSTATES_DIR = "sstates"
    const val MEMCARD_PREFIX = "MEMCARD_"
    const val SSTATE_PREFIX = "SSTATE_"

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
        return when {
            upper.startsWith(MEMCARD_PREFIX) && upper.length > MEMCARD_PREFIX.length -> SaveCategory.MEMCARD
            upper.startsWith(SSTATE_PREFIX) && upper.length > SSTATE_PREFIX.length -> SaveCategory.SAVE_STATE
            else -> null
        }
    }

    fun isValidPs2DriveTitleId(titleId: String): Boolean {
        val upper = titleId.trim().uppercase()
        return VALID_PS2_TITLE_ID_REGEX.matches(upper) ||
            PS2_SERIAL_PREFIX_REGEX.matches(upper)
    }

    fun extractInnerKey(titleId: String): String {
        val upper = titleId.trim().uppercase()
        return when {
            upper.startsWith(MEMCARD_PREFIX) -> upper.removePrefix(MEMCARD_PREFIX)
            upper.startsWith(SSTATE_PREFIX) -> upper.removePrefix(SSTATE_PREFIX)
            else -> upper
        }
    }

    fun isIgnoredEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".")) return true
        val lower = name.lowercase()
        return IGNORED_SUFFIXES.any { lower.endsWith(it) }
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
        val normalizedKey = normalizeKey(stem) ?: return null
        return "$MEMCARD_PREFIX$normalizedKey"
    }

    fun saveStateTitleIdForFile(fileName: String): String? {
        if (isIgnoredEntryName(fileName)) return null
        val trimmed = fileName.trim()
        if (!trimmed.endsWith(".p2s", ignoreCase = true)) return null

        val serialMatch = PS2_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null) {
            val prefix = serialMatch.groupValues[1].uppercase()
            val digits = serialMatch.groupValues[2]
            return "$SSTATE_PREFIX$prefix-$digits"
        }

        var stem = trimmed.dropLast(4).trim()
        stem = SSTATE_SLOT_SUFFIX_REGEX.replace(stem, "").trim()
        stem = SSTATE_CRC_SUFFIX_REGEX.replace(stem, "").trim()
        val normalizedKey = normalizeKey(stem) ?: return null
        return "$SSTATE_PREFIX$normalizedKey"
    }

    fun stripCategoryPrefixesFromZipEntry(cleanPath: String, normalizedTitleId: String): String {
        var path = cleanPath
        if (path.startsWith("$normalizedTitleId/", ignoreCase = true)) {
            path = path.substring(normalizedTitleId.length + 1)
        }
        val expectedSubdir = when (categoryOf(normalizedTitleId)) {
            SaveCategory.MEMCARD -> "$MEMCARDS_DIR/"
            SaveCategory.SAVE_STATE -> "$SSTATES_DIR/"
            null -> null
        }
        if (expectedSubdir != null && path.startsWith(expectedSubdir, ignoreCase = true)) {
            path = path.substring(expectedSubdir.length)
        }
        return path
    }

    private fun normalizeKey(raw: String): String? {
        val trimmed = raw.trim()
        val serialMatch = PS2_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null && serialMatch.range.last == trimmed.length - 1) {
            return "${serialMatch.groupValues[1].uppercase()}-${serialMatch.groupValues[2]}"
        }
        val cleaned = trimmed
            .uppercase()
            .replace(SANITIZE_KEY_REGEX, "_")
            .trim('_')
            .take(64)
        return cleaned.takeIf { it.isNotEmpty() }
    }
}
