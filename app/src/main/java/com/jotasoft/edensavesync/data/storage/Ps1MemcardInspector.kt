package com.jotasoft.edensavesync.data.storage

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal data class Ps1MemcardInspection(
    val isValidPs1Image: Boolean,
    val isEmpty: Boolean,
    val gameSerials: List<String>
)

/**
 * Lector en modo **solo lectura** de tarjetas de memoria de PlayStation 1 (`.mcd`, `.mcr`, `.srm`,
 * `.ps1` de 128 KiB y `.gme` DexDrive) y de cabeceras de estados `.psxlabstate` de ARMSX1.
 *
 * Permite:
 * 1. Detectar si una tarjeta de memoria PS1 está completamente vacía (15 bloques de directorio libres
 *    o borrados con checksum XOR válido, sin ocultar nunca imágenes corruptas o no estándar).
 * 2. Extraer los seriales de los juegos guardados en los bloques activos (`0x51`, p. ej. `BASLUS-00594...` -> `SLUS-00594`).
 * 3. Leer el serial de juego incrustado en la cabecera de los estados `.psxlabstate` de PSX Lab sin tocar el payload.
 */
internal object Ps1MemcardInspector {

    const val RAW_MEMCARD_SIZE = 128 * 1024 // 131,072 bytes (1024 frames x 128 bytes)
    private const val FRAME_SIZE = 128
    private const val HEADER_AND_DIR_BYTES = 16 * FRAME_SIZE // 2,048 bytes (frames 0..15)
    private const val DEXDRIVE_HEADER_SIZE = 3904
    const val MAX_PREFIX_READ_BYTES = DEXDRIVE_HEADER_SIZE + HEADER_AND_DIR_BYTES // 5,952 bytes
    private val DEXDRIVE_MAGIC = "123-456-STD".toByteArray(Charsets.US_ASCII)

    private const val BLOCK_IN_USE_FIRST = 0x51
    private const val BLOCK_IN_USE_MIDDLE = 0x52
    private const val BLOCK_IN_USE_END = 0x53
    private val VALID_EMPTY_BLOCK_STATES = setOf(0xA0, 0xA1, 0xA2, 0xA3, -1) // 0xFFFFFFFF == -1

    private const val PSXLAB_STATE_MAGIC = 0x50534C41 // "PSLA"
    private const val PSXLAB_MIN_VERSION = 2
    private const val PSXLAB_MAX_VERSION = 16

