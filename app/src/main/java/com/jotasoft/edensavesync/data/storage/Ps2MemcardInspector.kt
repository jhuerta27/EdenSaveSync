package com.jotasoft.edensavesync.data.storage

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal data class Ps2MemcardInspection(
    val isValidPs2Image: Boolean,
    val isEmpty: Boolean,
    val gameSerials: List<String>
)

/**
 * Lector en modo **solo lectura** del sistema de archivos de tarjetas de memoria de PS2 (`.ps2`)
 * y *Folder Memory Cards* de PCSX2/ARMSX2.
 *
 * Permite:
 * 1. Detectar si una tarjeta de memoria está completamente vacía (solo entradas `.` y `..`).
 * 2. Extraer los seriales de los juegos guardados en su directorio raíz (p. ej. `BESCES-50971...` -> `SCES-50971`).
 *
 * Nunca modifica el archivo `.ps2` y solo lee unos pocos kilobytes (superbloque, FAT y directorio raíz).
 */
internal object Ps2MemcardInspector {

    private val MAGIC_BYTES = "Sony PS2 Memory Card Format ".toByteArray(Charsets.US_ASCII)
    private const val SUPERBLOCK_SIZE = 340
    private const val DIR_ENTRY_SIZE = 512
    private const val DF_EXISTS = 0x8000
    private const val MAX_ROOT_CLUSTERS = 512
    private const val MAX_ROOT_ENTRIES = 4096

    // Formatos habituales en PS2MC: BESCES-50971..., BASCUS-97399..., BISLPS-25001..., SLUS-20312...
    private val MEMCARD_SERIAL_REGEX = Regex("(?:^|B[AEIKC])([A-Z]{4})-?(\\d{5})", RegexOption.IGNORE_CASE)

    private interface RandomAccessReader {
        val totalSize: Long
        fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Boolean
    }

