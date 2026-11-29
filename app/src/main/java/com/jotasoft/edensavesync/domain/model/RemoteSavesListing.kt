package com.jotasoft.edensavesync.domain.model

data class RemoteSavesListing(
    val saves: List<RemoteSaveGame>,
    val staleDuplicateFileIds: List<String> = emptyList()
)
