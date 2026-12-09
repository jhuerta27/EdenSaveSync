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
    fun saveLayout_parsesMemcardsSaveStatesAndMaintainsDriveIdInvariant() {
        assertEquals("MEMCARD_MCD001", ArmsX2SaveLayout.memcardTitleIdForEntry("Mcd001.ps2", isDirectory = false))
        assertEquals("MEMCARD_SLUS-20312", ArmsX2SaveLayout.memcardTitleIdForEntry("SLUS-20312.ps2", isDirectory = false))
        assertEquals("MEMCARD_SLOT_A_MCD", ArmsX2SaveLayout.memcardTitleIdForEntry("Slot A.mcd", isDirectory = false))
        assertEquals("MEMCARD_SLOT_A_MCR", ArmsX2SaveLayout.memcardTitleIdForEntry("Slot A.mcr", isDirectory = false))
        assertEquals("MEMCARD_FOLDERCARD_DIR", ArmsX2SaveLayout.memcardTitleIdForEntry("FolderCard.ps2", isDirectory = true))
        assertEquals("MEMCARD_CARD", ArmsX2SaveLayout.memcardTitleIdForEntry("-card.ps2", isDirectory = false))
        assertEquals("MEMCARD_GAME_2", ArmsX2SaveLayout.memcardTitleIdForEntry("Game..2.ps2", isDirectory = false))
        assertNull(ArmsX2SaveLayout.memcardTitleIdForEntry("---.ps2", isDirectory = false))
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
        assertEquals(
            "SSTATE_LEADING-DASH",
            ArmsX2SaveLayout.saveStateTitleIdForFile("-leading-dash (1234ABCD).00.p2s")
        )
        assertNull(ArmsX2SaveLayout.saveStateTitleIdForFile("---.00.p2s"))
        assertNull(ArmsX2SaveLayout.saveStateTitleIdForFile("SCUS-97399 (A1B2C3D4).00.p2s.backup"))
        assertNull(ArmsX2SaveLayout.saveStateTitleIdForFile("notes.txt"))

        // Invariante: todo ID emitido por ArmsX2SaveLayout debe ser válido para Drive y tener categoría
        val sampleEntries = listOf(
            "Mcd001.ps2" to false,
            "Mcd001.mcd" to false,
            "Mcd001.mcr" to false,
            "Mcd001" to true,
            "-card-.ps2" to false,
            ("A".repeat(90) + ".mcd") to false,
            ("B".repeat(90)) to true,
            "memcards" to true
        )
        for ((name, isDir) in sampleEntries) {
            val id = ArmsX2SaveLayout.memcardTitleIdForEntry(name, isDir)
            assertNotNull("Expected valid ID for $name", id)
            assertTrue("ID $id must pass Drive validation", ArmsX2SaveLayout.isValidPs2DriveTitleId(id!!))
            assertEquals(ArmsX2SaveLayout.SaveCategory.MEMCARD, ArmsX2SaveLayout.categoryOf(id))
        }

        // Seriales sin prefijo no son IDs válidos de Drive (evita elementos imposibles de importar)
        assertFalse(ArmsX2SaveLayout.isValidPs2DriveTitleId("SCUS-97399"))
        assertNull(ArmsX2SaveLayout.categoryOf("SCUS-97399"))
        assertFalse(ArmsX2SaveLayout.isValidPs2DriveTitleId("MEMCARD_-CARD"))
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
        val folderCardItem = scanned.first { it.titleId == "MEMCARD_FOLDERCARD_DIR" }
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
        assertTrue(ArmsX2SaveLayout.validateZipFile(mcdZip, "MEMCARD_MCD001", isArmsX2 = true))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "MEMCARD_MCD001", mcdZip))

        val folderZip = File(tempFolder.root, "foldercard.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcFilesDir, "MEMCARD_FOLDERCARD_DIR", folderZip))
        assertTrue(ArmsX2SaveLayout.validateZipFile(folderZip, "MEMCARD_FOLDERCARD_DIR", isArmsX2 = true))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "MEMCARD_FOLDERCARD_DIR", folderZip))

        val gowZip = File(tempFolder.root, "gow_sstates.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcFilesDir, "SSTATE_SCUS-97399", gowZip))
        assertTrue(ArmsX2SaveLayout.validateZipFile(gowZip, "SSTATE_SCUS-97399", isArmsX2 = true))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstFilesDir, "SSTATE_SCUS-97399", gowZip))

        // Comprobar hashes y ficheros exactos tras la importación
        val importedMcd = PeanutsShizukuFileHelper.scanSingleArmsX2Save(dstFilesDir, "MEMCARD_MCD001")
        val importedFolder = PeanutsShizukuFileHelper.scanSingleArmsX2Save(dstFilesDir, "MEMCARD_FOLDERCARD_DIR")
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
    fun memcardSameStemDifferentType_neverCollideOrDeleteEachOther() {
        val filesDir = tempFolder.newFolder("armsx2_no_collision", "files")
        val memcardsDir = File(filesDir, "memcards").apply { mkdirs() }
        File(memcardsDir, "Mcd001.ps2").writeText("ps2-card-v1")
        File(memcardsDir, "Mcd001.mcd").writeText("mcd-card-v1")
        val folderCard = File(memcardsDir, "Mcd001").apply { mkdirs() }
        File(folderCard, "_pcsx2_superblock").writeText("dir-card-v1")

        val scanned = PeanutsShizukuFileHelper.scanArmsX2Saves(filesDir)
        assertEquals(
            setOf("MEMCARD_MCD001", "MEMCARD_MCD001_MCD", "MEMCARD_MCD001_DIR"),
            scanned.map { it.titleId }.toSet()
        )

        val updatedPs2Zip = File(tempFolder.root, "mcd001_v2.zip")
        ZipOutputStream(FileOutputStream(updatedPs2Zip)).use { zos ->
            zos.putNextEntry(ZipEntry("Mcd001.ps2"))
            zos.write("ps2-card-v2".toByteArray())
            zos.closeEntry()
        }

        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "MEMCARD_MCD001", updatedPs2Zip))
        assertEquals("ps2-card-v2", File(memcardsDir, "Mcd001.ps2").readText())
        assertEquals("mcd-card-v1", File(memcardsDir, "Mcd001.mcd").readText())
        assertEquals("dir-card-v1", File(memcardsDir, "Mcd001/_pcsx2_superblock").readText())
    }

    @Test
    fun folderMemcardNamedMemcards_andDoubleDotFilename_roundTripSafely() {
        val srcDir = tempFolder.newFolder("armsx2_edge_src", "files")
        val srcMemcards = File(srcDir, "memcards").apply { mkdirs() }
        val namedMemcardsDir = File(srcMemcards, "memcards").apply { mkdirs() }
        File(namedMemcardsDir, "_pcsx2_superblock").writeText("nested-memcards-folder-card")
        File(srcMemcards, "Game..2.ps2").writeText("double-dot-card")

        val dstDir = tempFolder.newFolder("armsx2_edge_dst", "files")

        val folderZip = File(tempFolder.root, "memcards_dir.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcDir, "MEMCARD_MEMCARDS_DIR", folderZip))
        assertTrue(ArmsX2SaveLayout.validateZipFile(folderZip, "MEMCARD_MEMCARDS_DIR", isArmsX2 = true))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstDir, "MEMCARD_MEMCARDS_DIR", folderZip))
        assertEquals(
            "nested-memcards-folder-card",
            File(dstDir, "memcards/memcards/_pcsx2_superblock").readText()
        )

        val doubleDotZip = File(tempFolder.root, "double_dot.zip")
        assertTrue(PeanutsShizukuFileHelper.exportArmsX2SaveToZip(srcDir, "MEMCARD_GAME_2", doubleDotZip))
        assertTrue(ArmsX2SaveLayout.validateZipFile(doubleDotZip, "MEMCARD_GAME_2", isArmsX2 = true))
        assertTrue(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(dstDir, "MEMCARD_GAME_2", doubleDotZip))
        assertEquals("double-dot-card", File(dstDir, "memcards/Game..2.ps2").readText())
    }

    @Test
    fun importArmsX2Save_rejectsCrossTargetZipAndSubdirsInSaveStates() {
        val filesDir = tempFolder.newFolder("armsx2_cross_target", "files")
        val sstatesDir = File(filesDir, "sstates").apply { mkdirs() }
        File(sstatesDir, "SCUS-97399 (11223344).00.p2s").writeText("gow-original")
        File(sstatesDir, "SLES-50490 (AABBCCDD).00.p2s").writeText("ffx-original")

        // ZIP dirigido a SCUS-97399 que intenta colar un archivo de SLES-50490
        val crossZip = File(tempFolder.root, "cross_target.zip")
        ZipOutputStream(FileOutputStream(crossZip)).use { zos ->
            zos.putNextEntry(ZipEntry("SCUS-97399 (11223344).00.p2s"))
            zos.write("gow-new".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("SLES-50490 (AABBCCDD).00.p2s"))
            zos.write("ffx-hijacked".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX2SaveLayout.validateZipFile(crossZip, "SSTATE_SCUS-97399", isArmsX2 = true))
        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "SSTATE_SCUS-97399", crossZip))
        assertEquals("gow-original", File(sstatesDir, "SCUS-97399 (11223344).00.p2s").readText())
        assertEquals("ffx-original", File(sstatesDir, "SLES-50490 (AABBCCDD).00.p2s").readText())

        // ZIP con subdirectorio dentro de sstates debe rechazarse
        val subdirZip = File(tempFolder.root, "sstates_subdir.zip")
        ZipOutputStream(FileOutputStream(subdirZip)).use { zos ->
            zos.putNextEntry(ZipEntry("nested/SCUS-97399 (11223344).00.p2s"))
            zos.write("nested".toByteArray())
            zos.closeEntry()
        }
        assertFalse(ArmsX2SaveLayout.validateZipFile(subdirZip, "SSTATE_SCUS-97399", isArmsX2 = true))
        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "SSTATE_SCUS-97399", subdirZip))
        assertEquals("gow-original", File(sstatesDir, "SCUS-97399 (11223344).00.p2s").readText())
    }

    @Test
    fun resolveArmsX2Subdir_prefersDirectMemcardsOverNestedFilesSubdir() {
        val customRoot = tempFolder.newFolder("armsx2_custom_root")
        val directMemcards = File(customRoot, "memcards").apply { mkdirs() }
        File(directMemcards, "Mcd001.ps2").writeText("direct-card")
        val unrelatedNestedFiles = File(customRoot, "files/memcards").apply { mkdirs() }
        File(unrelatedNestedFiles, "Mcd999.ps2").writeText("nested-card")

        val scanned = PeanutsShizukuFileHelper.scanArmsX2Saves(customRoot)
        assertEquals(listOf("MEMCARD_MCD001"), scanned.map { it.titleId })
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

        assertFalse(ArmsX2SaveLayout.validateZipFile(zipSlip, "MEMCARD_MCD001", isArmsX2 = true))
        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "MEMCARD_MCD001", zipSlip))
        assertFalse(File(filesDir, "evil.ps2").exists())
        assertEquals("precious-ps2-save", existingCard.readText())

        val corruptZip = File(tempFolder.root, "corrupt_ps2.zip").apply {
            writeBytes(ByteArray(64) { 0x55 })
        }
        assertFalse(ArmsX2SaveLayout.validateZipFile(corruptZip, "MEMCARD_MCD001", isArmsX2 = true))
        assertFalse(PeanutsShizukuFileHelper.importArmsX2SaveFromZip(filesDir, "MEMCARD_MCD001", corruptZip))
        assertEquals("precious-ps2-save", existingCard.readText())
    }
}
