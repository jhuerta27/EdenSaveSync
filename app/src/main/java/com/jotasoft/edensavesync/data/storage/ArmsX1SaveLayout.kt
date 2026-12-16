package com.jotasoft.edensavesync.data.storage

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Reglas de nomenclatura, validación y agrupación para las partidas de ARMSX1 (`com.nanodata.armsx`):
 *
 * Soporta tanto la estructura actual del motor propio PSX Lab como la estructura clásica/legacy:
 * - **PSX Lab (ARMSX1 actual)**:
 *   - Tarjetas de memoria en `psxlab/cards/`: `card1.mcd`, `card2.mcd` o tarjetas importadas
 *     (`.mcd`, `.mcr`, `.srm`, `.gme`, `.ps1` o carpeta) -> `MEMCARD_PSXLAB_<ID>[_<EXT>|_DIR]`.
 *   - Estados guardados en `psxlab/states/`: `<sha256>-<slot|autosave>.psxlabstate` y sus miniaturas
 *     `.psxlabstate.png` -> `SSTATE_PSXLAB_<HASH16>`.
 * - **Clásico / Legacy (compatibilidad con compilaciones anteriores / estilo ARMSX2)**:
 *   - Tarjetas de memoria en `memcards/`: `.mcd`, `.mcr`, `.srm`, `.gme`, `.ps1` o carpeta
 *     -> `MEMCARD_<ID>[_<EXT>|_DIR]`.
 *   - Estados guardados en `sstates/`: `.swanstate` (+ `.png` / `.game`), `.sav`, `.p1s`, `.psxs`,
 *     `.sstate`, `.state` -> `SSTATE_<SERIAL_O_CLAVE>`.
 */
internal object ArmsX1SaveLayout {
    const val PSXLAB_DIR = "psxlab"
    const val PSXLAB_CARDS_DIR = "cards"
    const val PSXLAB_STATES_DIR = "states"
    const val MEMCARDS_DIR = "memcards"
    const val SSTATES_DIR = "sstates"

    const val MEMCARD_PREFIX = "MEMCARD_"
    const val SSTATE_PREFIX = "SSTATE_"
    private const val PSXLAB_SUBPREFIX = "PSXLAB_"
    private const val CLASSIC_GUARD_SUBPREFIX = "CLASSIC_"
    const val PSXLAB_MEMCARD_PREFIX = "$MEMCARD_PREFIX$PSXLAB_SUBPREFIX"
    const val PSXLAB_SSTATE_PREFIX = "$SSTATE_PREFIX$PSXLAB_SUBPREFIX"

    private const val MAX_KEY_LENGTH = 64
    private const val MIN_VALID_ZIP_BYTES = 22L

    private val MEMCARD_EXTENSIONS = setOf("mcd", "mcr", "srm", "gme", "ps1")
    private val CLASSIC_SSTATE_EXTENSIONS = setOf("sav", "p1s", "psxs", "sstate", "state")
    private val IGNORED_SUFFIXES = listOf(".bak", ".backup", ".tmp", ".lock")

    private val PS1_SERIAL_PREFIX_REGEX = Regex("^([A-Za-z]{4})[-_](\\d{3})\\.?(\\d{2})(?=[\\s._(-]|$)")
    private val PSXLAB_STATE_FILE_REGEX = Regex(
        "^([0-9A-Fa-f]{64})-(?:autosave|\\d{1,3})\\.psxlabstate(\\.png)?$",
        RegexOption.IGNORE_CASE
    )
    private val SWAN_STATE_FILE_REGEX = Regex(
        "^(.+?)-(?:autosave|\\d{1,3})\\.swanstate(\\.(?:png|game))?$",
        RegexOption.IGNORE_CASE
    )
    private val SWAN_IDENTITY_HASH_SUFFIX_REGEX = Regex("-[0-9a-f]{1,16}$", RegexOption.IGNORE_CASE)
    private val SSTATE_SLOT_SUFFIX_REGEX = Regex("([._-](?:\\d{1,3}|resume|auto|autosave))$", RegexOption.IGNORE_CASE)
    private val SSTATE_CRC_SUFFIX_REGEX = Regex("\\s*\\([0-9A-Fa-f]{6,8}\\)$")
    private val SANITIZE_KEY_REGEX = Regex("[^A-Z0-9_-]+")
    private val VALID_PS1_TITLE_ID_REGEX = Regex("^(?:MEMCARD|SSTATE)_[A-Z0-9][A-Z0-9_-]{0,63}$")

