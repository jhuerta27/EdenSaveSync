package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.data.storage.Ps3ParamSfoInspector
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileClient
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuFileHelper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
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

    @Test
    fun armsX3ShizukuPaths_matchPackageComArmsX3() {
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

    private fun buildParamSfoBytes(entries: Map<String, String>): ByteArray {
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
            dataTable.write(0)
            dataLens[idx] = valueBytes.size + 1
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
            buf.putShort(0x0204.toShort())
            buf.putInt(dataLens[i])
            buf.putInt(dataLens[i])
            buf.putInt(dataOffsets[i])
        }
        buf.put(keyBytes)
        buf.put(dataBytes)
        return buf.array()
    }
}
