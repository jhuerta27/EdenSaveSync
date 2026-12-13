package com.jotasoft.edensavesync.data.storage.shizuku

import android.content.Context
import androidx.annotation.Keep
import java.io.File
import kotlin.system.exitProcess

/**
 * Servicio ejecutado dentro del proceso privilegiado de Shizuku (`shell`) para leer y escribir
 * carpetas de guardados restringidas dentro de `/storage/emulated/0/Android/data/`
 * (Peanuts Native, Banana Native, Asterwake y ARMSX2).
 */
@Keep
class ShizukuFileService : IShizukuFileService.Stub {

    @Keep
    constructor() : super()

    @Keep
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    override fun scanSavesJson(savesDirPath: String): String =
        ShizukuFileHelper.toJsonArray(ShizukuFileHelper.scanSaves(File(savesDirPath)))

    override fun scanSingleSaveJson(savesDirPath: String, titleId: String): String? =
        ShizukuFileHelper.scanSingleSave(File(savesDirPath), titleId)
            ?.let(ShizukuFileHelper::toJsonObject)
            ?.toString()

    override fun exportTitleSaveToZip(savesDirPath: String, titleId: String, targetZipPath: String): Boolean =
        ShizukuFileHelper.exportTitleSaveToZip(File(savesDirPath), titleId, File(targetZipPath))

    override fun importTitleSaveFromZip(savesDirPath: String, titleId: String, sourceZipPath: String): Boolean =
        ShizukuFileHelper.importTitleSaveFromZip(File(savesDirPath), titleId, File(sourceZipPath))

    override fun scanArmsX2SavesJson(armsX2FilesDirPath: String): String =
        ShizukuFileHelper.toJsonArray(ShizukuFileHelper.scanArmsX2Saves(File(armsX2FilesDirPath)))

    override fun scanSingleArmsX2SaveJson(armsX2FilesDirPath: String, titleId: String): String? =
        ShizukuFileHelper.scanSingleArmsX2Save(File(armsX2FilesDirPath), titleId)
            ?.let(ShizukuFileHelper::toJsonObject)
            ?.toString()

    override fun exportArmsX2SaveToZip(armsX2FilesDirPath: String, titleId: String, targetZipPath: String): Boolean =
        ShizukuFileHelper.exportArmsX2SaveToZip(File(armsX2FilesDirPath), titleId, File(targetZipPath))

    override fun importArmsX2SaveFromZip(armsX2FilesDirPath: String, titleId: String, sourceZipPath: String): Boolean =
        ShizukuFileHelper.importArmsX2SaveFromZip(File(armsX2FilesDirPath), titleId, File(sourceZipPath))
}