    enum class SaveCategory {
        MEMCARD,
        SAVE_STATE
    }

    enum class StorageBackend {
        PSXLAB,
        CLASSIC
    }

    fun categoryOf(titleId: String): SaveCategory? {
        val upper = titleId.trim().uppercase()
        if (!VALID_PS1_TITLE_ID_REGEX.matches(upper)) return null
        return when {
            upper.startsWith(MEMCARD_PREFIX) -> SaveCategory.MEMCARD
            upper.startsWith(SSTATE_PREFIX) -> SaveCategory.SAVE_STATE
            else -> null
        }
    }

    fun backendOf(titleId: String): StorageBackend? {
        val upper = titleId.trim().uppercase()
        if (!VALID_PS1_TITLE_ID_REGEX.matches(upper)) return null
        return when {
            upper.startsWith(PSXLAB_MEMCARD_PREFIX) || upper.startsWith(PSXLAB_SSTATE_PREFIX) ->
                StorageBackend.PSXLAB
            upper.startsWith(MEMCARD_PREFIX) || upper.startsWith(SSTATE_PREFIX) ->
                StorageBackend.CLASSIC
            else -> null
        }
    }

    fun isValidPs1DriveTitleId(titleId: String): Boolean =
        VALID_PS1_TITLE_ID_REGEX.matches(titleId.trim().uppercase())

    fun extractInnerKey(titleId: String): String {
        val upper = titleId.trim().uppercase()
        return when {
            upper.startsWith(PSXLAB_MEMCARD_PREFIX) -> upper.removePrefix(PSXLAB_MEMCARD_PREFIX)
            upper.startsWith(PSXLAB_SSTATE_PREFIX) -> upper.removePrefix(PSXLAB_SSTATE_PREFIX)
            upper.startsWith(MEMCARD_PREFIX) -> upper.removePrefix(MEMCARD_PREFIX)
            upper.startsWith(SSTATE_PREFIX) -> upper.removePrefix(SSTATE_PREFIX)
            else -> upper
        }
    }

    fun extractCatalogSerial(titleId: String): String {
        val inner = extractInnerKey(titleId)
        val withoutClassicGuard = if (inner.startsWith(CLASSIC_GUARD_SUBPREFIX)) {
            inner.removePrefix(CLASSIC_GUARD_SUBPREFIX)
        } else {
            inner
        }
        return when {
            withoutClassicGuard.endsWith("_DIR") -> withoutClassicGuard.removeSuffix("_DIR")
            withoutClassicGuard.endsWith("_MCR") -> withoutClassicGuard.removeSuffix("_MCR")
            withoutClassicGuard.endsWith("_SRM") -> withoutClassicGuard.removeSuffix("_SRM")
            withoutClassicGuard.endsWith("_GME") -> withoutClassicGuard.removeSuffix("_GME")
            withoutClassicGuard.endsWith("_PS1") -> withoutClassicGuard.removeSuffix("_PS1")
            withoutClassicGuard.endsWith("_MCD") -> withoutClassicGuard.removeSuffix("_MCD")
            else -> withoutClassicGuard
        }
    }

