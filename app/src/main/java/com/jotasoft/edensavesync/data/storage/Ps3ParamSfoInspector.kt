package com.jotasoft.edensavesync.data.storage

import java.io.File
import java.io.InputStream

/**
 * Lector en modo **solo lectura** de archivos `PARAM.SFO` de PlayStation 3.
 * Permite extraer metadatos como `TITLE`, `TITLE_ID` y `SAVEDATA_DIRECTORY` sin modificar el archivo.
 */
internal object Ps3ParamSfoInspector {

    private const val MAGIC_LE = 0x46535000 // "\0PSF" little-endian
    private const val FMT_UTF8_STRING = 0x0204
    private const val MAX_SFO_BYTES = 1024 * 1024
    private const val MAX_ENTRY_COUNT = 4096

    fun readFile(file: File): Map<String, String> {
        if (!file.isFile || file.length() < 20L || file.length() > MAX_SFO_BYTES) return emptyMap()
        return runCatching { parseBytes(file.readBytes()) }.getOrDefault(emptyMap())
    }

    fun readStream(input: InputStream): Map<String, String> = runCatching {
        val bytes = input.readBytes()
        if (bytes.size > MAX_SFO_BYTES) emptyMap() else parseBytes(bytes)
    }.getOrDefault(emptyMap())

    fun parseBytes(bytes: ByteArray): Map<String, String> {
        if (bytes.size < 20) return emptyMap()
        if (readU32LE(bytes, 0) != MAGIC_LE) return emptyMap()

        val keyTable = readU32LE(bytes, 8)
        val dataTable = readU32LE(bytes, 12)
        val count = readU32LE(bytes, 16)
        if (keyTable !in 0..bytes.size || dataTable !in 0..bytes.size || count !in 0..MAX_ENTRY_COUNT) {
            return emptyMap()
        }

        return buildMap {
            for (i in 0 until count) {
                val entry = 20 + i * 16
                if (entry + 16 > bytes.size) break

                val keyAt = keyTable + readU16LE(bytes, entry)
                val fmt = readU16LE(bytes, entry + 2)
                val len = readU32LE(bytes, entry + 4)
                val dataAt = dataTable + readU32LE(bytes, entry + 12)

                if (fmt != FMT_UTF8_STRING) continue
                if (keyAt !in bytes.indices || len < 0) continue
                if (dataAt < 0 || dataAt + len > bytes.size) continue

                var keyEnd = keyAt
                while (keyEnd < bytes.size && bytes[keyEnd].toInt() != 0) keyEnd++
                val key = String(bytes, keyAt, keyEnd - keyAt, Charsets.UTF_8)

                var valueEnd = dataAt + len
                while (valueEnd > dataAt && bytes[valueEnd - 1].toInt() == 0) valueEnd--
                if (key.isNotEmpty()) {
                    put(key, String(bytes, dataAt, valueEnd - dataAt, Charsets.UTF_8))
                }
            }
        }
    }

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
