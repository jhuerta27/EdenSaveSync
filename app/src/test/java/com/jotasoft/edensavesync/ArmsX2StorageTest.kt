package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.storage.ArmsX2SaveLayout
import com.jotasoft.edensavesync.data.storage.shizuku.PeanutsShizukuFileHelper
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuPeanutsClient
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
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArmsX2StorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun armsX2ShizukuPaths_matchPackageComeNanodataArmsX2() {
        assertEquals("PS2", ConsolePlatform.PS2.driveFolderName)
        assertEquals("ps2", ConsolePlatform.PS2.storageKey)
        assertTrue(ShizukuPeanutsClient.supportsShizuku(LocalSaveSource.ARMSX2))
        assertEquals(
            "/storage/emulated/0/Android/data/come.nanodata.armsx2/files",
            ShizukuPeanutsClient.savesPathFor(LocalSaveSource.ARMSX2)
        )
        assertEquals(
            "shizuku://come.nanodata.armsx2/files",
            ShizukuPeanutsClient.shizukuUriFor(LocalSaveSource.ARMSX2)
        )
    }

    @Test
    fun saveLayout_parsesMemcardsSaveStatesAndIgnoresBackups() {
        assertEquals("MEMCARD_MCD001", ArmsX2SaveLayout.memcardTitleIdForEntry("Mcd001.ps2", isDirectory = false))
        assertEquals("MEMCARD_SLUS-20312", ArmsX2SaveLayout.memcardTitleIdForEntry("SLUS-20312.ps2", isDirectory = false))
        assertEquals("MEMCARD_SLOT_A", ArmsX2SaveLayout.memcardTitleIdForEntry("Slot A.mcd", isDirectory = false))
        assertEquals("MEMCARD_FOLDERCARD", ArmsX2SaveLayout.memcardTitleIdForEntry("FolderCard.ps2", isDirectory = true))
        assertNull(ArmsX2SaveLayout.memcardTitleIdForEntry("Mcd001.ps2.bak", isDirectory = false))
        assertNull(ArmsX2SaveLayout.memcardTitleIdForEntry(".tmp_123", isDirectory = true))
        assertNull(ArmsX2SaveLayout.memcardTitleIdForEntry("readme.txt", isDirectory = false))

        assertEquals(
            "SSTATE_SCUS-97399",
            ArmsX2SaveLayout.saveStateTitleIdForFile("SCUS-97399 (A1B2C3D4).00.p2s")
        )
        assertEquals(
            "SSTATE_SCUS-97399",
            ArmsX2SaveLayout.saveStateTitleIdForFile("SCUS-97399 (A1B2C3D4).01.p2s")
        )
        assertEquals(
            "SSTATE_SCUS-97399",
            ArmsX2SaveLayout.saveStateTitleIdForFile("SCUS-97399 (A1B2C3D4).resume.p2s")
        )
        assertEquals(
            "SSTATE_SLES-50490",
            ArmsX2SaveLayout.saveStateTitleIdForFile("SLES_50490 (12345678).02.p2s")
        )
        assertEquals(
            "SSTATE_HOMEBREW_DEMO",
            ArmsX2SaveLayout.saveStateTitleIdForFile("Homebrew Demo (1234ABCD).00.p2s")
        )
        assertNull(ArmsX2SaveLayout.saveStateTitleIdForFile("SCUS-97399 (A1B2C3D4).00.p2s.backup"))
        assertNull(ArmsX2SaveLayout.saveStateTitleIdForFile("notes.txt"))
    }

    @Test
    fun scanExportAndImport_handlesBothMemcardsAndSaveStatesWithIdenticalHash() {
        val srcFilesDir = tempFolder.newFolder("armsx2_src", "files")
        val memcardsDir = File(srcFilesDir, "memcards").apply { mkdirs() }
        val sstatesDir = File(srcFilesDir, "sstates").apply { mkdirs() }

        // 1. Archivo de tarjeta de memoria (.ps2) + backup que debe ignorarse
        File(memcardsDir, "Mcd001.ps2").writeBytes(ByteArray(4096) { (it % 251).toByte() })
        File(memcardsDir, "Mcd001.ps2.bak").writeText("ignored-backup")

        // 2. Tarjeta de memoria en formato carpeta (Folder Memory Card)
        val folderCard = File(memcardsDir, "FolderCard.ps2").apply { mkdirs() }
        File(folderCard, "_pcsx2_superblock").writeBytes(byteArrayOf(1, 2, 3, 4))
        val saveSlotDir = File(folderCard, "BASCUS-97399GOW").apply { mkdirs() }
        File(saveSlotDir, "gow_save.bin").writeText("god-of-war-in-game-save")

        // 3. Estados guardados rápidos (.p2s) de 2 juegos distintos + archivo .backup que debe ignorarse
        File(sstatesDir, "SCUS-97399 (11223344).00.p2s").writeText("gow-savestate-slot-0")
        File(sstatesDir, "SCUS-97399 (11223344).01.p2s").writeText("gow-savestate-slot-1")
        File(sstatesDir, "SCUS-97399 (11223344).00.p2s.backup").writeText("ignored-sstate-backup")
        File(sstatesDir, "SLES-50490 (AABBCCDD).00.p2s").writeText("ffx-savestate-slot-0")

        val scanned = PeanutsShizukuFileHelper.scanArmsX2Saves(srcFilesDir)
        assertEquals(4, scanned.size)
        assertTrue(scanned.all { it.source == LocalSaveSource.ARMSX2 && it.console == ConsolePlatform.PS2 })

        val mcd001 = scanned.first { it.titleId == "MEMCARD_MCD001" }
        val folderCardItem = scanned.first { it.titleId == "MEMCARD_FOLDERCARD" }
        val gowStates = scanned.first { it.titleId == "SSTATE_SCUS-97399" }
        val ffxStates = scanned.first { it.titleId == "SSTATE_SLES-50490" }

        assertEquals(1, mcd001.fileCount)
        assertEquals(4096L, mcd001.totalSizeBytes)
        assertEquals(2, folderCardItem.fileCount)
        assertEquals(2, gowStates.fileCount)
        assertEquals(1, ffxStates.fileCount)

        // Round-trip JSON (AIDL)
        val decoded = PeanutsShizukuFileHelper.fromJsonArray(
            PeanutsShizukuFileHelper.toJsonArray(scanned),
            LocalSaveSource.ARMSX2
        )
        assertEquals(scanned, decoded)

        // Importar en un dispositivo nuevo sin carpetas memcards/ ni sstates/ todavía
        val dstFilesDir = tempFolder.newFolder("armsx2_dst", "files")

        val mcdZip = File(tempFolder.root, "mcd001.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcFilesDir, "MEMCARD_MCD001", mcdZip))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "MEMCARD_MCD001", mcdZip))

        val folderZip = File(tempFolder.root, "foldercard.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcFilesDir, "MEMCARD_FOLDERCARD", folderZip))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "MEMCARD_FOLDERCARD", folderZip))

        val gowZip = File(tempFolder.root, "gow_sstates.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcFilesDir, "SSTATE_SCUS-97399", gowZip))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "SSTATE_SCUS-97399", gowZip))

        // Comprobar hashes y ficheros exactos tras la importación
        val importedMcd = PeanutsShizukuFileHelper.scanSingleArmsX2Save(dstFilesDir, "MEMCARD_MCD001")
        val importedFolder = PeanutsShizukuFileHelper.scanSingleArmsX2Save(dstFilesDir, "MEMCARD_FOLDERCARD")
        val importedGow = PeanutsShizukuFileHelper.scanSingleArmsX2Save(dstFilesDir, "SSTATE_SCUS-97399")

        assertNotNull(importedMcd)
        assertNotNull(importedFolder)
        assertNotNull(importedGow)
        assertEquals(mcd001.contentHash, importedMcd!!.contentHash)
        assertEquals(folderCardItem.contentHash, importedFolder!!.contentHash)
        assertEquals(gowStates.contentHash, importedGow!!.contentHash)
        assertTrue(File(dstFilesDir, "memcards/Mcd001.ps2").isFile)
        assertTrue(File(dstFilesDir, "memcards/FolderCard.ps2/BASCUS-97399GOW/gow_save.bin").isFile)
        assertTrue(File(dstFilesDir, "sstates/SCUS-97399 (11223344).00.p2s").isFile)
        assertTrue(File(dstFilesDir, "sstates/SCUS-97399 (11223344).01.p2s").isFile)
    }

    @Test
    fun importArmsX2Save_replacesOnlyTargetItemLeavingOtherCardsAndStatesIntact() {
        val filesDir = tempFolder.newFolder("armsx2_isolated", "files")
        val memcardsDir = File(filesDir, "memcards").apply { mkdirs() }
        val sstatesDir = File(filesDir, "sstates").apply { mkdirs() }

        File(memcardsDir, "Mcd001.ps2").writeText("old-mcd1")
        File(memcardsDir, "Mcd002.ps2").writeText("untouched-mcd2")
        File(sstatesDir, "SCUS-97399 (11223344).00.p2s").writeText("old-gow-slot0")
        File(sstatesDir, "SCUS-97399 (11223344).01.p2s").writeText("old-gow-slot1")
        File(sstatesDir, "SLES-50490 (AABBCCDD).00.p2s").writeText("untouched-ffx-slot0")

        // Actualizar solo los estados de SCUS-97399 con una nueva versión (solo slot 0)
        val updatedGowZip = File(tempFolder.root, "gow_v2.zip")
        ZipOutputStream(FileOutputStream(updatedGowZip)).use { zos ->
            zos.putNextEntry(ZipEntry("SCUS-97399 (11223344).00.p2s"))
            zos.write("new-gow-slot0-v2".toByteArray())
            zos.closeEntry()
        }

        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "SSTATE_SCUS-97399", updatedGowZip))

        assertEquals("new-gow-slot0-v2", File(sstatesDir, "SCUS-97399 (11223344).00.p2s").readText())
        assertFalse(File(sstatesDir, "SCUS-97399 (11223344).01.p2s").exists())
        // Los demás archivos permanecen intactos
        assertEquals("untouched-ffx-slot0", File(sstatesDir, "SLES-50490 (AABBCCDD).00.p2s").readText())
        assertEquals("old-mcd1", File(memcardsDir, "Mcd001.ps2").readText())
        assertEquals("untouched-mcd2", File(memcardsDir, "Mcd002.ps2").readText())
    }

    @Test
    fun importArmsX2Save_rejectsZipSlipAndCorruptZipWithoutTouchingExistingFiles() {
        val filesDir = tempFolder.newFolder("armsx2_safe", "files")
        val memcardsDir = File(filesDir, "memcards").apply { mkdirs() }
        val existingCard = File(memcardsDir, "Mcd001.ps2").apply { writeText("precious-ps2-save") }

        val zipSlip = File(tempFolder.root, "slip.zip")
        ZipOutputStream(FileOutputStream(zipSlip)).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.ps2"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }

        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "MEMCARD_MCD001", zipSlip))
        assertFalse(File(filesDir, "evil.ps2").exists())
        assertEquals("precious-ps2-save", existingCard.readText())

        val corruptZip = File(tempFolder.root, "corrupt_ps2.zip").apply {
            writeBytes(ByteArray(64) { 0x55 })
        }
        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "MEMCARD_MCD001", corruptZip))
        assertEquals("precious-ps2-save", existingCard.readText())
    }
}
