package com.jotasoft.edensavesync.domain.model

enum class ConsolePlatform(
    val driveFolderName: String,
    val storageKey: String
) {
    PS2(
        driveFolderName = "PS2",
        storageKey = "ps2"
    ),
    SWITCH(
        driveFolderName = "Switch",
        storageKey = "switch"
    ),
    SWITCH_2(
        driveFolderName = "Switch 2",
        storageKey = "switch_2"
    );

    companion object {
        fun fromStorageKey(raw: String?): ConsolePlatform? =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
    }
}
