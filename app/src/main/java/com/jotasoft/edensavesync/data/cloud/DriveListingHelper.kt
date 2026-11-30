package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.data.mapper.DriveFileMapper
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

    fun parseFolderSearchResponse(responseCode: Int, responseBody: String): String? {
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
        return if (files.length() > 0) {
            files.getJSONObject(0).getString("id")
        } else {
            null
        }
    }

    fun parseListingPage(responseBody: String): DrivePageResult<RemoteSaveGame> {
        val json = JSONObject(responseBody)
        val files = json.optJSONArray("files") ?: JSONArray()
        val items = buildList {
            for (i in 0 until files.length()) {
                val candidate = DriveFileMapper.fromJson(files.getJSONObject(i)) ?: continue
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

        candidates
            .groupBy { it.titleId.uppercase() }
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
