package com.jotasoft.edensavesync.data.catalog

import android.content.Context
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.data.storage.ArmsX1SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX2SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

object GameTitleCatalog {

    const val CATALOG_BASE_URL =
        "https://raw.githubusercontent.com/jhuerta27/EdenSaveSync/main/app/src/main/assets/catalogs"
    private const val CATALOG_CACHE_DIR = "catalog_cache"

    private val titlesByConsole = ConcurrentHashMap<ConsolePlatform, Map<String, String>>()
    private val remoteFetchedThisSession = ConcurrentHashMap.newKeySet<ConsolePlatform>()

    fun catalogAssetPath(console: ConsolePlatform): String =
        "catalogs/${console.storageKey}.json"

    fun catalogRemoteUrl(console: ConsolePlatform): String =
        "$CATALOG_BASE_URL/${console.storageKey}.json"

    fun clearCache() {
        titlesByConsole.clear()
        remoteFetchedThisSession.clear()
    }

    fun init(
        context: Context? = null,
        cachedJson: String? = null,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ) {
        val bundled = context?.let { loadFromAssets(it, console) }.orEmpty()
        val cached = cachedJson?.takeIf { it.isNotBlank() }?.let(::parseCatalogJson).orEmpty()
        val merged = when {
            bundled.isNotEmpty() && cached.isNotEmpty() -> bundled + cached
            cached.isNotEmpty() -> cached
            else -> bundled
        }
        if (merged.isNotEmpty()) {
            titlesByConsole[console] = merged
        }
    }

    suspend fun ensureLoaded(
        context: Context,
        prefs: AppPreferences,
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet()
    ) = coroutineScope {
        val targets = consoles.ifEmpty { ConsolePlatform.entries.toSet() }
        targets.map { console ->
            async {
                if (titlesByConsole[console].isNullOrEmpty()) {
                    val cachedFromFile = readCachedCatalogFromDir(context.filesDir, console)
                    val legacyCached = if (cachedFromFile == null) {
                        prefs.getCachedCatalogJson(console)?.takeIf { it.isNotBlank() }?.also { legacy ->
                            writeCachedCatalogToDir(context.filesDir, console, legacy)
                            prefs.setCachedCatalogJson(console, null)
                        }
                    } else {
                        null
                    }
                    init(
                        context = context,
                        cachedJson = cachedFromFile ?: legacyCached,
                        console = console
                    )
                }
                if (remoteFetchedThisSession.add(console)) {
                    runCatching {
                        val bundledCount = titlesByConsole[console]?.size ?: 0
                        fetchRemoteCatalog(console = console)?.let { (parsed, rawJson) ->
                            // Guardar la caché remota en archivos bajo filesDir en lugar de SharedPreferences
                            // para evitar inflar el XML principal con catálogos grandes como ps1/ps2/ps3.json.
                            val isLargeBundledCatalog = console == ConsolePlatform.PS1 ||
                                console == ConsolePlatform.PS2 ||
                                console == ConsolePlatform.PS3
                            if (!isLargeBundledCatalog || parsed.size > bundledCount) {
                                writeCachedCatalogToDir(context.filesDir, console, rawJson)
                                prefs.setCachedCatalogJson(console, null)
                            }
                        }
                    }
                }
            }
        }.awaitAll()
    }

    internal fun catalogCacheFile(baseDir: File, console: ConsolePlatform): File =
        File(File(baseDir, CATALOG_CACHE_DIR), "${console.storageKey}.json")

