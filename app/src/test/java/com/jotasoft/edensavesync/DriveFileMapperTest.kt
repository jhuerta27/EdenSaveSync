package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.cloud.model.DriveFileMetadata
import com.jotasoft.edensavesync.data.mapper.DriveFileMapper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DriveFileMapperTest {

    @Test
    fun toRemoteSaveGame_mapsMetadataCorrectly() {
        val metadata = DriveFileMetadata(
            id = "drive_123",
            name = "0100F2C0115B6000.zip",
            appProperties = mapOf(
                "titleId" to "0100F2C0115B6000",
                "gameName" to "Zelda Tears of the Kingdom",
                "lastModifiedMs" to "1700000000000",
                "totalSizeBytes" to "2048",
                "fileCount" to "5",
                "contentHash" to "abcd1234efgh5678",
                "sourceDeviceName" to "Samsung Galaxy Z Fold 8",
                "uploadedAtMs" to "1700000010000"
            )
        )

        val remote = DriveFileMapper.toRemoteSaveGame(metadata)
        assertNotNull(remote)
        assertEquals("0100F2C0115B6000", remote?.titleId)
        assertEquals("Zelda Tears of the Kingdom", remote?.gameName)
        assertEquals("drive_123", remote?.driveFileId)
        assertEquals(1700000000000L, remote?.lastModifiedMs)
        assertEquals("abcd1234efgh5678", remote?.contentHash)
        assertEquals("Samsung Galaxy Z Fold 8", remote?.sourceDeviceName)
    }

    @Test
    fun toRemoteSaveGame_mapsPs2MemcardAndSaveStateIds_andRejectsThemForSwitch() {
        val memcardMeta = DriveFileMetadata(
            id = "drive_ps2_mc",
            name = "MEMCARD_MCD001.zip",
            appProperties = mapOf(
                "titleId" to "MEMCARD_MCD001",
                "gameName" to "PS2 Memory Card (MCD001)",
                "lastModifiedMs" to "1700000000000",
                "totalSizeBytes" to "8388608",
                "fileCount" to "1",
                "contentHash" to "ps2hash111111111",
                "sourceDeviceName" to "AYN Odin 2",
                "uploadedAtMs" to "1700000010000",
                "containedTitleIds" to "SCES-50971,SCUS-97399"
            )
        )
        val sstateMeta = DriveFileMetadata(
            id = "drive_ps2_ss",
            name = "SSTATE_SCUS-97399.zip",
            appProperties = mapOf(
                "titleId" to "SSTATE_SCUS-97399",
                "gameName" to "God of War (Save States)",
                "lastModifiedMs" to "1700000020000",
                "totalSizeBytes" to "20971520",
                "fileCount" to "2",
                "contentHash" to "ps2hash222222222",
                "sourceDeviceName" to "Galaxy Z Fold 8",
                "uploadedAtMs" to "1700000030000"
            )
        )

        val remoteMc = DriveFileMapper.toRemoteSaveGame(memcardMeta, ConsolePlatform.PS2)
        val remoteSs = DriveFileMapper.toRemoteSaveGame(sstateMeta, ConsolePlatform.PS2)

        assertNotNull(remoteMc)
        assertEquals("MEMCARD_MCD001", remoteMc?.titleId)
        assertEquals(ConsolePlatform.PS2, remoteMc?.console)
        assertEquals(listOf("SCES-50971", "SCUS-97399"), remoteMc?.containedTitleIds)

        assertNotNull(remoteSs)
        assertEquals("SSTATE_SCUS-97399", remoteSs?.titleId)
        assertEquals(ConsolePlatform.PS2, remoteSs?.console)

        // Los IDs de PS2 no se aceptan como partidas de Switch
        assertNull(DriveFileMapper.toRemoteSaveGame(memcardMeta, ConsolePlatform.SWITCH))
        assertNull(DriveFileMapper.toRemoteSaveGame(sstateMeta, ConsolePlatform.SWITCH_2))

        // Un serial PS2 sin prefijo MEMCARD_/SSTATE_ tampoco se acepta para evitar descargas imposibles
        val unprefixedPs2 = DriveFileMetadata(
            id = "drive_ps2_raw",
            name = "SCUS-97399.zip",
            appProperties = mapOf("titleId" to "SCUS-97399")
        )
        assertNull(DriveFileMapper.toRemoteSaveGame(unprefixedPs2, ConsolePlatform.PS2))
    }
}
