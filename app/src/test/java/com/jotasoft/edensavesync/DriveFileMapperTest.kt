package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.cloud.DriveSaveTransferClient
import com.jotasoft.edensavesync.data.cloud.model.DriveFileMetadata
import com.jotasoft.edensavesync.data.mapper.DriveFileMapper
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test
    fun toRemoteSaveGame_mapsPs1MemcardAndSaveStateIds_andRejectsThemForSwitch() {
        val ps1CardMeta = DriveFileMetadata(
            id = "drive_ps1_mc",
            name = "MEMCARD_PSXLAB_CARD1.zip",
            appProperties = mapOf(
                "titleId" to "MEMCARD_PSXLAB_CARD1",
                "gameName" to "PS1 Memory Card (CARD1)",
                "lastModifiedMs" to "1700000000000",
                "totalSizeBytes" to "131072",
                "fileCount" to "1",
                "contentHash" to "ps1hash111111111",
                "sourceDeviceName" to "AYN Odin 2",
                "uploadedAtMs" to "1700000010000",
                "containedTitleIds" to "SLUS-00594,SCUS-94163"
            )
        )
        val ps1StateMeta = DriveFileMetadata(
            id = "drive_ps1_ss",
            name = "SSTATE_PSXLAB_1234567890ABCDEF.zip",
            appProperties = mapOf(
                "titleId" to "SSTATE_PSXLAB_1234567890ABCDEF",
                "gameName" to "Metal Gear Solid (Save States)",
                "lastModifiedMs" to "1700000020000",
                "totalSizeBytes" to "4194304",
                "fileCount" to "2",
                "contentHash" to "ps1hash222222222",
                "sourceDeviceName" to "Galaxy Z Fold 8",
                "uploadedAtMs" to "1700000030000",
                "containedTitleIds" to "SLUS-00594"
            )
        )

        val remoteCard = DriveFileMapper.toRemoteSaveGame(ps1CardMeta, ConsolePlatform.PS1)
        val remoteState = DriveFileMapper.toRemoteSaveGame(ps1StateMeta, ConsolePlatform.PS1)

        assertNotNull(remoteCard)
        assertEquals("MEMCARD_PSXLAB_CARD1", remoteCard?.titleId)
        assertEquals(ConsolePlatform.PS1, remoteCard?.console)
        assertEquals(listOf("SLUS-00594", "SCUS-94163"), remoteCard?.containedTitleIds)

        assertNotNull(remoteState)
        assertEquals("SSTATE_PSXLAB_1234567890ABCDEF", remoteState?.titleId)
        assertEquals(ConsolePlatform.PS1, remoteState?.console)
        assertEquals(listOf("SLUS-00594"), remoteState?.containedTitleIds)

        assertNull(DriveFileMapper.toRemoteSaveGame(ps1CardMeta, ConsolePlatform.SWITCH))
        assertNull(DriveFileMapper.toRemoteSaveGame(ps1StateMeta, ConsolePlatform.SWITCH_2))

        val unprefixedPs1 = DriveFileMetadata(
            id = "drive_ps1_raw",
            name = "SLUS-00594.zip",
            appProperties = mapOf("titleId" to "SLUS-00594")
        )
        assertNull(DriveFileMapper.toRemoteSaveGame(unprefixedPs1, ConsolePlatform.PS1))
    }

    @Test
    fun buildUploadMetadata_respectsGoogleDrive124ByteUtf8LimitForAllPs1CatalogTitles() {
        val ps1CatalogFile = listOf(
            File("src/main/assets/catalogs/ps1.json"),
            File("app/src/main/assets/catalogs/ps1.json")
        ).first { it.isFile }
        val catalogJson = JSONObject(ps1CatalogFile.readText(Charsets.UTF_8))

        val sampleSave = LocalSaveGame(
            titleId = "SSTATE_SLUS-00594",
            userProfileId = "",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 4_194_304L,
            fileCount = 2,
            contentHash = "0123456789abcdef",
            source = LocalSaveSource.ARMSX1,
            containedTitleIds = listOf("SLUS-00594")
        )

        var checked = 0
        catalogJson.keys().forEach { key ->
            if (key.startsWith("_")) return@forEach
            val baseName = catalogJson.getString(key)
            val meta = DriveSaveTransferClient.buildUploadMetadata(
                localSave = sampleSave,
                titleId = "SSTATE_$key",
                gameName = "$baseName (Save States)",
                deviceName = "🎮".repeat(40),
                nowMs = 1_700_000_005_000L,
                folderId = "folder_ps1",
                existingDriveFileId = null
            )
            val appProps = meta.getJSONObject("appProperties")
            appProps.keys().forEach { propKey ->
                val propValue = appProps.optString(propKey, "")
                val totalUtf8Bytes =
                    propKey.toByteArray(Charsets.UTF_8).size + propValue.toByteArray(Charsets.UTF_8).size
                assertTrue(
                    "appProperty '$propKey' for $key exceeded 124 UTF-8 bytes ($totalUtf8Bytes): $propValue",
                    totalUtf8Bytes <= DriveSaveTransferClient.DRIVE_APP_PROPERTY_MAX_UTF8_BYTES
                )
            }
            checked++
        }
        assertTrue("Expected PS1 catalog entries to be validated", checked > 10_000)
    }

    @Test
    fun toRemoteSaveGame_mapsPs3SaveDataAndSaveStateIds_andValidatesPs3CatalogMetadata() {
        val ps3SaveMeta = DriveFileMetadata(
            id = "drive_ps3_save",
            name = "SAVEDATA_BLUS30732.zip",
            appProperties = mapOf(
                "titleId" to "SAVEDATA_BLUS30732",
                "gameName" to "Portal 2",
                "lastModifiedMs" to "1700000000000",
                "totalSizeBytes" to "65536",
                "fileCount" to "4",
                "contentHash" to "ps3hash111111111",
                "sourceDeviceName" to "AYN Odin 2",
                "uploadedAtMs" to "1700000010000"
            )
        )
        val ps3StateMeta = DriveFileMetadata(
            id = "drive_ps3_ss",
            name = "SSTATE_BCUS98111.zip",
            appProperties = mapOf(
                "titleId" to "SSTATE_BCUS98111",
                "gameName" to "God of War III (Save States)",
                "lastModifiedMs" to "1700000020000",
                "totalSizeBytes" to "104857600",
                "fileCount" to "2",
                "contentHash" to "ps3hash222222222",
                "sourceDeviceName" to "Galaxy Z Fold 8",
                "uploadedAtMs" to "1700000030000"
            )
        )

        val remoteSave = DriveFileMapper.toRemoteSaveGame(ps3SaveMeta, ConsolePlatform.PS3)
        val remoteState = DriveFileMapper.toRemoteSaveGame(ps3StateMeta, ConsolePlatform.PS3)
        assertNotNull(remoteSave)
        assertEquals("SAVEDATA_BLUS30732", remoteSave?.titleId)
        assertEquals(ConsolePlatform.PS3, remoteSave?.console)
        assertNotNull(remoteState)
        assertEquals("SSTATE_BCUS98111", remoteState?.titleId)
        assertEquals(ConsolePlatform.PS3, remoteState?.console)

        assertNull(DriveFileMapper.toRemoteSaveGame(ps3SaveMeta, ConsolePlatform.SWITCH))
        assertNull(DriveFileMapper.toRemoteSaveGame(ps3SaveMeta, ConsolePlatform.PS2))
        assertNull(DriveFileMapper.toRemoteSaveGame(ps3StateMeta, ConsolePlatform.SWITCH_2))
        assertNull(
            DriveFileMapper.toRemoteSaveGame(
                DriveFileMetadata(id = "raw", name = "BLUS30732.zip", appProperties = mapOf("titleId" to "BLUS30732")),
                ConsolePlatform.PS3
            )
        )

        val ps3CatalogFile = listOf(
            File("src/main/assets/catalogs/ps3.json"),
            File("app/src/main/assets/catalogs/ps3.json")
        ).first { it.isFile }
        val catalogJson = JSONObject(ps3CatalogFile.readText(Charsets.UTF_8))
        val sampleSave = LocalSaveGame(
            titleId = "SSTATE_BLUS30732",
            userProfileId = "00000001",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 10_000_000L,
            fileCount = 2,
            contentHash = "0123456789abcdef",
            source = LocalSaveSource.ARMSX3
        )
        var checked = 0
        catalogJson.keys().forEach { key ->
            if (key.startsWith("_")) return@forEach
            val baseName = catalogJson.getString(key)
            val meta = DriveSaveTransferClient.buildUploadMetadata(
                localSave = sampleSave,
                titleId = "SSTATE_$key",
                gameName = "$baseName (Save States)",
                deviceName = "🎮".repeat(40),
                nowMs = 1_700_000_005_000L,
                folderId = "folder_ps3",
                existingDriveFileId = null
            )
            val appProps = meta.getJSONObject("appProperties")
            appProps.keys().forEach { propKey ->
                val propValue = appProps.optString(propKey, "")
                val totalUtf8Bytes =
                    propKey.toByteArray(Charsets.UTF_8).size + propValue.toByteArray(Charsets.UTF_8).size
                assertTrue(
                    "appProperty '$propKey' for $key exceeded 124 UTF-8 bytes ($totalUtf8Bytes): $propValue",
                    totalUtf8Bytes <= DriveSaveTransferClient.DRIVE_APP_PROPERTY_MAX_UTF8_BYTES
                )
            }
            checked++
        }
        assertTrue("Expected PS3 catalog entries to be validated", checked > 5_000)
    }

    @Test
    fun buildUploadMetadata_respectsGoogleDrive124ByteUtf8LimitForAllPs2CatalogTitlesAndPatchClearsContainedIds() {
        val ps2CatalogFile = listOf(
            File("src/main/assets/catalogs/ps2.json"),
            File("app/src/main/assets/catalogs/ps2.json")
        ).first { it.isFile }
        val catalogJson = JSONObject(ps2CatalogFile.readText(Charsets.UTF_8))

        val sampleSave = LocalSaveGame(
            titleId = "SSTATE_SCAJ-20188",
            userProfileId = "",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 10_485_760L,
            fileCount = 2,
            contentHash = "0123456789abcdef",
            source = LocalSaveSource.ARMSX2,
            containedTitleIds = emptyList()
        )

        var checked = 0
        catalogJson.keys().forEach { key ->
            if (key.startsWith("_")) return@forEach
            val baseName = catalogJson.getString(key)
            for (suffix in listOf(" (Save States)", " (Memory Card)")) {
                val meta = DriveSaveTransferClient.buildUploadMetadata(
                    localSave = sampleSave,
                    titleId = "SSTATE_$key",
                    gameName = "$baseName$suffix",
                    deviceName = "🎮".repeat(40),
                    nowMs = 1_700_000_005_000L,
                    folderId = "folder_ps2",
                    existingDriveFileId = null
                )
                val appProps = meta.getJSONObject("appProperties")
                appProps.keys().forEach { propKey ->
                    val propValue = appProps.optString(propKey, "")
                    val totalUtf8Bytes =
                        propKey.toByteArray(Charsets.UTF_8).size + propValue.toByteArray(Charsets.UTF_8).size
                    assertTrue(
                        "appProperty '$propKey' for $key exceeded 124 UTF-8 bytes ($totalUtf8Bytes): $propValue",
                        totalUtf8Bytes <= DriveSaveTransferClient.DRIVE_APP_PROPERTY_MAX_UTF8_BYTES
                    )
                }
                checked++
            }
        }
        assertTrue("Expected PS2 catalog entries to be validated", checked > 20_000)

        // En POST con containedTitleIds vacío se omite la clave
        val postMeta = DriveSaveTransferClient.buildUploadMetadata(
            localSave = sampleSave,
            titleId = "MEMCARD_MCD001",
            gameName = "PS2 Memory Card (MCD001)",
            deviceName = "Odin 2",
            nowMs = 1_700_000_005_000L,
            folderId = "folder_ps2",
            existingDriveFileId = null
        )
        assertFalse(postMeta.getJSONObject("appProperties").has("containedTitleIds"))

        // En PATCH con containedTitleIds vacío se envía JSONObject.NULL para borrar el valor antiguo en Drive
        val patchMeta = DriveSaveTransferClient.buildUploadMetadata(
            localSave = sampleSave,
            titleId = "MEMCARD_MCD001",
            gameName = "PS2 Memory Card (MCD001)",
            deviceName = "Odin 2",
            nowMs = 1_700_000_005_000L,
            folderId = "",
            existingDriveFileId = "existing_drive_id"
        )
        val patchAppProps = patchMeta.getJSONObject("appProperties")
        assertTrue(patchAppProps.has("containedTitleIds"))
        assertTrue(patchAppProps.isNull("containedTitleIds"))
    }
}