    fun inspectFile(file: File): Ps2MemcardInspection {
        if (!file.isFile || file.length() < SUPERBLOCK_SIZE) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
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
        }.getOrDefault(Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList()))
    }

    fun inspectFileChannel(channel: FileChannel, fileSize: Long): Ps2MemcardInspection {
        if (fileSize < SUPERBLOCK_SIZE) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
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
        }.getOrDefault(Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList()))
    }

    fun inspectBytes(data: ByteArray): Ps2MemcardInspection {
        if (data.size < SUPERBLOCK_SIZE) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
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

    fun inspectFolderEntryNames(childDirNames: List<String>): Ps2MemcardInspection {
        val validDirs = childDirNames.filter { name ->
            name.isNotBlank() &&
                !name.startsWith(".") &&
                !name.equals("_pcsx2_superblock", ignoreCase = true)
        }
        if (validDirs.isEmpty()) {
            return Ps2MemcardInspection(isValidPs2Image = true, isEmpty = true, gameSerials = emptyList())
        }
        val serials = validDirs.mapNotNull(::extractSerialFromEntryName).distinct()
        return Ps2MemcardInspection(isValidPs2Image = true, isEmpty = false, gameSerials = serials)
    }

    fun extractSerialFromEntryName(entryName: String): String? {
        val match = MEMCARD_SERIAL_REGEX.find(entryName.trim()) ?: return null
        val prefix = match.groupValues[1].uppercase()
        val digits = match.groupValues[2]
        return "$prefix-$digits"
    }

    private fun inspectReader(reader: RandomAccessReader): Ps2MemcardInspection {
        val sb = ByteArray(SUPERBLOCK_SIZE)
        if (!reader.readAt(0L, sb, 0, SUPERBLOCK_SIZE)) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
        }
        for (i in MAGIC_BYTES.indices) {
            if (sb[i] != MAGIC_BYTES[i]) {
                return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
            }
        }

        val pageLen = readU16LE(sb, 0x28)
        val pagesPerCluster = readU16LE(sb, 0x2A)
        val clustersPerCard = readU32LE(sb, 0x30)
        val allocOffset = readU32LE(sb, 0x34)
        val rootDirCluster = readU32LE(sb, 0x3C)

        if (pageLen !in 256..4096 ||
            pagesPerCluster !in 1..16 ||
            clustersPerCard <= 0 ||
            allocOffset <= 0 ||
            allocOffset >= clustersPerCard ||
            rootDirCluster < 0
        ) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
        }

        val clusterSize = pageLen * pagesPerCluster
        if (clusterSize < DIR_ENTRY_SIZE || clusterSize % DIR_ENTRY_SIZE != 0) {
            return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
        }

        val spareSize = (pageLen / 128) * 4
        val totalPages = clustersPerCard.toLong() * pagesPerCluster.toLong()
        val expectedWithEcc = totalPages * (pageLen + spareSize).toLong()
        val expectedNoEcc = totalPages * pageLen.toLong()
        val rawPageSize = when {
            reader.totalSize >= expectedWithEcc -> pageLen + spareSize
            reader.totalSize >= expectedNoEcc -> pageLen
            else -> return Ps2MemcardInspection(isValidPs2Image = false, isEmpty = false, gameSerials = emptyList())
        }

        val ifcList = IntArray(32) { i -> readU32LE(sb, 0x50 + i * 4) }
        val clusterCache = HashMap<Int, ByteArray>()

        fun readPhysicalCluster(physicalCluster: Int): ByteArray? {
            if (physicalCluster < 0 || physicalCluster >= clustersPerCard) return null
            clusterCache[physicalCluster]?.let { return it }
            val out = ByteArray(clusterSize)
            for (p in 0 until pagesPerCluster) {
                val pageOffset = (physicalCluster.toLong() * pagesPerCluster + p) * rawPageSize.toLong()
                if (!reader.readAt(pageOffset, out, p * pageLen, pageLen)) return null
            }
            if (clusterCache.size < 64) {
                clusterCache[physicalCluster] = out
            }
            return out
        }

        val fatEntriesPerCluster = clusterSize / 4
        fun nextAllocCluster(allocCluster: Int): Int? {
            if (allocCluster < 0) return null
            val fatOffset = allocCluster % fatEntriesPerCluster
            val indirectIndex = allocCluster / fatEntriesPerCluster
            val indirectOffset = indirectIndex % fatEntriesPerCluster
            val dblIndirectIndex = indirectIndex / fatEntriesPerCluster
            if (dblIndirectIndex !in ifcList.indices) return null

            val ifcCluster = ifcList[dblIndirectIndex]
            if (ifcCluster <= 0 || ifcCluster >= clustersPerCard) return null
            val ifcData = readPhysicalCluster(ifcCluster) ?: return null

            val fatCluster = readU32LE(ifcData, indirectOffset * 4)
            if (fatCluster <= 0 || fatCluster >= clustersPerCard) return null
            val fatData = readPhysicalCluster(fatCluster) ?: return null

            val fatEntry = readU32LE(fatData, fatOffset * 4)
            if ((fatEntry and Int.MIN_VALUE) == 0) return null // no asignado
            val next = fatEntry and 0x7FFFFFFF
            return if (next == 0x7FFFFFFF) null else next
        }

        val entriesPerCluster = clusterSize / DIR_ENTRY_SIZE
        val visited = mutableSetOf<Int>()
        var currentAlloc: Int? = rootDirCluster
        var entriesRead = 0
        var declaredRootLength = MAX_ROOT_ENTRIES
        var saveEntryCount = 0
        val foundSerials = linkedSetOf<String>()

        while (currentAlloc != null &&
            entriesRead < declaredRootLength &&
            visited.add(currentAlloc) &&
            visited.size <= MAX_ROOT_CLUSTERS
        ) {
            val clusterBytes = readPhysicalCluster(allocOffset + currentAlloc) ?: break
            for (slot in 0 until entriesPerCluster) {
                if (entriesRead >= declaredRootLength) break
                val off = slot * DIR_ENTRY_SIZE
                val mode = readU16LE(clusterBytes, off)
                val length = readU32LE(clusterBytes, off + 0x04)
                val name = readNullTerminatedAscii(clusterBytes, off + 0x40, 32)

                if (entriesRead == 0) {
                    if (length in 2..MAX_ROOT_ENTRIES) {
                        declaredRootLength = length
                    }
                } else if ((mode and DF_EXISTS) != 0 && name.isNotBlank() && name != "." && name != "..") {
                    saveEntryCount++
                    extractSerialFromEntryName(name)?.let { foundSerials.add(it) }
                }
                entriesRead++
            }
            currentAlloc = nextAllocCluster(currentAlloc)
        }

        if (entriesRead < 2) {
            // Una tarjeta PS2 válida siempre contiene al menos `.` y `..`; si no se pudo leer
            // el directorio raíz (imagen truncada o dañada), no ocultarla como si estuviera vacía.
            return Ps2MemcardInspection(
                isValidPs2Image = false,
                isEmpty = false,
                gameSerials = emptyList()
            )
        }

        return Ps2MemcardInspection(
            isValidPs2Image = true,
            isEmpty = saveEntryCount == 0,
            gameSerials = foundSerials.toList()
        )
    }

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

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
