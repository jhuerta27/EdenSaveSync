package com.jotasoft.edensavesync.domain.model

enum class LocalSaveSource(val console: ConsolePlatform) {
    EDEN(ConsolePlatform.SWITCH),
    PEANUTS_NATIVE(ConsolePlatform.SWITCH),
    BANANA_NATIVE(ConsolePlatform.SWITCH_2),
    ASTERWAKE(ConsolePlatform.SWITCH_2),
    ARMSX1(ConsolePlatform.PS1),
    ARMSX2(ConsolePlatform.PS2),
    ARMSX3(ConsolePlatform.PS3);

    companion object {
        fun forConsole(console: ConsolePlatform): List<LocalSaveSource> =
            entries.filter { it.console == console }
    }
}
