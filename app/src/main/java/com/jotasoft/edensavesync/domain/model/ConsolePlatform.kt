package com.jotasoft.edensavesync.domain.model

enum class ConsolePlatform(
    val driveFolderName: String,
    val storageKey: String
) {
    PS1(
        driveFolderName = "PS1",
        storageKey = "ps1"
    ),
    PS2(
        driveFolderName = "PS2",
        storageKey = "ps2"
    ),
    PS3(
        driveFolderName = "PS3",
        storageKey = "ps3"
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
