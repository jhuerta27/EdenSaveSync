package com.jotasoft.edensavesync.data.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Lector en modo **solo lectura** de archivos `PARAM.SFO` de PlayStation 3.
 * Permite extraer metadatos como `TITLE`, `TITLE_ID` y `SAVEDATA_DIRECTORY` sin modificar el archivo.
 */
internal object Ps3ParamSfoInspector {

    private const val MAGIC_LE = 0x46535000L // "\0PSF" little-endian
    private const val FMT_UTF8_SPECIAL = 0x0004
    private const val FMT_UTF8_STRING = 0x0204
    const val MAX_SFO_BYTES = 1024 * 1024
    private const val MAX_ENTRY_COUNT = 4096L
    private const val MAX_DETECTED_TITLE_CHARS = 96
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Limpia el campo `TITLE` de un `PARAM.SFO` de PS3 (algunos juegos incrustan saltos de línea,
     * caracteres de control o espacios duplicados) para usarlo como nombre legible en UI y Drive.
     */
    fun sanitizeGameTitle(rawTitle: String?): String? {
        if (rawTitle.isNullOrBlank()) return null
        val cleaned = buildString(rawTitle.length) {
            for (ch in rawTitle) {
                when {
                    ch == '\r' || ch == '\n' || ch == '\t' -> append(' ')
                    ch.code < 0x20 || ch.code == 0x7F -> Unit
                    else -> append(ch)
                }
            }
        }.replace(WHITESPACE_REGEX, " ").trim()
        if (cleaned.isEmpty()) return null
        return cleaned.take(MAX_DETECTED_TITLE_CHARS).trim().takeIf { it.isNotEmpty() }
    }

    fun readFile(file: File): Map<String, String> {
        if (!file.isFile || file.length() < 20L || file.length() > MAX_SFO_BYTES) return emptyMap()
        return runCatching { parseBytes(file.readBytes()) }.getOrDefault(emptyMap())
    }

    fun readStream(input: InputStream): Map<String, String> = runCatching {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > MAX_SFO_BYTES) return@runCatching emptyMap()
            baos.write(buffer, 0, read)
        }
        parseBytes(baos.toByteArray())
    }.getOrDefault(emptyMap())

    fun parseBytes(bytes: ByteArray): Map<String, String> {
        val totalSize = bytes.size.toLong()
        if (totalSize < 20L || totalSize > MAX_SFO_BYTES.toLong()) return emptyMap()
        if (readU32LE(bytes, 0) != MAGIC_LE) return emptyMap()

        val keyTable = readU32LE(bytes, 8)
        val dataTable = readU32LE(bytes, 12)
        val count = readU32LE(bytes, 16)
        if (keyTable !in 0L..totalSize || dataTable !in 0L..totalSize || count !in 0L..MAX_ENTRY_COUNT) {
            return emptyMap()
        }

        return buildMap {
            for (i in 0 until count.toInt()) {
                val entry = 20 + i * 16
                if (entry.toLong() + 16L > totalSize) break

                val keyAt = keyTable + readU16LE(bytes, entry).toLong()
                val fmt = readU16LE(bytes, entry + 2)
                val len = readU32LE(bytes, entry + 4)
                val dataOffset = readU32LE(bytes, entry + 12)
                val dataAt = dataTable + dataOffset

                if (fmt != FMT_UTF8_STRING && fmt != FMT_UTF8_SPECIAL) continue
                if (keyAt !in 0L until totalSize) continue
                if (dataAt < dataTable || dataAt > totalSize || len > totalSize - dataAt) continue

                val keyStart = keyAt.toInt()
                var keyEnd = keyStart
                while (keyEnd < bytes.size && bytes[keyEnd].toInt() != 0) keyEnd++
                val key = String(bytes, keyStart, keyEnd - keyStart, Charsets.UTF_8)

                val valueStart = dataAt.toInt()
                val maxEnd = (dataAt + len).toInt()
                val valueEnd = if (fmt == FMT_UTF8_STRING) {
                    var end = valueStart
                    while (end < maxEnd && bytes[end].toInt() != 0) end++
                    end
                } else {
                    var end = maxEnd
                    while (end > valueStart && bytes[end - 1].toInt() == 0) end--
                    end
                }
                if (key.isNotEmpty()) {
                    put(key, String(bytes, valueStart, valueEnd - valueStart, Charsets.UTF_8))
                }
            }
        }
    }

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
