package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.catalog.SwitchTitleCatalog
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class SwitchTitleCatalogTest {

    @Before
    fun setUp() {
        SwitchTitleCatalog.clearCache()
    }

    private fun resolveCatalogAssetFile(console: ConsolePlatform): File {
        val relative = SwitchTitleCatalog.catalogAssetPath(console)
        return File("src/main/assets/$relative").takeIf { it.exists() }
            ?: File("app/src/main/assets/$relative")
    }

    @Test
    fun perConsoleCatalogJsonFiles_existAreValidAndContainExpectedTitles() {
        ConsolePlatform.entries.forEach { console ->
            val file = resolveCatalogAssetFile(console)
            assertTrue("Missing catalog asset for $console at ${file.path}", file.exists())
            val parsed = SwitchTitleCatalog.parseCatalogJson(file.readText())
            assertNotNull("Invalid JSON for $console", parsed)
            assertTrue("Catalog for $console should not be empty", parsed!!.isNotEmpty())
        }

        val switchParsed = SwitchTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.SWITCH).readText()
        )
        assertEquals(
            "The Legend of Zelda: Tears of the Kingdom",
            switchParsed?.get("0100F2C0115B6000")
        )

        val switch2Parsed = SwitchTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.SWITCH_2).readText()
        )
        assertEquals("Mario Kart World", switch2Parsed?.get("0400C3F00006E000"))
        assertEquals("Donkey Kong Bananza", switch2Parsed?.get("040074A01BF12000"))

        val ps2Parsed = SwitchTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.PS2).readText()
        )
        assertTrue("PS2 catalog should contain >10,000 official PCSX2 titles", (ps2Parsed?.size ?: 0) > 10_000)
        assertEquals("Kingdom Hearts", ps2Parsed?.get("SCES-50971"))
        assertEquals("God of War", ps2Parsed?.get("SCUS-97399"))
        assertEquals("Final Fantasy X", ps2Parsed?.get("SLUS-20312"))
        assertEquals("Jak X - Combat Racing", ps2Parsed?.get("SCUS-97429"))
        assertEquals("Black", ps2Parsed?.get("SLUS-21376"))
        assertEquals("Star Wars - Battlefront II", ps2Parsed?.get("SLUS-21240"))
    }

    @Test
    fun catalogPathsAndUrls_followPerConsoleConvention() {
        assertEquals("catalogs/switch.json", SwitchTitleCatalog.catalogAssetPath(ConsolePlatform.SWITCH))
        assertEquals("catalogs/switch_2.json", SwitchTitleCatalog.catalogAssetPath(ConsolePlatform.SWITCH_2))
        assertEquals("catalogs/ps2.json", SwitchTitleCatalog.catalogAssetPath(ConsolePlatform.PS2))
        assertTrue(
            SwitchTitleCatalog.catalogRemoteUrl(ConsolePlatform.SWITCH).endsWith("/assets/catalogs/switch.json")
        )
        assertTrue(
            SwitchTitleCatalog.catalogRemoteUrl(ConsolePlatform.SWITCH_2).endsWith("/assets/catalogs/switch_2.json")
        )
        assertTrue(
            SwitchTitleCatalog.catalogRemoteUrl(ConsolePlatform.PS2).endsWith("/assets/catalogs/ps2.json")
        )
    }

    @Test
    fun resolveName_returnsCatalogNameOrCustomOverride() {
        SwitchTitleCatalog.init(
            context = null,
            cachedJson = """{"0100F2C0115B6000": "The Legend of Zelda: Tears of the Kingdom"}""",
            console = ConsolePlatform.SWITCH
        )
        val totk = SwitchTitleCatalog.resolveName("0100f2c0115b6000", emptyMap(), ConsolePlatform.SWITCH)
        assertEquals("The Legend of Zelda: Tears of the Kingdom", totk)

        val custom = SwitchTitleCatalog.resolveName(
            "0100F2C0115B6000",
            mapOf("0100F2C0115B6000" to "Zelda TOTK (Partida 100%)"),
            ConsolePlatform.SWITCH
        )
        assertEquals("Zelda TOTK (Partida 100%)", custom)

        val directTitle = SwitchTitleCatalog.resolveTitle("0100f2c0115b6000", ConsolePlatform.SWITCH)
        assertEquals("The Legend of Zelda: Tears of the Kingdom", directTitle)
        assertNull(SwitchTitleCatalog.resolveTitle("0100999999999999", ConsolePlatform.SWITCH))
    }

    @Test
    fun catalogsAreIsolatedPerConsole() {
        SwitchTitleCatalog.init(
            context = null,
            cachedJson = """{"0100F2C0115B6000": "The Legend of Zelda: Tears of the Kingdom"}""",
            console = ConsolePlatform.SWITCH
        )
        SwitchTitleCatalog.init(
            context = null,
            cachedJson = """{"0400C3F00006E000": "Mario Kart World"}""",
            console = ConsolePlatform.SWITCH_2
        )

        assertEquals("Mario Kart World", SwitchTitleCatalog.resolveTitle("0400C3F00006E000", ConsolePlatform.SWITCH_2))
        assertNull(SwitchTitleCatalog.resolveTitle("0400C3F00006E000", ConsolePlatform.SWITCH))
        assertNull(SwitchTitleCatalog.resolveTitle("0100F2C0115B6000", ConsolePlatform.SWITCH_2))
        assertEquals(
            "Switch 2 Game (0400999999999999)",
            SwitchTitleCatalog.resolveName("0400999999999999", emptyMap(), ConsolePlatform.SWITCH_2)
        )
    }

    @Test
    fun resolveName_returnsFallbackForUnknownTitle() {
        val unknown = SwitchTitleCatalog.resolveName("0100999999999999", emptyMap())
        assertEquals("Switch Game (0100999999999999)", unknown)
    }

    @Test
    fun parseCatalogJson_parsesValidJsonAndIgnoresUnderscoreKeys() {
        val json = """
            {
                "_comment": "ignored",
                "0100123456789ABC": "New Remote Game",
                "0100ABCDEF123456": "Another Remote Game"
            }
        """.trimIndent()
        val parsed = SwitchTitleCatalog.parseCatalogJson(json)
        assertNotNull(parsed)
        assertEquals(2, parsed?.size)
        assertNull(parsed?.get("_COMMENT"))
        assertEquals("New Remote Game", parsed?.get("0100123456789ABC"))
        assertEquals("Another Remote Game", parsed?.get("0100ABCDEF123456"))
    }

    @Test
    fun parseCatalogJson_handlesInvalidJsonGracefully() {
        assertNull(SwitchTitleCatalog.parseCatalogJson("not a json"))
    }

    @Test
    fun init_updatesCacheAndPreservesPrecedence() {
        SwitchTitleCatalog.init(
            context = null,
            cachedJson = """
                {
                    "0100999988887777": "Cached Remote Game",
                    "0100F2C0115B6000": "Remote Updated Zelda Name"
                }
            """.trimIndent()
        )

        val remoteZelda = SwitchTitleCatalog.resolveName("0100f2c0115b6000", emptyMap())
        assertEquals("Remote Updated Zelda Name", remoteZelda)

        val cachedGame = SwitchTitleCatalog.resolveName("0100999988887777", emptyMap())
        assertEquals("Cached Remote Game", cachedGame)

        val customOverride = SwitchTitleCatalog.resolveName(
            "0100999988887777",
            mapOf("0100999988887777" to "User Custom Override")
        )
        assertEquals("User Custom Override", customOverride)
    }

    @Test
    fun resolveName_ps2ResolvesCatalogSaveStatesMemcardsAndFallbacks() {
        SwitchTitleCatalog.init(
            context = null,
            cachedJson = """{"SCUS-97399": "God of War", "SLUS-20312": "Final Fantasy X"}""",
            console = ConsolePlatform.PS2
        )

        assertEquals(
            "God of War (Save States)",
            SwitchTitleCatalog.resolveName("SSTATE_SCUS-97399", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Final Fantasy X (Memory Card)",
            SwitchTitleCatalog.resolveName("MEMCARD_SLUS-20312", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Final Fantasy X (Memory Card)",
            SwitchTitleCatalog.resolveName("MEMCARD_SLUS-20312_DIR", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "PS2 Memory Card (MCD001)",
            SwitchTitleCatalog.resolveName("MEMCARD_MCD001", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "PS2 Save States (SLUS-99999)",
            SwitchTitleCatalog.resolveName("SSTATE_SLUS-99999", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Mi Tarjeta Principal",
            SwitchTitleCatalog.resolveName(
                "MEMCARD_MCD001",
                mapOf("ps2:MEMCARD_MCD001" to "Mi Tarjeta Principal"),
                ConsolePlatform.PS2
            )
        )
    }
}