    // Formatos habituales en PS1MC: BASLUS-00594..., BESCES-00867..., BISLPS-01230..., SLUS-00594...
    private val MEMCARD_SERIAL_REGEX = Regex("(?:^|B[AEIKC])([A-Z]{4})[-_]?(\\d{3})\\.?(\\d{2})", RegexOption.IGNORE_CASE)
    private val PSXLAB_IDENTITY_SERIAL_REGEX = Regex("^psx:([A-Z]{4}-\\d{5}):[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    private val GENERIC_SERIAL_REGEX = Regex("(?<![A-Za-z0-9])([A-Z]{4})[-_](\\d{3})\\.?(\\d{2})(?!\\d)", RegexOption.IGNORE_CASE)

    private interface RandomAccessReader {
        val totalSize: Long
        fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean
    }

    fun inspectFile(file: File): Ps1MemcardInspection {
        if (!file.isFile || file.length() < RAW_MEMCARD_SIZE) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val reader = object : RandomAccessReader {
                    override val totalSize: Long = raf.length()
                    override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean {
                        if (offset < 0L || offset + length > totalSize) return false
                        raf.seek(offset)
                        var remaining = length
                        var curOffset = destOffset
                        while (remaining > 0) {
                            val n = raf.read(dest, curOffset, remaining)
                            if (n <= 0) return false
                            curOffset += n
                            remaining -= n
                        }
                        return true
                    }
                }
                inspectReader(reader)
            }
        }.getOrDefault(Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList()))
    }

    /**
     * Inspecciona una imagen de tarjeta PS1 leyendo secuencialmente como máximo [MAX_PREFIX_READ_BYTES]
     * (5.952 bytes) desde un [InputStream], evitando fallos `ESPIPE` en proveedores SAF no seekables.
     */
    fun inspectInputStream(input: InputStream, fileSize: Long): Ps1MemcardInspection {
        if (fileSize < RAW_MEMCARD_SIZE) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }
        return runCatching {
            val prefix = ByteArray(MAX_PREFIX_READ_BYTES)
            var filled = 0
            while (filled < prefix.size) {
                val n = input.read(prefix, filled, prefix.size - filled)
                if (n <= 0) break
                filled += n
            }
            if (filled < HEADER_AND_DIR_BYTES) {
                return@runCatching Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
            }
            val reader = object : RandomAccessReader {
                override val totalSize: Long = fileSize
                override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean {
                    if (offset < 0L || offset + length > filled.toLong()) return false
                    System.arraycopy(prefix, offset.toInt(), dest, destOffset, length)
                    return true
                }
            }
            inspectReader(reader)
        }.getOrDefault(Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList()))
    }

    fun inspectFileChannel(channel: FileChannel, fileSize: Long): Ps1MemcardInspection {
        if (fileSize < RAW_MEMCARD_SIZE) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }
        return runCatching {
            val reader = object : RandomAccessReader {
                override val totalSize: Long = fileSize
                override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean {
                    if (offset < 0L || offset + length > totalSize) return false
                    val buf = ByteBuffer.wrap(dest, destOffset, length)
                    var pos = offset
                    while (buf.hasRemaining()) {
                        val n = channel.read(buf, pos)
                        if (n <= 0) return false
                        pos += n
                    }
                    return true
                }
            }
            inspectReader(reader)
        }.getOrDefault(Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList()))
    }

    fun inspectBytes(data: ByteArray): Ps1MemcardInspection {
        if (data.size < RAW_MEMCARD_SIZE) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }
        val reader = object : RandomAccessReader {
            override val totalSize: Long = data.size.toLong()
            override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean {
                if (offset < 0L || offset + length > totalSize) return false
                System.arraycopy(data, offset.toInt(), dest, destOffset, length)
                return true
            }
        }
        return inspectReader(reader)
    }

    fun inspectFolderEntryNames(childNames: List<String>): Ps1MemcardInspection {
        val validEntries = childNames.filter { name ->
            name.isNotBlank() && !name.startsWith(".")
        }
        if (validEntries.isEmpty()) {
            return Ps1MemcardInspection(isValidPs1Image = true, isEmpty = true, gameSerials = emptyList())
        }
        val serials = validEntries.mapNotNull(::extractSerialFromEntryName).distinct()
        return Ps1MemcardInspection(isValidPs1Image = true, isEmpty = false, gameSerials = serials)
    }

    fun extractSerialFromEntryName(entryName: String): String? {
        val match = MEMCARD_SERIAL_REGEX.find(entryName.trim()) ?: return null
        val prefix = match.groupValues[1].uppercase()
        val digits = match.groupValues[2] + match.groupValues[3]
        return "$prefix-$digits"
    }

    /**
     * Lee únicamente la cabecera de un estado `.psxlabstate` (modo solo lectura) para extraer el serial
     * PS1 del juego (p. ej. `psx:SLUS-00594:<sha256>` -> `SLUS-00594`).
     */
    fun inspectPsxLabStateFile(file: File): String? {
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            BufferedInputStream(FileInputStream(file), 512).use(::inspectPsxLabStateStream)
        }.getOrNull()
    }

    fun inspectPsxLabStateStream(input: InputStream): String? = runCatching {
        val din = DataInputStream(input)
        val magic = din.readInt()
        if (magic != PSXLAB_STATE_MAGIC) return@runCatching null
        val version = din.readInt()
        if (version !in PSXLAB_MIN_VERSION..PSXLAB_MAX_VERSION) return@runCatching null
        val game = din.readUTF()
        val disc = din.readUTF()
        val identity = if (version >= 3) din.readUTF() else ""

        if (identity.isNotBlank()) {
            PSXLAB_IDENTITY_SERIAL_REGEX.matchEntire(identity.trim())?.let { match ->
                return@runCatching match.groupValues[1].uppercase()
            }
            extractGenericSerial(identity)?.let { return@runCatching it }
        }
        extractGenericSerial(disc) ?: extractGenericSerial(game)
    }.getOrNull()

    private fun extractGenericSerial(raw: String): String? {
        val match = GENERIC_SERIAL_REGEX.find(raw) ?: return null
        return "${match.groupValues[1].uppercase()}-${match.groupValues[2]}${match.groupValues[3]}"
    }

    private fun inspectReader(reader: RandomAccessReader): Ps1MemcardInspection {
        val probe = ByteArray(16)
        if (!reader.readAt(0L, probe, 0, probe.size)) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }

        val baseOffset = when {
            probe[0] == 'M'.code.toByte() && probe[1] == 'C'.code.toByte() -> 0L
            startsWithMagic(probe, DEXDRIVE_MAGIC) && reader.totalSize >= DEXDRIVE_HEADER_SIZE + RAW_MEMCARD_SIZE ->
                DEXDRIVE_HEADER_SIZE.toLong()
            else -> return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }

        if (reader.totalSize < baseOffset + RAW_MEMCARD_SIZE) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }

        val headerAndDir = ByteArray(HEADER_AND_DIR_BYTES)
        if (!reader.readAt(baseOffset, headerAndDir, 0, HEADER_AND_DIR_BYTES)) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }

        if (headerAndDir[0] != 'M'.code.toByte() || headerAndDir[1] != 'C'.code.toByte()) {
            return Ps1MemcardInspection(isValidPs1Image = false, isEmpty = false, gameSerials = emptyList())
        }

        var hasActiveBlocks = false
        var allEmptySlotsValid = hasValidFrameChecksum(headerAndDir, 0)
        val foundSerials = linkedSetOf<String>()
        for (slot in 1..15) {
            val frameOffset = slot * FRAME_SIZE
            val blockState = readU32LE(headerAndDir, frameOffset)
            when (blockState) {
                BLOCK_IN_USE_FIRST -> {
                    hasActiveBlocks = true
                    val fileName = readNullTerminatedAscii(headerAndDir, frameOffset + 0x0A, 20)
                    if (fileName.isNotBlank()) {
                        extractSerialFromEntryName(fileName)?.let { foundSerials.add(it) }
                    }
                }
                BLOCK_IN_USE_MIDDLE,
                BLOCK_IN_USE_END -> {
                    hasActiveBlocks = true
                }
                else -> {
                    if (blockState !in VALID_EMPTY_BLOCK_STATES ||
                        !hasValidFrameChecksum(headerAndDir, frameOffset)
                    ) {
                        allEmptySlotsValid = false
                    }
                }
            }
        }

        if (!hasActiveBlocks && !allEmptySlotsValid) {
            // Imagen con cabecera "MC" pero frames de directorio corruptos o a cero:
            // no marcarla como vacía para no ocultarla accidentalmente al usuario.
            return Ps1MemcardInspection(
                isValidPs1Image = false,
                isEmpty = false,
                gameSerials = emptyList()
            )
        }

        return Ps1MemcardInspection(
            isValidPs1Image = true,
            isEmpty = !hasActiveBlocks,
            gameSerials = foundSerials.toList()
        )
    }

    private fun hasValidFrameChecksum(bytes: ByteArray, frameOffset: Int): Boolean {
        var xor = 0
        for (i in frameOffset until frameOffset + FRAME_SIZE - 1) {
            xor = xor xor (bytes[i].toInt() and 0xFF)
        }
        return (xor and 0xFF) == (bytes[frameOffset + FRAME_SIZE - 1].toInt() and 0xFF)
    }

    private fun startsWithMagic(bytes: ByteArray, magic: ByteArray): Boolean {
        if (bytes.size < magic.size) return false
        for (i in magic.indices) {
            if (bytes[i] != magic[i]) return false
        }
        return true
    }

    private fun readU32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readNullTerminatedAscii(bytes: ByteArray, offset: Int, maxLen: Int): String {
        var len = 0
        while (len < maxLen && bytes[offset + len].toInt() != 0) {
            len++
        }
        return String(bytes, offset, len, Charsets.US_ASCII)
    }
}
