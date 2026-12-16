package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.data.repository.SaveReconciler
import com.jotasoft.edensavesync.data.storage.ArmsX1SaveLayout
import com.jotasoft.edensavesync.data.storage.Ps1MemcardInspector
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileClient
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileHelper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.SyncRecommendation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArmsX1StorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        GameTitleCatalog.clearCache()
    }

    @Test
    fun armsX1ShizukuPaths_matchPackageComNanodataArmsX() {
        assertEquals("PS1", ConsolePlatform.PS1.driveFolderName)
        assertEquals("ps1", ConsolePlatform.PS1.storageKey)
        assertTrue(ShizukuFileClient.supportsShizuku(LocalSaveSource.ARMSX1))
        assertEquals(
            "/storage/emulated/0/Android/data/com.nanodata.armsx/files",
            ShizukuFileClient.savesPathFor(LocalSaveSource.ARMSX1)
        )
        assertEquals(
            "shizuku://com.nanodata.armsx/files",
            ShizukuFileClient.shizukuUriFor(LocalSaveSource.ARMSX1)
        )
    }

    @Test
    fun saveLayout_parsesPsxLabAndClassicMemcardsAndStatesWithDriveIdInvariant() {
        // PSX Lab memcards (psxlab/cards/)
        assertEquals(
            "MEMCARD_PSXLAB_CARD1",
            ArmsX1SaveLayout.memcardTitleIdForEntry("card1.mcd", isDirectory = false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertEquals(
            "MEMCARD_PSXLAB_CARD2_MCR",
            ArmsX1SaveLayout.memcardTitleIdForEntry("card2.mcr", isDirectory = false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertEquals(
            "MEMCARD_PSXLAB_IMPORTED_GME",
            ArmsX1SaveLayout.memcardTitleIdForEntry("imported.gme", isDirectory = false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertNull(
            ArmsX1SaveLayout.memcardTitleIdForEntry(".game-abc.cards", isDirectory = false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertNull(
            ArmsX1SaveLayout.memcardTitleIdForEntry("card1.mcd.tmp", isDirectory = false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )

        // Classic memcards (memcards/)
        assertEquals(
            "MEMCARD_SLOT1",
            ArmsX1SaveLayout.memcardTitleIdForEntry("slot1.mcd", isDirectory = false, ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "MEMCARD_SLUS-00594",
            ArmsX1SaveLayout.memcardTitleIdForEntry("SLUS-00594.mcd", isDirectory = false, ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "MEMCARD_SLOT1_SRM",
            ArmsX1SaveLayout.memcardTitleIdForEntry("slot1.srm", isDirectory = false, ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "MEMCARD_FOLDERCARD_DIR",
            ArmsX1SaveLayout.memcardTitleIdForEntry("FolderCard.mcd", isDirectory = true, ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        // Guardia anti-colisión: un archivo llamado `psxlab_card1.mcd` en `memcards/` no colisiona con `psxlab/cards/`
        val guardedClassic = ArmsX1SaveLayout.memcardTitleIdForEntry(
            "psxlab_card1.mcd",
            isDirectory = false,
            ArmsX1SaveLayout.StorageBackend.CLASSIC
        )
        assertEquals("MEMCARD_CLASSIC_PSXLAB_CARD1", guardedClassic)
        assertEquals(ArmsX1SaveLayout.StorageBackend.CLASSIC, ArmsX1SaveLayout.backendOf(guardedClassic!!))

        // PSX Lab states (psxlab/states/)
        val hash64 = "a1b2c3d4e5f6071899887766554433221100ffeeddccbbaa9988776655443322"
        assertEquals(
            "SSTATE_PSXLAB_A1B2C3D4E5F60718",
            ArmsX1SaveLayout.saveStateTitleIdForFile("$hash64-0.psxlabstate", ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertEquals(
            "SSTATE_PSXLAB_A1B2C3D4E5F60718",
            ArmsX1SaveLayout.saveStateTitleIdForFile("$hash64-autosave.psxlabstate", ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertEquals(
            "SSTATE_PSXLAB_A1B2C3D4E5F60718",
            ArmsX1SaveLayout.saveStateTitleIdForFile("$hash64-0.psxlabstate.png", ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertTrue(ArmsX1SaveLayout.isPrimarySaveStateFile("$hash64-0.psxlabstate", ArmsX1SaveLayout.StorageBackend.PSXLAB))
        assertFalse(ArmsX1SaveLayout.isPrimarySaveStateFile("$hash64-0.psxlabstate.png", ArmsX1SaveLayout.StorageBackend.PSXLAB))
        assertNull(ArmsX1SaveLayout.saveStateTitleIdForFile("source-$hash64.id", ArmsX1SaveLayout.StorageBackend.PSXLAB))

        // Classic / SwanStation states (sstates/)
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00594-deadbeef-0.swanstate", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00707",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00707-0.swanstate", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_HOMEBREW_GAME",
            ArmsX1SaveLayout.saveStateTitleIdForFile("Homebrew Game-deadbeef-0.swanstate", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00594-deadbeef-0.swanstate.png", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00594-deadbeef-0.swanstate.game", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertTrue(ArmsX1SaveLayout.isPrimarySaveStateFile("SLUS-00594-0.swanstate", ArmsX1SaveLayout.StorageBackend.CLASSIC))
        assertFalse(ArmsX1SaveLayout.isPrimarySaveStateFile("SLUS-00594-0.swanstate.png", ArmsX1SaveLayout.StorageBackend.CLASSIC))
        assertEquals(
            "SSTATE_SCUS-94163",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SCUS-94163 (11223344).00.sav", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00707",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS_007.07.01.p1s", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )

        // Invariante: todo ID emitido es válido para Drive y conserva categoría + backend
        val psxLabCardId = ArmsX1SaveLayout.memcardTitleIdForEntry("A".repeat(90) + ".mcd", false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        assertNotNull(psxLabCardId)
        assertTrue(ArmsX1SaveLayout.isValidPs1DriveTitleId(psxLabCardId!!))
        assertEquals(ArmsX1SaveLayout.SaveCategory.MEMCARD, ArmsX1SaveLayout.categoryOf(psxLabCardId))
        assertEquals(ArmsX1SaveLayout.StorageBackend.PSXLAB, ArmsX1SaveLayout.backendOf(psxLabCardId))

        assertFalse(ArmsX1SaveLayout.isValidPs1DriveTitleId("SLUS-00594"))
        assertNull(ArmsX1SaveLayout.categoryOf("SLUS-00594"))
    }

    @Test
    fun ps1MemcardInspector_detectsEmptyCardActiveSavesDexDriveAndPsxLabStateHeader() {
        val emptyCardBytes = buildFormattedPs1MemcardBytes(emptyList())
        val emptyInspection = Ps1MemcardInspector.inspectBytes(emptyCardBytes)
        assertTrue(emptyInspection.isValidPs1Image)
        assertTrue(emptyInspection.isEmpty)
        assertTrue(emptyInspection.gameSerials.isEmpty())

        val populatedCardBytes = buildFormattedPs1MemcardBytes(
            listOf("BASLUS-00594MGS", "BASCUS-94163FF7-S01", "BESCES-01438SPYRO")
        )
        val populatedInspection = Ps1MemcardInspector.inspectBytes(populatedCardBytes)
        assertTrue(populatedInspection.isValidPs1Image)
        assertFalse(populatedInspection.isEmpty)
        assertEquals(listOf("SLUS-00594", "SCUS-94163", "SCES-01438"), populatedInspection.gameSerials)

        // DexDrive .gme wrapper (3904-byte header + 128 KiB raw memcard)
        val gmeBytes = ByteArray(3904 + Ps1MemcardInspector.RAW_MEMCARD_SIZE)
        "123-456-STD".toByteArray(Charsets.US_ASCII).copyInto(gmeBytes, 0)
        populatedCardBytes.copyInto(gmeBytes, 3904)
        val gmeInspection = Ps1MemcardInspector.inspectBytes(gmeBytes)
        assertTrue(gmeInspection.isValidPs1Image)
        assertFalse(gmeInspection.isEmpty)
        assertEquals(listOf("SLUS-00594", "SCUS-94163", "SCES-01438"), gmeInspection.gameSerials)

        // Truncated image must NOT be treated as empty
        val truncatedInspection = Ps1MemcardInspector.inspectBytes(emptyCardBytes.copyOf(4096))
        assertFalse(truncatedInspection.isValidPs1Image)
        assertFalse(truncatedInspection.isEmpty)

        // .psxlabstate v3 header inspection
        val stateFile = File(tempFolder.root, "sample.psxlabstate")
        stateFile.writeBytes(
            buildPsxLabStateBytes(
                version = 3,
                game = "/roms/Metal Gear Solid.chd",
                disc = "SLUS-00594",
                identity = "psx:SLUS-00594:${"f".repeat(64)}"
            )
        )
        assertEquals("SLUS-00594", Ps1MemcardInspector.inspectPsxLabStateFile(stateFile))

        // .psxlabstate without serial (psx:EXE:...) returns null cleanly
        val exeStateFile = File(tempFolder.root, "homebrew.psxlabstate")
        exeStateFile.writeBytes(
            buildPsxLabStateBytes(
                version = 3,
                game = "/roms/demo.exe",
                disc = "",
                identity = "psx:EXE:${"0".repeat(64)}"
            )
        )
        assertNull(Ps1MemcardInspector.inspectPsxLabStateFile(exeStateFile))
    }

    @Test
    fun scanExportAndImport_supportsBothPsxLabAndClassicLayoutsWithIdenticalHashes() {
        val srcFilesDir = tempFolder.newFolder("armsx1_src", "files")
        val psxLabCardsDir = File(srcFilesDir, "psxlab/cards").apply { mkdirs() }
        val psxLabStatesDir = File(srcFilesDir, "psxlab/states").apply { mkdirs() }
        val classicMemcardsDir = File(srcFilesDir, "memcards").apply { mkdirs() }
        val classicStatesDir = File(srcFilesDir, "sstates").apply { mkdirs() }

        // 1. PSX Lab card1 (con partidas) y card2 (vacía recién formateada)
        File(psxLabCardsDir, "card1.mcd").writeBytes(
            buildFormattedPs1MemcardBytes(listOf("BASLUS-00594MGS", "BASCUS-94163FF7"))
        )
        File(psxLabCardsDir, "card2.mcd").writeBytes(buildFormattedPs1MemcardBytes(emptyList()))
        File(psxLabCardsDir, ".game-ignored.cards").writeText("{}")

        // 2. PSX Lab save states + miniatura PNG + miniatura huérfana (que debe ignorarse) + source-*.id
        val mgsHash = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef"
        val orphanHash = "fedcba0987654321fedcba0987654321fedcba0987654321fedcba0987654321"
        val mgsStateBytes = buildPsxLabStateBytes(
            version = 3,
            game = "/roms/MGS.chd",
            disc = "",
            identity = "psx:SLUS-00594:${"a".repeat(64)}"
        )
        File(psxLabStatesDir, "$mgsHash-0.psxlabstate").writeBytes(mgsStateBytes)
        File(psxLabStatesDir, "$mgsHash-0.psxlabstate.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        File(psxLabStatesDir, "$mgsHash-autosave.psxlabstate").writeBytes(mgsStateBytes)
        File(psxLabStatesDir, "$orphanHash-0.psxlabstate.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        File(psxLabStatesDir, "source-$mgsHash.id").writeText("psx:SLUS-00594:${"a".repeat(64)}")

        // 3. Classic memcard & SwanStation states
        File(classicMemcardsDir, "slot1.mcd").writeBytes(
            buildFormattedPs1MemcardBytes(listOf("BASCUS-94900CRASH"))
        )
        File(classicStatesDir, "SLUS-00707-0.swanstate").writeText("silent-hill-state-0")
        File(classicStatesDir, "SLUS-00707-0.swanstate.png").writeBytes(byteArrayOf(1, 2, 3))
        File(classicStatesDir, "SLUS-00707-0.swanstate.game").writeText("/roms/SilentHill.chd")

        val scanned = ShizukuFileHelper.scanArmsX1Saves(srcFilesDir)
        assertEquals(5, scanned.size)
        assertTrue(scanned.all { it.source == LocalSaveSource.ARMSX1 && it.console == ConsolePlatform.PS1 })

        val psxCard1 = scanned.first { it.titleId == "MEMCARD_PSXLAB_CARD1" }
        val psxCard2 = scanned.first { it.titleId == "MEMCARD_PSXLAB_CARD2" }
        val psxMgsStates = scanned.first { it.titleId == "SSTATE_PSXLAB_1234567890ABCDEF" }
        val classicSlot1 = scanned.first { it.titleId == "MEMCARD_SLOT1" }
        val classicShStates = scanned.first { it.titleId == "SSTATE_SLUS-00707" }

        assertFalse(psxCard1.isEmptyContainer)
        assertEquals(listOf("SLUS-00594", "SCUS-94163"), psxCard1.containedTitleIds)
        assertTrue(psxCard2.isEmptyContainer)
        assertEquals(3, psxMgsStates.fileCount) // 2 states + 1 png preview
        assertEquals(listOf("SLUS-00594"), psxMgsStates.containedTitleIds)
        assertEquals(listOf("SCUS-94900"), classicSlot1.containedTitleIds)
        assertEquals(3, classicShStates.fileCount) // swanstate + png + game

        // Round-trip JSON (AIDL)
        val decoded = ShizukuFileHelper.fromJsonArray(
            ShizukuFileHelper.toJsonArray(scanned),
            LocalSaveSource.ARMSX1
        )
        assertEquals(scanned, decoded)

        // Export & import en dispositivo limpio (debe crear psxlab/cards, psxlab/states, memcards y sstates)
        val dstFilesDir = tempFolder.newFolder("armsx1_dst", "files")

        val cardZip = File(tempFolder.root, "card1.zip")
        assertTrue(ShizukuFileHelper.exportArmsX1SaveToZip(srcFilesDir, psxCard1.titleId, cardZip))
        assertTrue(ArmsX1SaveLayout.validateZipFile(cardZip, psxCard1.titleId))
        assertTrue(ShizukuFileHelper.importArmsX1SaveFromZip(dstFilesDir, psxCard1.titleId, cardZip))
        assertTrue(File(dstFilesDir, "psxlab/cards/card1.mcd").isFile)

        val stateZip = File(tempFolder.root, "mgs_states.zip")
        assertTrue(ShizukuFileHelper.exportArmsX1SaveToZip(srcFilesDir, psxMgsStates.titleId, stateZip))
        assertTrue(ArmsX1SaveLayout.validateZipFile(stateZip, psxMgsStates.titleId))
        assertTrue(ShizukuFileHelper.importArmsX1SaveFromZip(dstFilesDir, psxMgsStates.titleId, stateZip))
        assertTrue(File(dstFilesDir, "psxlab/states/$mgsHash-0.psxlabstate").isFile)
        assertTrue(File(dstFilesDir, "psxlab/states/$mgsHash-0.psxlabstate.png").isFile)

        val classicCardZip = File(tempFolder.root, "classic_slot1.zip")
        assertTrue(ShizukuFileHelper.exportArmsX1SaveToZip(srcFilesDir, classicSlot1.titleId, classicCardZip))
        assertTrue(ShizukuFileHelper.importArmsX1SaveFromZip(dstFilesDir, classicSlot1.titleId, classicCardZip))
        assertTrue(File(dstFilesDir, "memcards/slot1.mcd").isFile)

        val classicStateZip = File(tempFolder.root, "classic_sh.zip")
        assertTrue(ShizukuFileHelper.exportArmsX1SaveToZip(srcFilesDir, classicShStates.titleId, classicStateZip))
        assertTrue(ShizukuFileHelper.importArmsX1SaveFromZip(dstFilesDir, classicShStates.titleId, classicStateZip))
        assertTrue(File(dstFilesDir, "sstates/SLUS-00707-0.swanstate").isFile)

        val dstCard1 = ShizukuFileHelper.scanSingleArmsX1Save(dstFilesDir, psxCard1.titleId)
        val dstMgsStates = ShizukuFileHelper.scanSingleArmsX1Save(dstFilesDir, psxMgsStates.titleId)
        assertEquals(psxCard1.contentHash, dstCard1?.contentHash)
        assertEquals(psxMgsStates.contentHash, dstMgsStates?.contentHash)
    }

    @Test
    fun reconciler_hidesEmptyPs1MemcardAndResolvesPsxLabStateTitleFromCatalog() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"SLUS-00594": "Metal Gear Solid"}""",
            console = ConsolePlatform.PS1
        )

        val emptyCard = LocalSaveGame(
            titleId = "MEMCARD_PSXLAB_CARD2",
            userProfileId = "",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = Ps1MemcardInspector.RAW_MEMCARD_SIZE.toLong(),
            fileCount = 1,
            contentHash = "empty_card_hash",
            source = LocalSaveSource.ARMSX1,
            isEmptyContainer = true
        )
        val mgsStates = LocalSaveGame(
            titleId = "SSTATE_PSXLAB_1234567890ABCDEF",
            userProfileId = "",
            lastModifiedMs = 1_700_000_050_000L,
            totalSizeBytes = 2_000_000L,
            fileCount = 2,
            contentHash = "mgs_state_hash",
            source = LocalSaveSource.ARMSX1,
            containedTitleIds = listOf("SLUS-00594")
        )

        val mergedLocalOnly = SaveReconciler.mergeLocalAndRemoteByConsole(
            locals = listOf(emptyCard, mgsStates),
            remotes = emptyList(),
            syncedRecords = emptyMap(),
            customNames = emptyMap(),
            getLocalBackupCount = { _, _ -> 0 }
        )
        // La tarjeta vacía se oculta; el save state resuelve el título desde el catálogo PS1
        assertEquals(1, mergedLocalOnly.size)
        assertEquals("Metal Gear Solid (Save States)", mergedLocalOnly.first().displayName)

        // Si en Drive existe una versión con partidas reales, la tarjeta vacía local recomienda descargar
        val remoteNonEmpty = RemoteSaveGame(
            titleId = "MEMCARD_PSXLAB_CARD2",
            gameName = "PS1 Memory Card (CARD2)",
            driveFileId = "drive_card2",
            lastModifiedMs = 1_699_000_000_000L,
            totalSizeBytes = Ps1MemcardInspector.RAW_MEMCARD_SIZE.toLong(),
            fileCount = 1,
            contentHash = "populated_remote_hash",
            sourceDeviceName = "AYN Odin 2",
            uploadedAtMs = 1_699_000_000_000L,
            console = ConsolePlatform.PS1,
            containedTitleIds = listOf("SLUS-00594")
        )
        val mergedWithRemote = SaveReconciler.mergeLocalAndRemoteByConsole(
            locals = listOf(emptyCard),
            remotes = listOf(remoteNonEmpty),
            syncedRecords = emptyMap(),
            customNames = emptyMap(),
            getLocalBackupCount = { _, _ -> 0 }
        )
        assertEquals(1, mergedWithRemote.size)
        assertEquals(SyncRecommendation.DOWNLOAD_FROM_CLOUD, mergedWithRemote.first().recommendation)
    }

    @Test
    fun importRejectsZipSlipAndForeignEntriesWithoutTouchingExistingCards() {
        val filesDir = tempFolder.newFolder("armsx1_safe", "files")
        val cardsDir = File(filesDir, "psxlab/cards").apply { mkdirs() }
        val card1 = File(cardsDir, "card1.mcd").apply { writeText("original-card1-bytes") }
        val card2 = File(cardsDir, "card2.mcd").apply { writeText("original-card2-bytes") }

        val maliciousZip = File(tempFolder.root, "malicious.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("card2.mcd"))
            zos.write("overwrite-other-card".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX1SaveLayout.validateZipFile(maliciousZip, "MEMCARD_PSXLAB_CARD1"))
        assertFalse(ShizukuFileHelper.importArmsX1SaveFromZip(filesDir, "MEMCARD_PSXLAB_CARD1", maliciousZip))
        assertEquals("original-card1-bytes", card1.readText())
        assertEquals("original-card2-bytes", card2.readText())

        val slipZip = File(tempFolder.root, "slip.zip")
        ZipOutputStream(FileOutputStream(slipZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.mcd"))
            zos.write("evil".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX1SaveLayout.validateZipFile(slipZip, "MEMCARD_PSXLAB_CARD1"))
        assertFalse(ShizukuFileHelper.importArmsX1SaveFromZip(filesDir, "MEMCARD_PSXLAB_CARD1", slipZip))
    }

    @Test
    fun saveLayout_handlesClassicDotSerialsWithoutSlotAndMultiDigitSlots() {
        // Classic dot-format serials without trailing slot suffix must NOT get truncated
        assertEquals(
            "SSTATE_SLUS-00707",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS_007.07.p1s", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS_005.94.sav", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )

        // Multi-digit slots (e.g. slot 10, 99) for both SwanStation and PSX Lab
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00594-10.swanstate", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        assertEquals(
            "SSTATE_SLUS-00594",
            ArmsX1SaveLayout.saveStateTitleIdForFile("SLUS-00594-deadbeef-12.swanstate.png", ArmsX1SaveLayout.StorageBackend.CLASSIC)
        )
        val hash64 = "a1b2c3d4e5f6071899887766554433221100ffeeddccbbaa9988776655443322"
        assertEquals(
            "SSTATE_PSXLAB_A1B2C3D4E5F60718",
            ArmsX1SaveLayout.saveStateTitleIdForFile("$hash64-10.psxlabstate", ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )
        assertTrue(ArmsX1SaveLayout.isPrimarySaveStateFile("$hash64-10.psxlabstate", ArmsX1SaveLayout.StorageBackend.PSXLAB))
    }

    @Test
    fun ps1MemcardInspector_hardenedValidationSequentialStreamAndStateHeaders() {
        // "MC" magic with zeroed/corrupt directory frames must NOT be marked valid or empty
        val corruptCard = ByteArray(Ps1MemcardInspector.RAW_MEMCARD_SIZE)
        corruptCard[0] = 'M'.code.toByte()
        corruptCard[1] = 'C'.code.toByte()
        corruptCard[127] = ('M'.code xor 'C'.code).toByte()
        // Directory frames 1..15 are all 0x00 (invalid state 0x00)
        val corruptInspection = Ps1MemcardInspector.inspectBytes(corruptCard)
        assertFalse(corruptInspection.isValidPs1Image)
        assertFalse(corruptInspection.isEmpty)

        // Valid "MC" header with bad XOR checksum in frame 1 must NOT be treated as empty
        val badChecksumEmpty = buildFormattedPs1MemcardBytes(emptyList())
        badChecksumEmpty[128 + 127] = (badChecksumEmpty[128 + 127].toInt() xor 0xFF).toByte()
        val badChecksumInspection = Ps1MemcardInspector.inspectBytes(badChecksumEmpty)
        assertFalse(badChecksumInspection.isValidPs1Image)
        assertFalse(badChecksumInspection.isEmpty)

        // Card with only continuation/final block (0x52 / 0x53) is NOT empty
        val continuationOnlyCard = buildFormattedPs1MemcardBytes(emptyList())
        val slot1Start = 128
        continuationOnlyCard[slot1Start] = 0x52.toByte()
        var xor = 0
        for (i in slot1Start until slot1Start + 127) xor = xor xor (continuationOnlyCard[i].toInt() and 0xFF)
        continuationOnlyCard[slot1Start + 127] = xor.toByte()
        val continuationInspection = Ps1MemcardInspector.inspectBytes(continuationOnlyCard)
        assertTrue(continuationInspection.isValidPs1Image)
        assertFalse(continuationInspection.isEmpty)

        // Sequential inspectInputStream (raw and DexDrive .gme)
        val populatedCard = buildFormattedPs1MemcardBytes(listOf("BASLUS-00594MGS"))
        val rawStreamInspection = Ps1MemcardInspector.inspectInputStream(
            populatedCard.inputStream(),
            populatedCard.size.toLong()
        )
        assertTrue(rawStreamInspection.isValidPs1Image)
        assertFalse(rawStreamInspection.isEmpty)
        assertEquals(listOf("SLUS-00594"), rawStreamInspection.gameSerials)

        val gmeBytes = ByteArray(3904 + Ps1MemcardInspector.RAW_MEMCARD_SIZE)
        "123-456-STD".toByteArray(Charsets.US_ASCII).copyInto(gmeBytes, 0)
        populatedCard.copyInto(gmeBytes, 3904)
        val gmeStreamInspection = Ps1MemcardInspector.inspectInputStream(
            gmeBytes.inputStream(),
            gmeBytes.size.toLong()
        )
        assertTrue(gmeStreamInspection.isValidPs1Image)
        assertFalse(gmeStreamInspection.isEmpty)
        assertEquals(listOf("SLUS-00594"), gmeStreamInspection.gameSerials)

        // .psxlabstate v2 & v4 headers and false-positive rejection on date-like ROM filename
        val v2File = File(tempFolder.root, "v2.psxlabstate")
        v2File.writeBytes(buildPsxLabStateBytes(version = 2, game = "/roms/SLUS-00707.chd", disc = "", identity = ""))
        assertEquals("SLUS-00707", Ps1MemcardInspector.inspectPsxLabStateFile(v2File))

        val v4File = File(tempFolder.root, "v4.psxlabstate")
        v4File.writeBytes(
            buildPsxLabStateBytes(version = 4, game = "/roms/game.chd", disc = "SCES-01438", identity = "psx:SCES-01438:${"1".repeat(64)}")
        )
        assertEquals("SCES-01438", Ps1MemcardInspector.inspectPsxLabStateFile(v4File))

        val falsePositiveFile = File(tempFolder.root, "date_rom.psxlabstate")
        falsePositiveFile.writeBytes(
            buildPsxLabStateBytes(version = 3, game = "/roms/ps1/game_20240101.chd", disc = "", identity = "psx:EXE:${"0".repeat(64)}")
        )
        assertNull(Ps1MemcardInspector.inspectPsxLabStateFile(falsePositiveFile))
    }

    @Test
    fun importMemcard_preservesNormalizedNameSiblingAndStateScanFallsThroughToSecondSlot() {
        val filesDir = tempFolder.newFolder("armsx1_collision", "files")
        val cardsDir = File(filesDir, "psxlab/cards").apply { mkdirs() }
        val statesDir = File(filesDir, "psxlab/states").apply { mkdirs() }

        // Two memcards normalizing to the same Drive ID: "my card.mcd" vs "my_card.mcd"
        val spaceCard = File(cardsDir, "my card.mcd").apply { writeText("space-card-content") }
        val underscoreCard = File(cardsDir, "my_card.mcd").apply { writeText("old-underscore-content") }

        val titleId = ArmsX1SaveLayout.memcardTitleIdForEntry("my_card.mcd", false, ArmsX1SaveLayout.StorageBackend.PSXLAB)!!
        assertEquals(
            titleId,
            ArmsX1SaveLayout.memcardTitleIdForEntry("my card.mcd", false, ArmsX1SaveLayout.StorageBackend.PSXLAB)
        )

        val incomingZip = File(tempFolder.root, "my_card.zip")
        ZipOutputStream(FileOutputStream(incomingZip)).use { zos ->
            zos.putNextEntry(ZipEntry("my_card.mcd"))
            zos.write("new-underscore-content".toByteArray())
            zos.closeEntry()
        }
        assertTrue(ShizukuFileHelper.importArmsX1SaveFromZip(filesDir, titleId, incomingZip))
        assertEquals("new-underscore-content", underscoreCard.readText())
        assertTrue(spaceCard.isFile)
        assertEquals("space-card-content", spaceCard.readText())

        // First .psxlabstate has no serial (psx:EXE:...), second has SLUS-00594 -> scan falls through
        val hash64 = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        File(statesDir, "$hash64-0.psxlabstate").writeBytes(
            buildPsxLabStateBytes(version = 3, game = "/roms/homebrew.exe", disc = "", identity = "psx:EXE:${"0".repeat(64)}")
        )
        File(statesDir, "$hash64-1.psxlabstate").writeBytes(
            buildPsxLabStateBytes(version = 3, game = "/roms/mgs.chd", disc = "SLUS-00594", identity = "psx:SLUS-00594:${"b".repeat(64)}")
        )
        val scannedState = ShizukuFileHelper.scanSingleArmsX1Save(filesDir, "SSTATE_PSXLAB_ABCDEF0123456789")
        assertNotNull(scannedState)
        assertEquals(listOf("SLUS-00594"), scannedState?.containedTitleIds)

        // "." and empty segments in ZIP paths must be rejected
        assertFalse(ArmsX1SaveLayout.isSafeRelativeZipPath("./card1.mcd"))
        assertFalse(ArmsX1SaveLayout.isSafeRelativeZipPath("FolderCard.mcd/./slot0"))
        assertFalse(ArmsX1SaveLayout.isSafeRelativeZipPath("FolderCard.mcd//slot0"))
        assertTrue(ArmsX1SaveLayout.isSafeRelativeZipPath("FolderCard.mcd/slot0"))
    }

    private fun buildFormattedPs1MemcardBytes(saveNames: List<String>): ByteArray {
        val image = ByteArray(Ps1MemcardInspector.RAW_MEMCARD_SIZE) { 0xFF.toByte() }
        // Frame 0: header "MC"
        image.fill(0, 0, 128)
        image[0] = 'M'.code.toByte()
        image[1] = 'C'.code.toByte()
        image[127] = ('M'.code xor 'C'.code).toByte()
        // Frames 1..15: directory entries
        for (slot in 1..15) {
            val start = slot * 128
            image.fill(0, start, start + 128)
            val saveName = saveNames.getOrNull(slot - 1)
            if (saveName == null) {
                image[start] = 0xA0.toByte()
                image[start + 8] = 0xFF.toByte()
                image[start + 9] = 0xFF.toByte()
            } else {
                image[start] = 0x51.toByte() // in use, first block
                val ascii = saveName.toByteArray(Charsets.US_ASCII)
                ascii.copyInto(image, start + 0x0A, 0, ascii.size.coerceAtMost(20))
            }
            var xor = 0
            for (i in start until start + 127) xor = xor xor (image[i].toInt() and 0xFF)
            image[start + 127] = xor.toByte()
        }
        return image
    }

    private fun buildPsxLabStateBytes(
        version: Int,
        game: String,
        disc: String,
        identity: String
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(0x50534C41) // "PSLA"
            out.writeInt(version)
            out.writeUTF(game)
            out.writeUTF(disc)
            if (version >= 3) {
                out.writeUTF(identity)
            }
            out.writeInt(4)
            out.write(byteArrayOf(1, 2, 3, 4))
        }
        return baos.toByteArray()
    }
}
