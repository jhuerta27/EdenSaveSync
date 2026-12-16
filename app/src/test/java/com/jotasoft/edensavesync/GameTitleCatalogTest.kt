package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameTitleCatalogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        GameTitleCatalog.clearCache()
    }

    private fun resolveCatalogAssetFile(console: ConsolePlatform): File {
        val relative = GameTitleCatalog.catalogAssetPath(console)
        return File("src/main/assets/$relative").takeIf { it.exists() }
            ?: File("app/src/main/assets/$relative")
    }

    @Test
    fun perConsoleCatalogJsonFiles_existAreValidAndContainExpectedTitles() {
        ConsolePlatform.entries.forEach { console ->
            val file = resolveCatalogAssetFile(console)
            assertTrue("Missing catalog asset for $console at ${file.path}", file.exists())
            val parsed = GameTitleCatalog.parseCatalogJson(file.readText())
            assertNotNull("Invalid JSON for $console", parsed)
            assertTrue("Catalog for $console should not be empty", parsed!!.isNotEmpty())
        }

        val switchParsed = GameTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.SWITCH).readText()
        )
        assertEquals(
            "The Legend of Zelda: Tears of the Kingdom",
            switchParsed?.get("0100F2C0115B6000")
        )

        val switch2Parsed = GameTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.SWITCH_2).readText()
        )
        assertEquals("Mario Kart World", switch2Parsed?.get("0400C3F00006E000"))
        assertEquals("Donkey Kong Bananza", switch2Parsed?.get("040074A01BF12000"))

        val ps1Parsed = GameTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.PS1).readText()
        )
        assertTrue("PS1 catalog should contain >10,000 official titles", (ps1Parsed?.size ?: 0) > 10_000)
        assertEquals("Metal Gear Solid", ps1Parsed?.get("SLUS-00594"))
        assertEquals("Final Fantasy VII", ps1Parsed?.get("SCUS-94163"))
        assertEquals("Crash Bandicoot", ps1Parsed?.get("SCUS-94900"))
        assertEquals("Castlevania - Symphony of the Night", ps1Parsed?.get("SLUS-00067"))
        assertEquals("Silent Hill", ps1Parsed?.get("SLUS-00707"))

        val ps2Parsed = GameTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.PS2).readText()
        )
        assertTrue("PS2 catalog should contain >10,000 official PCSX2 titles", (ps2Parsed?.size ?: 0) > 10_000)
        assertEquals("Kingdom Hearts", ps2Parsed?.get("SCES-50971"))
        assertEquals("God of War", ps2Parsed?.get("SCUS-97399"))
        assertEquals("Final Fantasy X", ps2Parsed?.get("SLUS-20312"))
        assertEquals("Jak X - Combat Racing", ps2Parsed?.get("SCUS-97429"))
        assertEquals("Black", ps2Parsed?.get("SLUS-21376"))
        assertEquals("Star Wars - Battlefront II", ps2Parsed?.get("SLUS-21240"))

        val ps3Parsed = GameTitleCatalog.parseCatalogJson(
            resolveCatalogAssetFile(ConsolePlatform.PS3).readText()
        )
        assertTrue("PS3 catalog should contain >5,000 official titles", (ps3Parsed?.size ?: 0) > 5_000)
        assertEquals("Portal 2", ps3Parsed?.get("BLUS30732"))
        assertEquals("Demon's Souls", ps3Parsed?.get("BLUS30443"))
        assertEquals("Dark Souls", ps3Parsed?.get("BLUS30782"))
        assertEquals("God of War III", ps3Parsed?.get("BCUS98111"))
        assertEquals("Final Fantasy XIII", ps3Parsed?.get("MRTC00003"))
        assertEquals("Star Ocean: The Last Hope - International", ps3Parsed?.get("MRTC00001"))
        assertEquals("Sengoku Basara: Samurai Heroes", ps3Parsed?.get("MRTC00005"))
        assertEquals("Cabela's Dangerous Hunts 2011", ps3Parsed?.get("MRTC00016"))
    }

    @Test
    fun catalogPathsAndUrls_followPerConsoleConvention() {
        assertEquals("catalogs/switch.json", GameTitleCatalog.catalogAssetPath(ConsolePlatform.SWITCH))
        assertEquals("catalogs/switch_2.json", GameTitleCatalog.catalogAssetPath(ConsolePlatform.SWITCH_2))
        assertEquals("catalogs/ps1.json", GameTitleCatalog.catalogAssetPath(ConsolePlatform.PS1))
        assertEquals("catalogs/ps2.json", GameTitleCatalog.catalogAssetPath(ConsolePlatform.PS2))
        assertEquals("catalogs/ps3.json", GameTitleCatalog.catalogAssetPath(ConsolePlatform.PS3))
        assertTrue(
            GameTitleCatalog.catalogRemoteUrl(ConsolePlatform.SWITCH).endsWith("/assets/catalogs/switch.json")
        )
        assertTrue(
            GameTitleCatalog.catalogRemoteUrl(ConsolePlatform.SWITCH_2).endsWith("/assets/catalogs/switch_2.json")
        )
        assertTrue(
            GameTitleCatalog.catalogRemoteUrl(ConsolePlatform.PS1).endsWith("/assets/catalogs/ps1.json")
        )
        assertTrue(
            GameTitleCatalog.catalogRemoteUrl(ConsolePlatform.PS2).endsWith("/assets/catalogs/ps2.json")
        )
        assertTrue(
            GameTitleCatalog.catalogRemoteUrl(ConsolePlatform.PS3).endsWith("/assets/catalogs/ps3.json")
        )
    }

    @Test
    fun resolveName_returnsCatalogNameOrCustomOverride() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"0100F2C0115B6000": "The Legend of Zelda: Tears of the Kingdom"}""",
            console = ConsolePlatform.SWITCH
        )
        val totk = GameTitleCatalog.resolveName("0100f2c0115b6000", emptyMap(), ConsolePlatform.SWITCH)
        assertEquals("The Legend of Zelda: Tears of the Kingdom", totk)

        val custom = GameTitleCatalog.resolveName(
            "0100F2C0115B6000",
            mapOf("0100F2C0115B6000" to "Zelda TOTK (Partida 100%)"),
            ConsolePlatform.SWITCH
        )
        assertEquals("Zelda TOTK (Partida 100%)", custom)

        val directTitle = GameTitleCatalog.resolveTitle("0100f2c0115b6000", ConsolePlatform.SWITCH)
        assertEquals("The Legend of Zelda: Tears of the Kingdom", directTitle)
        assertNull(GameTitleCatalog.resolveTitle("0100999999999999", ConsolePlatform.SWITCH))
    }

    @Test
    fun catalogsAreIsolatedPerConsole() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"0100F2C0115B6000": "The Legend of Zelda: Tears of the Kingdom"}""",
            console = ConsolePlatform.SWITCH
        )
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"0400C3F00006E000": "Mario Kart World"}""",
            console = ConsolePlatform.SWITCH_2
        )

        assertEquals("Mario Kart World", GameTitleCatalog.resolveTitle("0400C3F00006E000", ConsolePlatform.SWITCH_2))
        assertNull(GameTitleCatalog.resolveTitle("0400C3F00006E000", ConsolePlatform.SWITCH))
        assertNull(GameTitleCatalog.resolveTitle("0100F2C0115B6000", ConsolePlatform.SWITCH_2))
        assertEquals(
            "Switch 2 Game (0400999999999999)",
            GameTitleCatalog.resolveName("0400999999999999", emptyMap(), ConsolePlatform.SWITCH_2)
        )
    }

    @Test
    fun resolveName_returnsFallbackForUnknownTitle() {
        val unknown = GameTitleCatalog.resolveName("0100999999999999", emptyMap())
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
        val parsed = GameTitleCatalog.parseCatalogJson(json)
        assertNotNull(parsed)
        assertEquals(2, parsed?.size)
        assertNull(parsed?.get("_COMMENT"))
        assertEquals("New Remote Game", parsed?.get("0100123456789ABC"))
        assertEquals("Another Remote Game", parsed?.get("0100ABCDEF123456"))
    }

    @Test
    fun parseCatalogJson_handlesInvalidJsonGracefully() {
        assertNull(GameTitleCatalog.parseCatalogJson("not a json"))
    }

    @Test
    fun init_updatesCacheAndPreservesPrecedence() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """
                {
                    "0100999988887777": "Cached Remote Game",
                    "0100F2C0115B6000": "Remote Updated Zelda Name"
                }
            """.trimIndent()
        )

        val remoteZelda = GameTitleCatalog.resolveName("0100f2c0115b6000", emptyMap())
        assertEquals("Remote Updated Zelda Name", remoteZelda)

        val cachedGame = GameTitleCatalog.resolveName("0100999988887777", emptyMap())
        assertEquals("Cached Remote Game", cachedGame)

        val customOverride = GameTitleCatalog.resolveName(
            "0100999988887777",
            mapOf("0100999988887777" to "User Custom Override")
        )
        assertEquals("User Custom Override", customOverride)
    }

    @Test
    fun resolveName_ps1ResolvesCatalogSaveStatesMemcardsAndFallbacks() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"SLUS-00594": "Metal Gear Solid", "SCUS-94163": "Final Fantasy VII"}""",
            console = ConsolePlatform.PS1
        )

        assertEquals(
            "Metal Gear Solid (Save States)",
            GameTitleCatalog.resolveName("SSTATE_SLUS-00594", emptyMap(), ConsolePlatform.PS1)
        )
        assertEquals(
            "Final Fantasy VII (Memory Card)",
            GameTitleCatalog.resolveName("MEMCARD_SCUS-94163", emptyMap(), ConsolePlatform.PS1)
        )
        assertEquals(
            "PS1 Memory Card (CARD1)",
            GameTitleCatalog.resolveName("MEMCARD_PSXLAB_CARD1", emptyMap(), ConsolePlatform.PS1)
        )
        assertEquals(
            "PS1 Save States (1234567890ABCDEF)",
            GameTitleCatalog.resolveName("SSTATE_PSXLAB_1234567890ABCDEF", emptyMap(), ConsolePlatform.PS1)
        )
        assertEquals(
            "Mi Tarjeta PS1",
            GameTitleCatalog.resolveName(
                "MEMCARD_PSXLAB_CARD1",
                mapOf("ps1:MEMCARD_PSXLAB_CARD1" to "Mi Tarjeta PS1"),
                ConsolePlatform.PS1
            )
        )
    }

    @Test
    fun resolveName_ps3ResolvesCatalogSaveDataSaveStatesAndFallbacks() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"BLUS30732": "Portal 2", "BCUS98111": "God of War III"}""",
            console = ConsolePlatform.PS3
        )

        assertEquals(
            "Portal 2",
            GameTitleCatalog.resolveName("SAVEDATA_BLUS30732", emptyMap(), ConsolePlatform.PS3)
        )
        assertEquals(
            "God of War III (Save States)",
            GameTitleCatalog.resolveName("SSTATE_BCUS98111", emptyMap(), ConsolePlatform.PS3)
        )
        assertEquals(
            "PS3 Game (BLUS99999)",
            GameTitleCatalog.resolveName("SAVEDATA_BLUS99999", emptyMap(), ConsolePlatform.PS3)
        )
        assertEquals(
            "PS3 Save States (BLUS99999)",
            GameTitleCatalog.resolveName("SSTATE_BLUS99999", emptyMap(), ConsolePlatform.PS3)
        )
        assertEquals(
            "Mi Portal 2",
            GameTitleCatalog.resolveName(
                "SAVEDATA_BLUS30732",
                mapOf("ps3:SAVEDATA_BLUS30732" to "Mi Portal 2"),
                ConsolePlatform.PS3
            )
        )
    }

    @Test
    fun resolveName_ps2ResolvesCatalogSaveStatesMemcardsAndFallbacks() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"SCUS-97399": "God of War", "SLUS-20312": "Final Fantasy X"}""",
            console = ConsolePlatform.PS2
        )

        assertEquals(
            "God of War (Save States)",
            GameTitleCatalog.resolveName("SSTATE_SCUS-97399", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Final Fantasy X (Memory Card)",
            GameTitleCatalog.resolveName("MEMCARD_SLUS-20312", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Final Fantasy X (Memory Card)",
            GameTitleCatalog.resolveName("MEMCARD_SLUS-20312_DIR", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "PS2 Memory Card (MCD001)",
            GameTitleCatalog.resolveName("MEMCARD_MCD001", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "PS2 Save States (SLUS-99999)",
            GameTitleCatalog.resolveName("SSTATE_SLUS-99999", emptyMap(), ConsolePlatform.PS2)
        )
        assertEquals(
            "Mi Tarjeta Principal",
            GameTitleCatalog.resolveName(
                "MEMCARD_MCD001",
                mapOf("ps2:MEMCARD_MCD001" to "Mi Tarjeta Principal"),
                ConsolePlatform.PS2
            )
        )
    }

    @Test
    fun catalogFileCache_roundTripsJsonPerConsole() {
        val baseDir = tempFolder.newFolder("catalog_files_dir")
        val raw = """{"SCUS-97399":"God of War"}"""

        assertNull(GameTitleCatalog.readCachedCatalogFromDir(baseDir, ConsolePlatform.PS2))
        GameTitleCatalog.writeCachedCatalogToDir(baseDir, ConsolePlatform.PS2, raw)

        assertEquals(raw, GameTitleCatalog.readCachedCatalogFromDir(baseDir, ConsolePlatform.PS2))
        assertNull(GameTitleCatalog.readCachedCatalogFromDir(baseDir, ConsolePlatform.SWITCH))
        assertTrue(GameTitleCatalog.catalogCacheFile(baseDir, ConsolePlatform.PS2).isFile)
    }

    @Test
    fun bundledPs2Catalog_containsNoResidualYamlQuotesOrComments() {
        val ps2CatalogFile = listOf(
            File("src/main/assets/catalogs/ps2.json"),
            File("app/src/main/assets/catalogs/ps2.json")
        ).first { it.isFile }

        val parsed = GameTitleCatalog.parseCatalogJson(ps2CatalogFile.readText(Charsets.UTF_8))
        assertNotNull(parsed)
        assertTrue(parsed!!.size > 12_000)

        for ((serial, title) in parsed) {
            assertFalse("Unexpected leading quote in $serial: $title", title.startsWith("\""))
            assertFalse("Unexpected YAML comment in $serial: $title", title.contains("\" #"))
        }
        assertEquals("Zero - Shisei no Koe", parsed["SCAJ-20139"])
        assertEquals("Champions - Return to Arms", parsed["SLES-53039"])
        assertEquals("Guilty Gear XX #Reload", parsed["SCAJ-20033"])
    }
}
