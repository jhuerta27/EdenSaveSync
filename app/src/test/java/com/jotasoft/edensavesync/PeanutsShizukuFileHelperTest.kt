package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.storage.shizuku.PeanutsShizukuFileHelper
import com.jotasoft.edensavesync.data.storage.shizuku.ShizukuPeanutsClient
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PeanutsShizukuFileHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val titleId = "0100606026F12000"

    @Test
    fun scanExportAndImport_preservesFilesAndIdenticalHash() {
        val sourceSavesDir = tempFolder.newFolder("peanuts_src", "saves")
        val gameDir = File(sourceSavesDir, titleId).apply { mkdirs() }
        File(gameDir, "save01.bin").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        File(gameDir, "nested").apply { mkdirs() }
        File(gameDir, "nested/slot.dat").writeText("ff-resonance-progress")

        val scanned = PeanutsShizukuFileHelper.scanSaves(sourceSavesDir)
        assertEquals(1, scanned.size)
        val original = scanned.first()
        assertEquals(titleId, original.titleId)
        assertEquals(LocalSaveSource.PEANUTS_NATIVE, original.source)
        assertEquals(2, original.fileCount)
        assertTrue(original.contentHash.length == 16)

        // Round-trip JSON serialization used over AIDL
        val decoded = PeanutsShizukuFileHelper.fromJsonArray(PeanutsShizukuFileHelper.toJsonArray(scanned))
        assertEquals(scanned, decoded)

        // Export to ZIP and import into a second saves directory
        val zipFile = File(tempFolder.root, "export.zip")
        assertTrue(PeanutsShizukuFileHelper.exportTitleSaveToZip(sourceSavesDir, titleId, zipFile))

        val targetSavesDir = tempFolder.newFolder("peanuts_dst", "saves")
        assertTrue(PeanutsShizukuFileHelper.importTitleSaveFromZip(targetSavesDir, titleId, zipFile))

        val imported = PeanutsShizukuFileHelper.scanSingleSave(targetSavesDir, titleId)
        assertNotNull(imported)
        assertEquals(original.contentHash, imported!!.contentHash)
        assertEquals(original.fileCount, imported.fileCount)
        assertEquals(original.totalSizeBytes, imported.totalSizeBytes)
    }

    @Test
    fun importTitleSaveFromZip_rejectsZipSlipAndPreservesExistingSave() {
        val savesDir = tempFolder.newFolder("zipslip", "saves")
        val existingDir = File(savesDir, titleId).apply { mkdirs() }
        val existingFile = File(existingDir, "good_save.bin").apply { writeText("original-data") }

        val maliciousZip = File(tempFolder.root, "malicious.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../escaped.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
        }

        val ok = PeanutsShizukuFileHelper.importTitleSaveFromZip(savesDir, titleId, maliciousZip)
        assertFalse(ok)
        assertFalse(File(savesDir, "escaped.txt").exists())
        assertTrue(existingFile.exists())
        assertEquals("original-data", existingFile.readText())
    }

    @Test
    fun importTitleSaveFromZip_whenZipCorruptOrEmpty_returnsFalseWithoutDeletingExistingSave() {
        val savesDir = tempFolder.newFolder("corrupt", "saves")
        val existingDir = File(savesDir, titleId).apply { mkdirs() }
        val existingFile = File(existingDir, "slot0.bin").apply { writeText("safe-progress") }

        val corruptZip = File(tempFolder.root, "corrupt.zip").apply {
            writeBytes(ByteArray(64) { 0x42 })
        }
        assertFalse(PeanutsShizukuFileHelper.importTitleSaveFromZip(savesDir, titleId, corruptZip))
        assertTrue(existingFile.exists())
        assertEquals("safe-progress", existingFile.readText())

        val dirOnlyZip = File(tempFolder.root, "empty_dir_only.zip")
        ZipOutputStream(FileOutputStream(dirOnlyZip)).use { zos ->
            zos.putNextEntry(ZipEntry("empty_folder/"))
            zos.closeEntry()
        }
        assertFalse(PeanutsShizukuFileHelper.importTitleSaveFromZip(savesDir, titleId, dirOnlyZip))
        assertTrue(existingFile.exists())
        assertEquals("safe-progress", existingFile.readText())
    }

    @Test
    fun scanSaves_deduplicatesByTitleIdKeepingMostRecent() {
        val savesDir = tempFolder.newFolder("dedup", "saves")
        val olderDir = File(savesDir, titleId).apply { mkdirs() }
        val olderFile = File(olderDir, "save.bin").apply {
            writeText("old-save")
            setLastModified(1_700_000_000_000L)
        }
        val newerDir = File(savesDir, "$titleId (Final Fantasy)").apply { mkdirs() }
        val newerFile = File(newerDir, "save.bin").apply {
            writeText("new-save-progress")
            setLastModified(1_700_050_000_000L)
        }
        // Asegurar timestamps explícitos
        assertTrue(olderFile.lastModified() < newerFile.lastModified())

        val scanned = PeanutsShizukuFileHelper.scanSaves(savesDir)
        assertEquals(1, scanned.size)
        assertEquals(titleId, scanned.first().titleId)
        assertEquals(newerFile.length(), scanned.first().totalSizeBytes)
    }

    @Test
    fun bananaNative_scansAndRoundTripsAsSwitch2_withCorrectPackagePath() {
        assertEquals(
            "/storage/emulated/0/Android/data/dev.bananative.android/files/saves",
            ShizukuPeanutsClient.savesPathFor(LocalSaveSource.BANANA_NATIVE)
        )
        assertEquals(
            "shizuku://dev.bananative.android/files/saves",
            ShizukuPeanutsClient.shizukuUriFor(LocalSaveSource.BANANA_NATIVE)
        )

        val bananaSavesDir = tempFolder.newFolder("banana", "saves")
        val switch2TitleId = "0400ABCD12340000"
        val gameDir = File(bananaSavesDir, switch2TitleId).apply { mkdirs() }
        File(gameDir, "slot0.sav").writeText("switch2-save-data")

        val scanned = PeanutsShizukuFileHelper.scanSaves(bananaSavesDir, LocalSaveSource.BANANA_NATIVE)
        assertEquals(1, scanned.size)
        assertEquals(LocalSaveSource.BANANA_NATIVE, scanned.first().source)
        assertEquals(ConsolePlatform.SWITCH_2, scanned.first().console)

        val json = PeanutsShizukuFileHelper.toJsonArray(scanned)
        val decoded = PeanutsShizukuFileHelper.fromJsonArray(json, LocalSaveSource.BANANA_NATIVE)
        assertEquals(1, decoded.size)
        assertEquals(LocalSaveSource.BANANA_NATIVE, decoded.first().source)
        assertEquals(ConsolePlatform.SWITCH_2, decoded.first().console)
        assertEquals(scanned.first().contentHash, decoded.first().contentHash)
    }

    @Test
    fun importTitleSaveFromZip_succeedsWhenExistingSaveHasNonWritableSubdirectory() {
        val switch2TitleId = "0400486024DEC000"
        val savesDir = tempFolder.newFolder("banana_ro_subdir", "saves")
        val existingDir = File(savesDir, switch2TitleId).apply { mkdirs() }
        File(existingDir, "account.sav").writeText("old-account")
        val readOnlySlotDir = File(existingDir, "slot_00").apply { mkdirs() }
        val readOnlySlotFile = File(readOnlySlotDir, "progress.sav").apply {
            writeText("old-progress")
        }

        // Preparar un ZIP con una partida más reciente (p. ej. subida desde otro dispositivo)
        val incomingZip = File(tempFolder.root, "incoming_oot.zip")
        ZipOutputStream(FileOutputStream(incomingZip)).use { zos ->
            zos.putNextEntry(ZipEntry("account.sav"))
            zos.write("new-account".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("option.sav"))
            zos.write("new-options".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("slot_00/progress.sav"))
            zos.write("new-progress-slot0".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("slot_03/progress.sav"))
            zos.write("new-progress-slot3".toByteArray())
            zos.closeEntry()
        }

        // Simular permiso 2750 en slot_00/ (sin permiso de escritura para el proceso Shizuku)
        assertTrue(readOnlySlotFile.setWritable(false, false))
        assertTrue(readOnlySlotDir.setWritable(false, false))
        try {
            val imported = PeanutsShizukuFileHelper.importTitleSaveFromZip(
                savesDir = savesDir,
                titleId = switch2TitleId,
                sourceZipFile = incomingZip
            )
            assertTrue(imported)

            val updatedDir = File(savesDir, switch2TitleId)
            assertEquals("new-account", File(updatedDir, "account.sav").readText())
            assertEquals("new-options", File(updatedDir, "option.sav").readText())
            assertEquals("new-progress-slot0", File(updatedDir, "slot_00/progress.sav").readText())
            assertEquals("new-progress-slot3", File(updatedDir, "slot_03/progress.sav").readText())

            // El escaneo ignora .edensync_trash / .edensync_old_* y solo ve la partida nueva
            val scanned = PeanutsShizukuFileHelper.scanSaves(savesDir, LocalSaveSource.BANANA_NATIVE)
            assertEquals(1, scanned.size)
            assertEquals(switch2TitleId, scanned.first().titleId)
            assertEquals(4, scanned.first().fileCount)
        } finally {
            // Restaurar permisos recursivamente para que TemporaryFolder pueda limpiar al final del test
            savesDir.walkBottomUp().forEach { it.setWritable(true, false) }
        }
    }
}