    fun isIgnoredEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".")) return true
        val lower = name.lowercase()
        return IGNORED_SUFFIXES.any { lower.endsWith(it) }
    }

    fun isSafeRelativeZipPath(cleanPath: String): Boolean {
        val trimmed = cleanPath.removeSuffix("/")
        if (trimmed.isBlank()) return false
        return trimmed.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    fun memcardTitleIdForEntry(
        entryName: String,
        isDirectory: Boolean,
        backend: StorageBackend = StorageBackend.PSXLAB
    ): String? {
        if (isIgnoredEntryName(entryName)) return null
        val trimmed = entryName.trim()
        val ext = trimmed.substringAfterLast('.', "").lowercase()
        val stem = if (isDirectory) {
            if (ext in MEMCARD_EXTENSIONS) trimmed.substringBeforeLast('.') else trimmed
        } else {
            if (ext !in MEMCARD_EXTENSIONS) return null
            trimmed.substringBeforeLast('.')
        }
        val extSuffix = when {
            isDirectory -> "_DIR"
            ext == "mcd" -> ""
            else -> "_${ext.uppercase()}"
        }
        return when (backend) {
            StorageBackend.PSXLAB -> {
                val maxStemLen = MAX_KEY_LENGTH - PSXLAB_SUBPREFIX.length - extSuffix.length
                val normalizedKey = normalizeKey(stem, maxLength = maxStemLen) ?: return null
                "$PSXLAB_MEMCARD_PREFIX$normalizedKey$extSuffix".takeIf(::isValidPs1DriveTitleId)
            }
            StorageBackend.CLASSIC -> {
                val rawKey = normalizeKey(stem, maxLength = MAX_KEY_LENGTH - extSuffix.length) ?: return null
                val guardedKey = if (rawKey == "PSXLAB" || rawKey.startsWith(PSXLAB_SUBPREFIX)) {
                    val maxGuarded = MAX_KEY_LENGTH - CLASSIC_GUARD_SUBPREFIX.length - extSuffix.length
                    val trimmedRaw = normalizeKey(stem, maxLength = maxGuarded) ?: return null
                    "$CLASSIC_GUARD_SUBPREFIX$trimmedRaw"
                } else {
                    rawKey
                }
                "$MEMCARD_PREFIX$guardedKey$extSuffix".takeIf(::isValidPs1DriveTitleId)
            }
        }
    }

    fun saveStateTitleIdForFile(
        fileName: String,
        backend: StorageBackend = StorageBackend.PSXLAB
    ): String? {
        if (isIgnoredEntryName(fileName)) return null
        val trimmed = fileName.trim()
        return when (backend) {
            StorageBackend.PSXLAB -> {
                val match = PSXLAB_STATE_FILE_REGEX.matchEntire(trimmed) ?: return null
                val shortHash = match.groupValues[1].uppercase().take(16)
                "$PSXLAB_SSTATE_PREFIX$shortHash".takeIf(::isValidPs1DriveTitleId)
            }
            StorageBackend.CLASSIC -> {
                val swanMatch = SWAN_STATE_FILE_REGEX.matchEntire(trimmed)
                if (swanMatch != null) {
                    val rawIdentity = swanMatch.groupValues[1].trim()
                    // Detectar serial PS1 antes de retirar el sufijo hash hexadecimal, ya que
                    // un serial sin hash (p. ej. `SLUS-00707-0.swanstate`) termina en `-00707`.
                    val serialMatch = PS1_SERIAL_PREFIX_REGEX.find(rawIdentity)
                    if (serialMatch != null) {
                        val prefix = serialMatch.groupValues[1].uppercase()
                        val digits = serialMatch.groupValues[2] + serialMatch.groupValues[3]
                        return "$SSTATE_PREFIX$prefix-$digits".takeIf(::isValidPs1DriveTitleId)
                    }
                    val baseIdentity = rawIdentity
                        .replace(SWAN_IDENTITY_HASH_SUFFIX_REGEX, "")
                        .trim()
                    return buildClassicSaveStateId(baseIdentity)
                }

                val effectiveName = if (trimmed.endsWith(".png", ignoreCase = true)) {
                    trimmed.dropLast(4)
                } else {
                    trimmed
                }
                val ext = effectiveName.substringAfterLast('.', "").lowercase()
                if (ext !in CLASSIC_SSTATE_EXTENSIONS) return null

                // Detectar serial PS1 antes de retirar el sufijo de ranura para no truncar
                // nombres en formato punto sin sufijo de slot (p. ej. `SLUS_007.07.p1s`).
                val serialMatch = PS1_SERIAL_PREFIX_REGEX.find(effectiveName)
                if (serialMatch != null) {
                    val prefix = serialMatch.groupValues[1].uppercase()
                    val digits = serialMatch.groupValues[2] + serialMatch.groupValues[3]
                    return "$SSTATE_PREFIX$prefix-$digits".takeIf(::isValidPs1DriveTitleId)
                }

                var stem = effectiveName.substringBeforeLast('.').trim()
                stem = SSTATE_SLOT_SUFFIX_REGEX.replace(stem, "").trim()
                stem = SSTATE_CRC_SUFFIX_REGEX.replace(stem, "").trim()
                buildClassicSaveStateId(stem)
            }
        }
    }

    /**
     * Indica si el archivo es un save state principal (y no un archivo auxiliar como `.png` o `.game`).
     * Evita mostrar miniaturas huérfanas como partidas sincronizables cuando el estado fue borrado.
     */
    fun isPrimarySaveStateFile(
        fileName: String,
        backend: StorageBackend = StorageBackend.PSXLAB
    ): Boolean {
        if (isIgnoredEntryName(fileName)) return false
        val trimmed = fileName.trim()
        return when (backend) {
            StorageBackend.PSXLAB -> {
                val match = PSXLAB_STATE_FILE_REGEX.matchEntire(trimmed) ?: return false
                match.groupValues[2].isEmpty()
            }
            StorageBackend.CLASSIC -> {
                val swanMatch = SWAN_STATE_FILE_REGEX.matchEntire(trimmed)
                if (swanMatch != null) {
                    return swanMatch.groupValues[2].isEmpty()
                }
                val ext = trimmed.substringAfterLast('.', "").lowercase()
                ext in CLASSIC_SSTATE_EXTENSIONS
            }
        }
    }

    fun isPsxLabBinaryStateFile(fileName: String): Boolean {
        val match = PSXLAB_STATE_FILE_REGEX.matchEntire(fileName.trim()) ?: return false
        return match.groupValues[2].isEmpty()
    }

    fun stripCategoryPrefixesFromZipEntry(cleanPath: String, normalizedTitleId: String): String {
        var path = cleanPath
        if (path.startsWith("$normalizedTitleId/", ignoreCase = true)) {
            path = path.substring(normalizedTitleId.length + 1)
        }
        val category = categoryOf(normalizedTitleId)
        val backend = backendOf(normalizedTitleId)
        when (backend) {
            StorageBackend.PSXLAB -> when (category) {
                SaveCategory.MEMCARD -> {
                    if (path.startsWith("$PSXLAB_DIR/$PSXLAB_CARDS_DIR/", ignoreCase = true)) {
                        path = path.substring("$PSXLAB_DIR/$PSXLAB_CARDS_DIR/".length)
                    } else if (normalizedTitleId != "${PSXLAB_MEMCARD_PREFIX}CARDS_DIR" &&
                        path.startsWith("$PSXLAB_CARDS_DIR/", ignoreCase = true)
                    ) {
                        path = path.substring(PSXLAB_CARDS_DIR.length + 1)
                    }
                }
                SaveCategory.SAVE_STATE -> {
                    if (path.startsWith("$PSXLAB_DIR/$PSXLAB_STATES_DIR/", ignoreCase = true)) {
                        path = path.substring("$PSXLAB_DIR/$PSXLAB_STATES_DIR/".length)
                    } else if (path.startsWith("$PSXLAB_STATES_DIR/", ignoreCase = true)) {
                        path = path.substring(PSXLAB_STATES_DIR.length + 1)
                    }
                }
                null -> Unit
            }
            StorageBackend.CLASSIC -> when (category) {
                SaveCategory.MEMCARD -> {
                    if (normalizedTitleId != "${MEMCARD_PREFIX}MEMCARDS_DIR" &&
                        path.startsWith("$MEMCARDS_DIR/", ignoreCase = true)
                    ) {
                        path = path.substring(MEMCARDS_DIR.length + 1)
                    }
                }
                SaveCategory.SAVE_STATE -> {
                    if (path.startsWith("$SSTATES_DIR/", ignoreCase = true)) {
                        path = path.substring(SSTATES_DIR.length + 1)
                    } else if (path.startsWith("$PSXLAB_STATES_DIR/", ignoreCase = true)) {
                        path = path.substring(PSXLAB_STATES_DIR.length + 1)
                    }
                }
                null -> Unit
            }
            null -> Unit
        }
        return path
    }

    /**
     * Valida que una entrada descomprimida del ZIP pertenezca realmente al `normalizedTitleId` objetivo
     * para evitar borrados cruzados de otras tarjetas/juegos o carpetas huérfanas dentro de `states/`.
     */
    fun isValidZipEntryForTarget(
        entryPath: String,
        isDirectory: Boolean,
        normalizedTitleId: String
    ): Boolean {
        val category = categoryOf(normalizedTitleId) ?: return false
        val backend = backendOf(normalizedTitleId) ?: return false
        val trimmed = entryPath.trim('/')
        if (trimmed.isEmpty() || !isSafeRelativeZipPath(trimmed)) return false

        return when (category) {
            SaveCategory.MEMCARD -> {
                val topSegment = trimmed.substringBefore('/')
                val isFolderEntry = isDirectory || trimmed.contains('/')
                memcardTitleIdForEntry(topSegment, isDirectory = isFolderEntry, backend = backend) == normalizedTitleId
            }
            SaveCategory.SAVE_STATE -> {
                if (isDirectory || trimmed.contains('/')) return false
                saveStateTitleIdForFile(trimmed, backend = backend) == normalizedTitleId
            }
        }
    }

    /**
     * Valida localmente la integridad y pertenencia de un archivo ZIP antes de crear backups o
     * iniciar operaciones destructivas sobre el destino.
     */
    fun validateZipFile(zipFile: File, titleId: String): Boolean {
        if (!zipFile.exists() || !zipFile.isFile || zipFile.length() <= MIN_VALID_ZIP_BYTES) return false
        val normalized = titleId.trim().uppercase()
        val category = categoryOf(normalized) ?: return false
        val backend = backendOf(normalized) ?: return false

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
                                if (category == SaveCategory.SAVE_STATE &&
                                    isPrimarySaveStateFile(entryPath, backend)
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
            if (category == SaveCategory.SAVE_STATE) {
                primaryStateCount > 0
            } else {
                validFileCount > 0
            }
        }.getOrDefault(false)
    }

    private fun buildClassicSaveStateId(raw: String): String? {
        val trimmed = raw.trim()
        val serialMatch = PS1_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null) {
            val prefix = serialMatch.groupValues[1].uppercase()
            val digits = serialMatch.groupValues[2] + serialMatch.groupValues[3]
            return "$SSTATE_PREFIX$prefix-$digits".takeIf(::isValidPs1DriveTitleId)
        }

        val normalizedKey = normalizeKey(trimmed, maxLength = MAX_KEY_LENGTH) ?: return null
        val guardedKey = if (normalizedKey == "PSXLAB" || normalizedKey.startsWith(PSXLAB_SUBPREFIX)) {
            val maxGuarded = MAX_KEY_LENGTH - CLASSIC_GUARD_SUBPREFIX.length
            val trimmedRaw = normalizeKey(trimmed, maxLength = maxGuarded) ?: return null
            "$CLASSIC_GUARD_SUBPREFIX$trimmedRaw"
        } else {
            normalizedKey
        }
        return "$SSTATE_PREFIX$guardedKey".takeIf(::isValidPs1DriveTitleId)
    }

    private fun normalizeKey(raw: String, maxLength: Int = MAX_KEY_LENGTH): String? {
        if (maxLength <= 0) return null
        val trimmed = raw.trim()
        val serialMatch = PS1_SERIAL_PREFIX_REGEX.find(trimmed)
        if (serialMatch != null && serialMatch.range.last == trimmed.length - 1) {
            val serial = "${serialMatch.groupValues[1].uppercase()}-${serialMatch.groupValues[2]}${serialMatch.groupValues[3]}"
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
