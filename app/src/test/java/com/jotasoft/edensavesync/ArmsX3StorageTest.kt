package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.data.repository.SaveReconciler
import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.data.storage.Ps3ParamSfoInspector
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileClient
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileHelper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import org.junit.Before
import java.io.InputStream
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArmsX3StorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        GameTitleCatalog.clearCache()
    }

    @Test
    fun armsX3ShizukuPaths_matchPackageComArmsX3AndPlayVariant() {
        assertEquals("PS3", ConsolePlatform.PS3.driveFolderName)
        assertEquals("ps3", ConsolePlatform.PS3.storageKey)
        assertTrue(ShizukuFileClient.supportsShizuku(LocalSaveSource.ARMSX3))
        assertEquals(
            "/storage/emulated/0/Android/data/com.armsx3/files",
            ShizukuFileClient.savesPathFor(LocalSaveSource.ARMSX3)
        )
        assertEquals(
            "shizuku://com.armsx3/files",
            ShizukuFileClient.shizukuUriFor(LocalSaveSource.ARMSX3)
        )
        assertEquals(
            "/storage/emulated/0/Android/data/com.armsx3/files",
            ShizukuFileClient.savesPathForHost(LocalSaveSource.ARMSX3, "com.armsx3")
        )
        assertEquals(
            "/storage/emulated/0/Android/data/com.armsx3.play/files",
            ShizukuFileClient.savesPathForHost(LocalSaveSource.ARMSX3, "com.armsx3.play")
        )
        assertEquals(
            "/storage/emulated/0/Android/data/com.armsx3.play/files",
            ShizukuFileClient.savesPathForHost(LocalSaveSource.ARMSX3, "COM.ARMSX3.PLAY")
        )
        assertEquals(
            "/storage/emulated/0/Android/data/com.armsx3.play/files",
            ShizukuFileClient.ARMSX3_PLAY_FILES_PATH
        )
    }

    @Test
    fun saveLayout_parsesPs3SaveDataAndSaveStatesWithDriveIdInvariant() {
        assertEquals("SAVEDATA_BLUS30732", ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS30732-AUTO"))
        assertEquals("SAVEDATA_BLUS30732", ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS30732-00"))
        assertEquals("SAVEDATA_BLUS30732", ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS-30732_SAVE"))
        assertEquals("SAVEDATA_BCUS98174", ArmsX3SaveLayout.saveDataTitleIdForDir("BCUS98174PROFILE"))
        assertEquals("SAVEDATA_NPUB30493", ArmsX3SaveLayout.saveDataTitleIdForDir("NPUB30493"))
        assertEquals("SAVEDATA_HOMEBREW_SAVE", ArmsX3SaveLayout.saveDataTitleIdForDir("Homebrew Save"))
        assertNull(ArmsX3SaveLayout.saveDataTitleIdForDir(".tmp_123"))
        assertNull(ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS30732.bak"))

        assertEquals("SSTATE_BLUS30732", ArmsX3SaveLayout.saveStateTitleIdForDir("BLUS30732"))
        assertEquals("SSTATE_BCUS98174", ArmsX3SaveLayout.saveStateTitleIdForDir("BCUS-98174"))
        assertTrue(ArmsX3SaveLayout.isSaveStateFileName("BLUS30732_0001.SAVESTAT.zst"))
        assertTrue(ArmsX3SaveLayout.isSaveStateFileName("slot0.SAVESTAT.gz"))
        assertTrue(ArmsX3SaveLayout.isSaveStateFileName("slot1.SAVESTAT"))
        assertFalse(ArmsX3SaveLayout.isSaveStateFileName("slot0.thumb"))
        assertFalse(ArmsX3SaveLayout.isSaveStateFileName("slot0.SAVESTAT.tmp"))

        assertTrue(ArmsX3SaveLayout.isValidPs3DriveTitleId("SAVEDATA_BLUS30732"))
        assertTrue(ArmsX3SaveLayout.isValidPs3DriveTitleId("SSTATE_BLUS30732"))
        assertEquals(ArmsX3SaveLayout.SaveCategory.SAVE_DATA, ArmsX3SaveLayout.categoryOf("SAVEDATA_BLUS30732"))
        assertEquals(ArmsX3SaveLayout.SaveCategory.SAVE_STATE, ArmsX3SaveLayout.categoryOf("SSTATE_BLUS30732"))
        assertFalse(ArmsX3SaveLayout.isValidPs3DriveTitleId("BLUS30732"))
        assertNull(ArmsX3SaveLayout.categoryOf("BLUS30732"))
    }

    @Test
    fun paramSfoInspector_readsUtf8FieldsAndIgnoresCorruptData() {
        val sfoBytes = buildParamSfoBytes(
            mapOf(
                "SAVEDATA_DIRECTORY" to "BLUS30732-AUTO",
                "TITLE" to "Portal 2",
                "TITLE_ID" to "BLUS30732"
            )
        )
        val parsed = Ps3ParamSfoInspector.parseBytes(sfoBytes)
        assertEquals("Portal 2", parsed["TITLE"])
        assertEquals("BLUS30732", parsed["TITLE_ID"])
        assertEquals("BLUS30732-AUTO", parsed["SAVEDATA_DIRECTORY"])

        assertTrue(Ps3ParamSfoInspector.parseBytes(byteArrayOf(1, 2, 3, 4)).isEmpty())
    }

    @Test
    fun scanExportAndImport_handlesGroupedPs3SaveDataAndSaveStatesWithIdenticalHash() {
        val srcFilesDir = tempFolder.newFolder("armsx3_src", "files")
        val savedataDir = File(srcFilesDir, "config/dev_hdd0/home/00000001/savedata").apply { mkdirs() }
        val savestatesDir = File(srcFilesDir, "config/savestates").apply { mkdirs() }

        // 1. Juego con 2 carpetas de guardado (autosave + slot00) -> agrupadas en SAVEDATA_BLUS30732
        val portalAuto = File(savedataDir, "BLUS30732-AUTO").apply { mkdirs() }
        File(portalAuto, "PARAM.SFO").writeBytes(
            buildParamSfoBytes(mapOf("TITLE" to "Portal 2", "TITLE_ID" to "BLUS30732", "SAVEDATA_DIRECTORY" to "BLUS30732-AUTO"))
        )
        File(portalAuto, "SAVE.DAT").writeText("portal2-auto-data")

        val portalSlot = File(savedataDir, "BLUS30732-00").apply { mkdirs() }
        File(portalSlot, "PARAM.SFO").writeBytes(
            buildParamSfoBytes(mapOf("TITLE" to "Portal 2", "TITLE_ID" to "BLUS30732", "SAVEDATA_DIRECTORY" to "BLUS30732-00"))
        )
        File(portalSlot, "SAVE.DAT").writeText("portal2-slot0-data")

        // 2. Otro juego con 1 carpeta
        val tlouDir = File(savedataDir, "BCUS98174-SAVE01").apply { mkdirs() }
        File(tlouDir, "DATA.BIN").writeText("tlou-save-bytes")

        // 3. Save states de Portal 2 (rolling + armsx3_slots + .thumb) y carpeta vacía sin .SAVESTAT que debe ignorarse
        val portalStates = File(savestatesDir, "BLUS30732").apply { mkdirs() }
        File(portalStates, "BLUS30732_0001.SAVESTAT.zst").writeBytes(ByteArray(128) { it.toByte() })
        val slotsDir = File(portalStates, "armsx3_slots").apply { mkdirs() }
        File(slotsDir, "slot0.SAVESTAT.zst").writeBytes(ByteArray(256) { (it * 3).toByte() })
        File(slotsDir, "slot0.thumb").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))

        val emptyStateDir = File(savestatesDir, "BCUS98111").apply { mkdirs() }
        File(emptyStateDir, "armsx3_slots").apply { mkdirs() }.let {
            File(it, "slot0.thumb").writeBytes(byteArrayOf(1, 2, 3))
        }

        val scanned = ShizukuFileHelper.scanArmsX3Saves(srcFilesDir)
        assertEquals(3, scanned.size)
        assertTrue(scanned.all { it.source == LocalSaveSource.ARMSX3 && it.console == ConsolePlatform.PS3 })

        val portalSave = scanned.first { it.titleId == "SAVEDATA_BLUS30732" }
        val tlouSave = scanned.first { it.titleId == "SAVEDATA_BCUS98174" }
        val portalState = scanned.first { it.titleId == "SSTATE_BLUS30732" }

        assertEquals(4, portalSave.fileCount) // 2 folders x 2 files
        assertEquals("00000001", portalSave.userProfileId)
        assertEquals(listOf("BLUS30732"), portalSave.containedTitleIds)
        assertEquals(1, tlouSave.fileCount)
        assertEquals(3, portalState.fileCount) // rolling + slot0 + thumb

        // Round-trip JSON (AIDL)
        val decoded = ShizukuFileHelper.fromJsonArray(
            ShizukuFileHelper.toJsonArray(scanned),
            LocalSaveSource.ARMSX3
        )
        assertEquals(scanned, decoded)

        // Export & import en dispositivo limpio (debe crear config/dev_hdd0/home/00000001/savedata y config/savestates)
        val dstFilesDir = tempFolder.newFolder("armsx3_dst", "files")

        val saveZip = File(tempFolder.root, "portal_savedata.zip")
        assertTrue(ShizukuFileHelper.exportArmsX3SaveToZip(srcFilesDir, portalSave.titleId, saveZip))
        assertTrue(ArmsX3SaveLayout.validateZipFile(saveZip, portalSave.titleId))
        assertTrue(ShizukuFileHelper.importArmsX3SaveFromZip(dstFilesDir, portalSave.titleId, saveZip))
        assertTrue(File(dstFilesDir, "config/dev_hdd0/home/00000001/savedata/BLUS30732-AUTO/SAVE.DAT").isFile)
        assertTrue(File(dstFilesDir, "config/dev_hdd0/home/00000001/savedata/BLUS30732-00/SAVE.DAT").isFile)

        val stateZip = File(tempFolder.root, "portal_savestate.zip")
        assertTrue(ShizukuFileHelper.exportArmsX3SaveToZip(srcFilesDir, portalState.titleId, stateZip))
        assertTrue(ArmsX3SaveLayout.validateZipFile(stateZip, portalState.titleId))
        assertTrue(ShizukuFileHelper.importArmsX3SaveFromZip(dstFilesDir, portalState.titleId, stateZip))
        assertTrue(File(dstFilesDir, "config/savestates/BLUS30732/BLUS30732_0001.SAVESTAT.zst").isFile)
        assertTrue(File(dstFilesDir, "config/savestates/BLUS30732/armsx3_slots/slot0.SAVESTAT.zst").isFile)
        assertTrue(File(dstFilesDir, "config/savestates/BLUS30732/armsx3_slots/slot0.thumb").isFile)

        val dstPortalSave = ShizukuFileHelper.scanSingleArmsX3Save(dstFilesDir, portalSave.titleId)
        val dstPortalState = ShizukuFileHelper.scanSingleArmsX3Save(dstFilesDir, portalState.titleId)
        assertNotNull(dstPortalSave)
        assertNotNull(dstPortalState)
        assertEquals(portalSave.contentHash, dstPortalSave?.contentHash)
        assertEquals(portalState.contentHash, dstPortalState?.contentHash)
    }

    @Test
    fun importRejectsZipSlipAndForeignGameDirsWithoutTouchingOtherGames() {
        val filesDir = tempFolder.newFolder("armsx3_safe", "files")
        val savedataDir = File(filesDir, "config/dev_hdd0/home/00000001/savedata").apply { mkdirs() }
        val portalFile = File(savedataDir, "BLUS30732-AUTO/SAVE.DAT").apply {
            parentFile?.mkdirs()
            writeText("original-portal")
        }
        val tlouFile = File(savedataDir, "BCUS98174-SAVE01/DATA.BIN").apply {
            parentFile?.mkdirs()
            writeText("original-tlou")
        }

        val foreignZip = File(tempFolder.root, "foreign.zip")
        ZipOutputStream(FileOutputStream(foreignZip)).use { zos ->
            zos.putNextEntry(ZipEntry("BCUS98174-SAVE01/DATA.BIN"))
            zos.write("corrupted".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX3SaveLayout.validateZipFile(foreignZip, "SAVEDATA_BLUS30732"))
        assertFalse(ShizukuFileHelper.importArmsX3SaveFromZip(filesDir, "SAVEDATA_BLUS30732", foreignZip))
        assertEquals("original-portal", portalFile.readText())
        assertEquals("original-tlou", tlouFile.readText())

        val slipZip = File(tempFolder.root, "slip.zip")
        ZipOutputStream(FileOutputStream(slipZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../evil/DATA.BIN"))
            zos.write("evil".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX3SaveLayout.validateZipFile(slipZip, "SAVEDATA_BLUS30732"))
        assertFalse(ShizukuFileHelper.importArmsX3SaveFromZip(filesDir, "SAVEDATA_BLUS30732", slipZip))
    }

    @Test
    fun saveLayout_groupsRealPs3FoldersWithConcatenatedNumericSlotSuffixes() {
        assertEquals("SAVEDATA_BLUS30109", ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS3010900"))
        assertEquals("SAVEDATA_BLUS30109", ArmsX3SaveLayout.saveDataTitleIdForDir("BLUS3010901"))
        assertEquals("SAVEDATA_BCUS98111", ArmsX3SaveLayout.saveDataTitleIdForDir("BCUS9811100"))
        assertEquals("SAVEDATA_BLES01807", ArmsX3SaveLayout.saveDataTitleIdForDir("BLES018070000"))
        assertEquals("SAVEDATA_BCUS98174", ArmsX3SaveLayout.saveDataTitleIdForDir("BCUS9817400"))
        assertEquals("SAVEDATA_NPUB30493", ArmsX3SaveLayout.saveDataTitleIdForDir("NPUB3049301"))
        assertEquals("SAVEDATA_MRTC00001", ArmsX3SaveLayout.saveDataTitleIdForDir("MRTC0000100"))
    }

    @Test
    fun multiProfileAndFallbackLayouts_importBackIntoOriginalProfileAndRoot() {
        // 1. Multi-profile: 00000000 empty, 00000001 has game A, 00000002 has game B -> importing game B updates 00000002
        val multiRoot = tempFolder.newFolder("armsx3_multi", "files")
        File(multiRoot, "config/dev_hdd0/home/00000000/savedata").mkdirs()
        val profile1Save = File(multiRoot, "config/dev_hdd0/home/00000001/savedata/BLUS30732-AUTO").apply { mkdirs() }
        File(profile1Save, "SAVE.DAT").writeText("p1-portal")
        val profile2Save = File(multiRoot, "config/dev_hdd0/home/00000002/savedata/BCUS9817400").apply { mkdirs() }
        File(profile2Save, "DATA.BIN").writeText("p2-tlou-old")

        val scannedMulti = ShizukuFileHelper.scanArmsX3Saves(multiRoot)
        assertEquals(2, scannedMulti.size)
        assertEquals("00000002", scannedMulti.first { it.titleId == "SAVEDATA_BCUS98174" }.userProfileId)

        val updatedTlouZip = File(tempFolder.root, "tlou_update.zip")
        ZipOutputStream(FileOutputStream(updatedTlouZip)).use { zos ->
            zos.putNextEntry(ZipEntry("BCUS9817400/DATA.BIN"))
            zos.write("p2-tlou-new".toByteArray())
            zos.closeEntry()
        }
        assertTrue(ShizukuFileHelper.importArmsX3SaveFromZip(multiRoot, "SAVEDATA_BCUS98174", updatedTlouZip))
        assertEquals("p2-tlou-new", File(profile2Save, "DATA.BIN").readText())
        assertFalse(File(multiRoot, "config/dev_hdd0/home/00000001/savedata/BCUS9817400").exists())

        // 2. Fallback layouts without config/: dev_hdd0/home/00000001/savedata and sstates/
        val fallbackRoot = tempFolder.newFolder("armsx3_fallback", "files")
        val fbSaveDir = File(fallbackRoot, "dev_hdd0/home/00000001/savedata/BLUS3010900").apply { mkdirs() }
        File(fbSaveDir, "SAVE.DAT").writeText("mgs4-old")
        val fbStateDir = File(fallbackRoot, "sstates/BLUS30109").apply { mkdirs() }
        File(fbStateDir, "slot0.SAVESTAT").writeText("state-old-uncompressed-data".repeat(20))

        val fbSaveZip = File(tempFolder.root, "fb_save.zip")
        assertTrue(ShizukuFileHelper.exportArmsX3SaveToZip(fallbackRoot, "SAVEDATA_BLUS30109", fbSaveZip))
        File(fbSaveDir, "SAVE.DAT").writeText("mgs4-modified")
        assertTrue(ShizukuFileHelper.importArmsX3SaveFromZip(fallbackRoot, "SAVEDATA_BLUS30109", fbSaveZip))
        assertEquals("mgs4-old", File(fbSaveDir, "SAVE.DAT").readText())
        assertFalse(File(fallbackRoot, "config/dev_hdd0").exists())

        // Uncompressed .SAVESTAT should be compressed (DEFLATED) in ZIP; .SAVESTAT.zst should use STORED
        val uncompressedStateZip = File(tempFolder.root, "fb_state_uncompressed.zip")
        assertTrue(ShizukuFileHelper.exportArmsX3SaveToZip(fallbackRoot, "SSTATE_BLUS30109", uncompressedStateZip))
        ZipFile(uncompressedStateZip).use { zf ->
            val entry = zf.getEntry("BLUS30109/slot0.SAVESTAT")
            assertNotNull(entry)
            assertEquals(ZipEntry.DEFLATED, entry.method)
            assertTrue(entry.compressedSize < entry.size)
        }
        assertTrue(ShizukuFileHelper.importArmsX3SaveFromZip(fallbackRoot, "SSTATE_BLUS30109", uncompressedStateZip))
        assertFalse(File(fallbackRoot, "config/savestates").exists())
    }

    @Test
    fun paramSfoInspector_supportsUtf8SpecialAndDefendsAgainstMalformedOffsetsAndOversizedStreams() {
        // 0x0004 (UTF-8 special, non-null-terminated)
        val sfoSpecial = buildParamSfoBytes(
            entries = mapOf("TITLE" to "Demon's Souls", "TITLE_ID" to "BLUS30443"),
            format = 0x0004,
            nullTerminateValues = false
        )
        val parsedSpecial = Ps3ParamSfoInspector.parseBytes(sfoSpecial)
        assertEquals("Demon's Souls", parsedSpecial["TITLE"])
        assertEquals("BLUS30443", parsedSpecial["TITLE_ID"])

        // Malformed entry with unsigned 32-bit overflow values (dataOffset = 0xFFFFFFFF, len = 0x7FFFFFF0)
        val malformed = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46535000) // "\0PSF"
            putInt(0x00000101)
            putInt(36) // keyTableStart
            putInt(48) // dataTableStart
            putInt(1)  // entryCount
            // Entry 0
            putShort(0) // keyOffset
            putShort(0x0204)
            putInt(0x7FFFFFF0) // dataLen
            putInt(0x7FFFFFF0) // dataMaxLen
            putInt(-1) // 0xFFFFFFFF unsigned dataOffset
            put("TITLE\u0000".toByteArray(Charsets.US_ASCII))
        }.array()
        assertTrue(Ps3ParamSfoInspector.parseBytes(malformed).isEmpty())

        // Oversized stream (> 1 MiB) stops reading early and returns empty map without OOM
        val endlessStream = object : InputStream() {
            var bytesRead = 0L
            override fun read(): Int {
                bytesRead++
                return 0
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                bytesRead += len
                return len
            }
        }
        assertTrue(Ps3ParamSfoInspector.readStream(endlessStream).isEmpty())
        assertTrue(endlessStream.bytesRead <= 2L * 1024L * 1024L)
    }

    @Test
    fun reconciler_resolvesPs3TitleFromContainedParamSfoTitleIdWhenFolderHasNoSerial() {
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"BLUS30732": "Portal 2"}""",
            console = ConsolePlatform.PS3
        )
        val local = LocalSaveGame(
            titleId = "SAVEDATA_CUSTOM_SLOT",
            userProfileId = "00000001",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 1024L,
            fileCount = 2,
            contentHash = "hash_custom",
            source = LocalSaveSource.ARMSX3,
            containedTitleIds = listOf("BLUS30732")
        )
        val merged = SaveReconciler.mergeLocalAndRemoteByConsole(
            locals = listOf(local),
            remotes = emptyList(),
            syncedRecords = emptyMap(),
            customNames = emptyMap(),
            getLocalBackupCount = { _, _ -> 0 }
        )
        assertEquals(1, merged.size)
        assertEquals("Portal 2", merged.first().displayName)
    }

    @Test
    fun paramSfoTitleFallback_scansSanitizesSerializesAndResolvesUncatalogedPs3Games() {
        val root = tempFolder.newFolder("armsx3_sfo_title", "files")
        val saveDir = File(root, "config/dev_hdd0/home/00000001/savedata/MRTC9999900").apply { mkdirs() }
        File(saveDir, "PARAM.SFO").writeBytes(
            buildParamSfoBytes(
                mapOf(
                    "TITLE" to "FINAL FANTASY XIII\n\t  Save\u0007 Data",
                    "TITLE_ID" to "MRTC99999",
                    "SAVEDATA_DIRECTORY" to "MRTC9999900"
                )
            )
        )
        File(saveDir, "SAVE.DAT").writeText("ff13-save-bytes")

        val scanned = ShizukuFileHelper.scanArmsX3Saves(root)
        assertEquals(1, scanned.size)
        val save = scanned.first()
        assertEquals("SAVEDATA_MRTC99999", save.titleId)
        assertEquals("FINAL FANTASY XIII Save Data", save.detectedTitle)

        // Single scan and AIDL JSON round-trip preserve detectedTitle
        val single = ShizukuFileHelper.scanSingleArmsX3Save(root, save.titleId)
        assertEquals("FINAL FANTASY XIII Save Data", single?.detectedTitle)
        val decoded = ShizukuFileHelper.fromJsonArray(
            ShizukuFileHelper.toJsonArray(scanned),
            LocalSaveSource.ARMSX3
        )
        assertEquals(scanned, decoded)

        // When NOT in ps3.json catalog, reconciler falls back to PARAM.SFO detectedTitle
        val mergedWithoutCatalog = SaveReconciler.mergeLocalAndRemoteByConsole(
            locals = listOf(save),
            remotes = emptyList(),
            syncedRecords = emptyMap(),
            customNames = emptyMap(),
            getLocalBackupCount = { _, _ -> 0 }
        )
        assertEquals("FINAL FANTASY XIII Save Data", mergedWithoutCatalog.first().displayName)

        // Catalog entry still wins over PARAM.SFO TITLE, and custom name wins over both
        GameTitleCatalog.init(
            context = null,
            cachedJson = """{"MRTC99999": "Final Fantasy XIII"}""",
            console = ConsolePlatform.PS3
        )
        val mergedWithCatalog = SaveReconciler.mergeLocalAndRemoteByConsole(
            locals = listOf(save),
            remotes = emptyList(),
            syncedRecords = emptyMap(),
            customNames = emptyMap(),
            getLocalBackupCount = { _, _ -> 0 }
        )
        assertEquals("Final Fantasy XIII", mergedWithCatalog.first().displayName)

        // Localized Spanish fallback strings are recognized as fallbacks
        assertTrue(SaveReconciler.isFallbackGameName("Juego de PS3 (MRTC00003)"))
        assertTrue(SaveReconciler.isFallbackGameName("PS3 Game (MRTC00003)"))
    }

    @Test
    fun paramSfoUtf8String_stopsAtFirstNullByteAndZipPathRejectsDotSegments() {
        // FMT_UTF8_STRING (0x0204) with residual junk bytes after the first NUL terminator
        val sfoWithTrailingJunk = buildParamSfoBytes(
            entries = mapOf("TITLE" to "Portal 2\u0000RESIDUAL_JUNK", "TITLE_ID" to "BLUS30732\u0000EXTRA"),
            format = 0x0204,
            nullTerminateValues = true
        )
        val parsed = Ps3ParamSfoInspector.parseBytes(sfoWithTrailingJunk)
        assertEquals("Portal 2", parsed["TITLE"])
        assertEquals("BLUS30732", parsed["TITLE_ID"])

        // "." and empty segments in ZIP paths must be rejected
        assertFalse(ArmsX3SaveLayout.isSafeRelativeZipPath("BLUS30732-AUTO/./SAVE.DAT"))
        assertFalse(ArmsX3SaveLayout.isSafeRelativeZipPath("./BLUS30732-AUTO/SAVE.DAT"))
        assertFalse(ArmsX3SaveLayout.isSafeRelativeZipPath("BLUS30732-AUTO//SAVE.DAT"))
        assertTrue(ArmsX3SaveLayout.isSafeRelativeZipPath("BLUS30732-AUTO/SAVE.DAT"))
    }

    @Test
    fun shizukuRollback_restoresOriginalDirectoryEvenWhenPartiallyDeletedInPlace() {
        val targetSubdir = tempFolder.newFolder("rollback_savedata")
        val displacedBackupDir = File(targetSubdir, ".edensync_old_test").apply { mkdirs() }

        // Intact backup inside displacedBackupDir
        val backupGameDir = File(displacedBackupDir, "BLUS30732-AUTO").apply { mkdirs() }
        File(backupGameDir, "SAVE.DAT").writeText("intact-save-data")
        File(backupGameDir, "PARAM.SFO").writeText("intact-sfo")

        // Simulate partially-deleted original directory still present at originalLoc
        val partialOriginalDir = File(targetSubdir, "BLUS30732-AUTO").apply { mkdirs() }
        File(partialOriginalDir, "STALE_PARTIAL.TMP").writeText("partial-leftover")

        ShizukuFileHelper.rollbackArmsX2Import(
            targetSubdir = targetSubdir,
            placedTargets = emptyList(),
            displacedBackupDir = displacedBackupDir,
            displacedNames = listOf("BLUS30732-AUTO")
        )

        val restoredDir = File(targetSubdir, "BLUS30732-AUTO")
        assertTrue(restoredDir.isDirectory)
        assertEquals("intact-save-data", File(restoredDir, "SAVE.DAT").readText())
        assertEquals("intact-sfo", File(restoredDir, "PARAM.SFO").readText())
        assertFalse(File(restoredDir, "STALE_PARTIAL.TMP").exists())
        assertFalse(displacedBackupDir.exists())
    }

    @Test
    fun isArmsX3ImportDirReadOnly_detectsNonWritableSavedataAndParentDirs() {
        val filesDir = tempFolder.newFolder("armsx3_ro", "files")
        val savedataDir = File(filesDir, "config/dev_hdd0/home/00000001/savedata").apply { mkdirs() }
        val savestatesDir = File(filesDir, "config/savestates").apply { mkdirs() }

        // Writable by default
        assertFalse(ShizukuFileHelper.isArmsX3ImportDirReadOnly(filesDir, "SAVEDATA_MRTC00003"))
        assertFalse(ShizukuFileHelper.isArmsX3ImportDirReadOnly(filesDir, "SSTATE_MRTC00003"))

        // Read-only savedata and savestates (simulating RPCS3 0750 directories under Shizuku shell UID)
        try {
            if (savedataDir.setWritable(false) && !savedataDir.canWrite()) {
                assertTrue(ShizukuFileHelper.isArmsX3ImportDirReadOnly(filesDir, "SAVEDATA_MRTC00003"))
                val zip = File(tempFolder.root, "mrtc.zip")
                ZipOutputStream(FileOutputStream(zip)).use { zos ->
                    zos.putNextEntry(ZipEntry("MRTC00003-00/APP.DAT"))
                    zos.write("ff13".toByteArray())
                    zos.closeEntry()
                }
                assertFalse(ShizukuFileHelper.importArmsX3SaveFromZip(filesDir, "SAVEDATA_MRTC00003", zip))
            }
            if (savestatesDir.setWritable(false) && !savestatesDir.canWrite()) {
                assertTrue(ShizukuFileHelper.isArmsX3ImportDirReadOnly(filesDir, "SSTATE_MRTC00003"))
            }
        } finally {
            savedataDir.setWritable(true)
            savestatesDir.setWritable(true)
        }
    }

    private fun buildParamSfoBytes(
        entries: Map<String, String>,
        format: Int = 0x0204,
        nullTerminateValues: Boolean = true
    ): ByteArray {
        val sorted = entries.entries.sortedBy { it.key }
        val keyTable = ByteArrayOutputStream()
        val dataTable = ByteArrayOutputStream()
        val keyOffsets = IntArray(sorted.size)
        val dataOffsets = IntArray(sorted.size)
        val dataLens = IntArray(sorted.size)

        sorted.forEachIndexed { idx, (k, v) ->
            keyOffsets[idx] = keyTable.size()
            keyTable.write(k.toByteArray(Charsets.UTF_8))
            keyTable.write(0)

            dataOffsets[idx] = dataTable.size()
            val valueBytes = v.toByteArray(Charsets.UTF_8)
            dataTable.write(valueBytes)
            if (nullTerminateValues) {
                dataTable.write(0)
                dataLens[idx] = valueBytes.size + 1
            } else {
                dataLens[idx] = valueBytes.size
            }
        }
        while (keyTable.size() % 4 != 0) keyTable.write(0)

        val keyBytes = keyTable.toByteArray()
        val dataBytes = dataTable.toByteArray()
        val keyTableStart = 20 + sorted.size * 16
        val dataTableStart = keyTableStart + keyBytes.size

        val buf = ByteBuffer.allocate(dataTableStart + dataBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x46535000) // "\0PSF"
        buf.putInt(0x00000101)
        buf.putInt(keyTableStart)
        buf.putInt(dataTableStart)
        buf.putInt(sorted.size)
        for (i in sorted.indices) {
            buf.putShort(keyOffsets[i].toShort())
            buf.putShort(format.toShort())
            buf.putInt(dataLens[i])
            buf.putInt(dataLens[i])
            buf.putInt(dataOffsets[i])
        }
        buf.put(keyBytes)
        buf.put(dataBytes)
        return buf.array()
    }
}