    internal fun readCachedCatalogFromDir(baseDir: File, console: ConsolePlatform): String? =
        runCatching {
            val file = catalogCacheFile(baseDir, console)
            if (file.isFile) file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() } else null
        }.getOrNull()

    internal fun writeCachedCatalogToDir(baseDir: File, console: ConsolePlatform, rawJson: String) {
        runCatching {
            val target = catalogCacheFile(baseDir, console)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(rawJson, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(rawJson, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun loadFromAssets(
        context: Context,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): Map<String, String>? = runCatching {
        context.assets
            .open(catalogAssetPath(console))
            .bufferedReader()
            .use(BufferedReader::readText)
            .let(::parseCatalogJson)
    }.getOrNull()

    fun parseCatalogJson(json: String): Map<String, String>? = runCatching {
        val obj = JSONObject(json)
        buildMap {
            obj.keys().forEach { key ->
                val trimmedKey = key.trim()
                if (trimmedKey.startsWith("_")) return@forEach
                val name = obj.optString(key, "")
                if (name.isNotBlank()) {
                    put(trimmedKey.uppercase(), name.trim())
                }
            }
        }
    }.getOrNull()

    suspend fun fetchRemoteCatalog(
        console: ConsolePlatform = ConsolePlatform.SWITCH,
        url: String = catalogRemoteUrl(console)
    ): Pair<Map<String, String>, String>? =
        withContext(Dispatchers.IO) {
            val separator = if (url.contains("?")) "&" else "?"
            downloadAndParse("${url}${separator}t=${System.currentTimeMillis()}", console)
        }

    private fun downloadAndParse(
        urlString: String,
        console: ConsolePlatform
    ): Pair<Map<String, String>, String>? = runCatching {
        var currentUrl = urlString
        for (redirect in 0 until 5) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
                instanceFollowRedirects = true
            }
            val code = connection.responseCode
            if (code in 300..399) {
                currentUrl = connection.getHeaderField("Location") ?: break
                continue
            }
            if (code == HttpURLConnection.HTTP_OK) {
                val content = connection.inputStream.bufferedReader().use(BufferedReader::readText)
                val parsed = parseCatalogJson(content)
                return if (!parsed.isNullOrEmpty()) {
                    val existing = titlesByConsole[console].orEmpty()
                    titlesByConsole[console] = existing + parsed
                    parsed to content
                } else {
                    null
                }
            }
            break
        }
        null
    }.getOrNull()

    fun resolveTitle(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): String? {
        val normalized = titleId.uppercase()
        val catalog = titlesByConsole[console] ?: return null
        catalog[normalized]?.let { return it }
        if (console == ConsolePlatform.PS1) {
            val catalogKey = ArmsX1SaveLayout.extractCatalogSerial(normalized)
            val baseTitle = catalog[catalogKey] ?: return null
            return when (ArmsX1SaveLayout.categoryOf(normalized)) {
                ArmsX1SaveLayout.SaveCategory.MEMCARD -> "$baseTitle (Memory Card)"
                ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> "$baseTitle (Save States)"
                null -> baseTitle
            }
        }
        if (console == ConsolePlatform.PS2) {
            val catalogKey = ArmsX2SaveLayout.extractCatalogSerial(normalized)
            val baseTitle = catalog[catalogKey] ?: return null
            return when (ArmsX2SaveLayout.categoryOf(normalized)) {
                ArmsX2SaveLayout.SaveCategory.MEMCARD -> "$baseTitle (Memory Card)"
                ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> "$baseTitle (Save States)"
                null -> baseTitle
            }
        }
        if (console == ConsolePlatform.PS3) {
            val catalogKey = ArmsX3SaveLayout.extractCatalogSerial(normalized)
            val baseTitle = catalog[catalogKey] ?: return null
            return when (ArmsX3SaveLayout.categoryOf(normalized)) {
                ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> baseTitle
                ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> "$baseTitle (Save States)"
                null -> baseTitle
            }
        }
        return null
    }

    fun resolveName(
        titleId: String,
        customNames: Map<String, String>,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): String {
        val normalized = titleId.uppercase()
        val key = AppPreferences.recordKey(console, normalized)
        return customNames[key]?.takeIf { it.isNotBlank() }
            ?: resolveTitle(normalized, console)
            ?: when (console) {
                ConsolePlatform.SWITCH -> "Switch Game ($normalized)"
                ConsolePlatform.SWITCH_2 -> "Switch 2 Game ($normalized)"
                ConsolePlatform.PS1 -> {
                    val innerKey = ArmsX1SaveLayout.extractInnerKey(normalized)
                    when (ArmsX1SaveLayout.categoryOf(normalized)) {
                        ArmsX1SaveLayout.SaveCategory.MEMCARD -> "PS1 Memory Card ($innerKey)"
                        ArmsX1SaveLayout.SaveCategory.SAVE_STATE -> "PS1 Save States ($innerKey)"
                        null -> "PS1 Save ($normalized)"
                    }
                }
                ConsolePlatform.PS2 -> {
                    val innerKey = ArmsX2SaveLayout.extractInnerKey(normalized)
                    when (ArmsX2SaveLayout.categoryOf(normalized)) {
                        ArmsX2SaveLayout.SaveCategory.MEMCARD -> "PS2 Memory Card ($innerKey)"
                        ArmsX2SaveLayout.SaveCategory.SAVE_STATE -> "PS2 Save States ($innerKey)"
                        null -> "PS2 Save ($normalized)"
                    }
                }
                ConsolePlatform.PS3 -> {
                    val innerKey = ArmsX3SaveLayout.extractInnerKey(normalized)
                    when (ArmsX3SaveLayout.categoryOf(normalized)) {
                        ArmsX3SaveLayout.SaveCategory.SAVE_DATA -> "PS3 Game ($innerKey)"
                        ArmsX3SaveLayout.SaveCategory.SAVE_STATE -> "PS3 Save States ($innerKey)"
                        null -> "PS3 Save ($normalized)"
                    }
                }
            }
    }
}
