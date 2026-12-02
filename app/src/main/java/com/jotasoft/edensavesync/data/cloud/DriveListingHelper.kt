package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.data.mapper.DriveFileMapper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import org.json.JSONArray
import org.json.JSONObject

internal data class DrivePageResult<T>(
    val items: List<T>,
    val nextPageToken: String?
)

internal object DriveListingHelper {

    const val DEFAULT_MAX_PAGES = 50

    fun isRetryableHttpCode(responseCode: Int): Boolean =
        responseCode == 429 || responseCode in 500..599

    fun parseFolderSearchResponse(responseCode: Int, responseBody: String): String? =
        parseAllFolderSearchIds(responseCode, responseBody).firstOrNull()

    fun parseAllFolderSearchIds(responseCode: Int, responseBody: String): List<String> {
        if (responseCode == 401) {
            throw IllegalStateException(
                "El Access Token temporal ha caducado (401). Vincula Google Drive con Login OAuth (Client ID) para que se renueve solo para siempre."
            )
        }
        if (responseCode !in 200..299) {
            throw IllegalStateException(
                "Error buscando carpeta en Google Drive ($responseCode): $responseBody"
            )
        }
        val files = JSONObject(responseBody).optJSONArray("files") ?: JSONArray()
        return buildList {
            for (i in 0 until files.length()) {
                val id = files.optJSONObject(i)?.optString("id", "").orEmpty()
                if (id.isNotBlank()) add(id)
            }
        }
    }

    fun parseListingPage(
        responseBody: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): DrivePageResult<RemoteSaveGame> {
        val json = JSONObject(responseBody)
        val files = json.optJSONArray("files") ?: JSONArray()
        val items = buildList {
            for (i in 0 until files.length()) {
                val candidate = DriveFileMapper.fromJson(files.getJSONObject(i), console) ?: continue
                add(candidate)
            }
        }
        val nextPageToken = json.optString("nextPageToken", "").takeIf { it.isNotBlank() }
        return DrivePageResult(items = items, nextPageToken = nextPageToken)
    }

    suspend fun <T> collectPaginatedPages(
        maxPages: Int = DEFAULT_MAX_PAGES,
        fetchPage: suspend (pageToken: String?) -> DrivePageResult<T>
    ): List<T> {
        val collected = mutableListOf<T>()
        val seenTokens = mutableSetOf<String>()
        var nextToken: String? = null
        var pageCount = 0

        while (true) {
            if (pageCount >= maxPages) {
                throw IllegalStateException(
                    "Se superó el límite de páginas ($maxPages) al consultar Google Drive."
                )
            }
            val page = fetchPage(nextToken)
            collected.addAll(page.items)
            pageCount++

            val candidateToken = page.nextPageToken?.takeIf { it.isNotBlank() } ?: break
            if (!seenTokens.add(candidateToken)) {
                throw IllegalStateException("Token de paginación repetido al consultar Google Drive.")
            }
            nextToken = candidateToken
        }

        return collected
    }

    fun mergeUniqueByDriveFileId(
        primary: List<RemoteSaveGame>,
        secondary: List<RemoteSaveGame>
    ): List<RemoteSaveGame> {
        val seen = LinkedHashMap<String, RemoteSaveGame>()
        for (item in primary) {
            seen[item.driveFileId] = item
        }
        for (item in secondary) {
            seen.putIfAbsent(item.driveFileId, item)
        }
        return seen.values.toList()
    }

    fun selectLatestAndDuplicates(candidates: List<RemoteSaveGame>): RemoteSavesListing {
        if (candidates.isEmpty()) {
            return RemoteSavesListing(saves = emptyList(), staleDuplicateFileIds = emptyList())
        }

        val winnerComparator = compareBy<RemoteSaveGame>(
            { it.lastModifiedMs },
            { it.uploadedAtMs },
            { it.driveFileId }
        )

        val winners = mutableListOf<RemoteSaveGame>()
        val staleDuplicates = mutableListOf<RemoteSaveGame>()

        // Agrupar siempre por (consola, titleId) para no mezclar ni marcar como duplicados
        // archivos pertenecientes a consolas distintas.
        candidates
            .groupBy { it.console to it.titleId.uppercase() }
            .values
            .forEach { group ->
                val winner = group.maxWith(winnerComparator)
                winners.add(winner)
                group.filterTo(staleDuplicates) { it.driveFileId != winner.driveFileId }
            }

        val orderedStaleIds = staleDuplicates
            .sortedWith(compareBy<RemoteSaveGame>({ it.uploadedAtMs }, { it.lastModifiedMs }, { it.driveFileId }))
            .map { it.driveFileId }
            .filter { it.isNotBlank() }
            .distinct()

        return RemoteSavesListing(
            saves = winners.sortedByDescending { it.lastModifiedMs },
            staleDuplicateFileIds = orderedStaleIds
        )
    }
}
