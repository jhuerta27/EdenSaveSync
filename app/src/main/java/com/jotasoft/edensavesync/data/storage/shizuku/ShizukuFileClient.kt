package com.jotasoft.edensavesync.data.storage.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import com.jotasoft.edensavesync.R
import com.jotasoft.edensavesync.data.storage.ArmsX1SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX2SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.data.storage.EdenStorageManager
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY
}

@Singleton
class ShizukuFileClient @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_PEANUTS_URI = "shizuku://dev.nxnative.android.peanuts/files/saves"
        const val PEANUTS_SAVES_PATH = "/storage/emulated/0/Android/data/dev.nxnative.android.peanuts/files/saves"
        const val SHIZUKU_BANANA_URI = "shizuku://dev.bananative.android/files/saves"
        const val BANANA_SAVES_PATH = "/storage/emulated/0/Android/data/dev.bananative.android/files/saves"
        const val SHIZUKU_ASTERWAKE_URI = "shizuku://dev.asterwake.android/files/saves"
        const val ASTERWAKE_SAVES_PATH = "/storage/emulated/0/Android/data/dev.asterwake.android/files/saves"
        const val SHIZUKU_ARMSX1_URI = "shizuku://com.nanodata.armsx/files"
        const val ARMSX1_FILES_PATH = "/storage/emulated/0/Android/data/com.nanodata.armsx/files"
        const val SHIZUKU_ARMSX2_URI = "shizuku://come.nanodata.armsx2/files"
        const val ARMSX2_FILES_PATH = "/storage/emulated/0/Android/data/come.nanodata.armsx2/files"
        const val SHIZUKU_ARMSX3_URI = "shizuku://com.armsx3/files"
        const val ARMSX3_FILES_PATH = "/storage/emulated/0/Android/data/com.armsx3/files"
        const val SHIZUKU_ARMSX3_PLAY_URI = "shizuku://com.armsx3.play/files"
        const val ARMSX3_PLAY_FILES_PATH = "/storage/emulated/0/Android/data/com.armsx3.play/files"
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 202612
        private const val SERVICE_BIND_TIMEOUT_MS = 10_000L
        private const val MIN_VALID_ZIP_BYTES = 22L

        fun isShizukuUri(uri: Uri?): Boolean =
            uri?.scheme.equals("shizuku", ignoreCase = true)

        fun supportsShizuku(source: LocalSaveSource): Boolean =
            source == LocalSaveSource.PEANUTS_NATIVE ||
                source == LocalSaveSource.BANANA_NATIVE ||
                source == LocalSaveSource.ASTERWAKE ||
                source == LocalSaveSource.ARMSX1 ||
                source == LocalSaveSource.ARMSX2 ||
                source == LocalSaveSource.ARMSX3

        fun shizukuUriFor(source: LocalSaveSource): String = when (source) {
            LocalSaveSource.PEANUTS_NATIVE -> SHIZUKU_PEANUTS_URI
            LocalSaveSource.BANANA_NATIVE -> SHIZUKU_BANANA_URI
            LocalSaveSource.ASTERWAKE -> SHIZUKU_ASTERWAKE_URI
            LocalSaveSource.ARMSX1 -> SHIZUKU_ARMSX1_URI
            LocalSaveSource.ARMSX2 -> SHIZUKU_ARMSX2_URI
            LocalSaveSource.ARMSX3 -> SHIZUKU_ARMSX3_URI
            LocalSaveSource.EDEN -> error("Eden no utiliza Shizuku")
        }

        fun savesPathFor(source: LocalSaveSource, uri: Uri? = null): String =
            savesPathForHost(source, uri?.host)

        fun savesPathForHost(source: LocalSaveSource, host: String?): String = when (source) {
            LocalSaveSource.PEANUTS_NATIVE -> PEANUTS_SAVES_PATH
            LocalSaveSource.BANANA_NATIVE -> BANANA_SAVES_PATH
            LocalSaveSource.ASTERWAKE -> ASTERWAKE_SAVES_PATH
            LocalSaveSource.ARMSX1 -> ARMSX1_FILES_PATH
            LocalSaveSource.ARMSX2 -> ARMSX2_FILES_PATH
            LocalSaveSource.ARMSX3 -> if (host.equals("com.armsx3.play", ignoreCase = true)) {
                ARMSX3_PLAY_FILES_PATH
            } else {
                ARMSX3_FILES_PATH
            }
            LocalSaveSource.EDEN -> error("Eden no utiliza Shizuku")
        }
    }

    fun resolveShizukuUriFor(source: LocalSaveSource): String {
        if (source == LocalSaveSource.ARMSX3) {
            val installedPkg = EdenStorageManager.ARMSX3_PACKAGES.firstOrNull { pkg ->
                runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
            }
            if (installedPkg == "com.armsx3.play") {
                return SHIZUKU_ARMSX3_PLAY_URI
            }
        }
        return shizukuUriFor(source)
    }

    private val bindMutex = Mutex()
    @Volatile
    private var cachedService: IShizukuFileService? = null
    @Volatile
    private var cachedConnection: ServiceConnection? = null
    @Volatile
    private var cachedArgs: Shizuku.UserServiceArgs? = null
    @Volatile
    private var activePermissionListener: Shizuku.OnRequestPermissionResultListener? = null

    fun checkStatus(): ShizukuStatus {
        val installed = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        }.isSuccess
        if (!installed) return ShizukuStatus.NOT_INSTALLED
        if (!Shizuku.pingBinder()) return ShizukuStatus.NOT_RUNNING
        return if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ShizukuStatus.READY
        } else {
            ShizukuStatus.PERMISSION_REQUIRED
        }
    }

    /**
     * Solicita permiso de Shizuku y devuelve una función para cancelar/desregistrar el listener
     * (p. ej. en `Activity.onDestroy`) evitando retener referencias fuertes a la Activity.
     */
    fun requestPermission(onResult: (Boolean) -> Unit): () -> Unit {
        clearPermissionListener()
        if (!Shizuku.pingBinder()) {
            onResult(false)
            return {}
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            onResult(true)
            return {}
        }
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                    clearPermissionListener()
                    onResult(grantResult == PackageManager.PERMISSION_GRANTED)
                }
            }
        }
        activePermissionListener = listener
        Shizuku.addRequestPermissionResultListener(listener)
        Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        return ::clearPermissionListener
    }

    fun clearPermissionListener() {
        activePermissionListener?.let { listener ->
            runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
            activePermissionListener = null
        }
    }

    suspend fun scanLocalSaves(
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE,
        treeUri: Uri? = null
    ): List<LocalSaveGame> = withContext(Dispatchers.IO) {
        val savesPath = savesPathFor(source, treeUri)
        val raw = withService { service ->
            when (source) {
                LocalSaveSource.ARMSX1 -> service.scanArmsX1SavesJson(savesPath)
                LocalSaveSource.ARMSX2 -> service.scanArmsX2SavesJson(savesPath)
                LocalSaveSource.ARMSX3 -> service.scanArmsX3SavesJson(savesPath)
                else -> service.scanSavesJson(savesPath)
            }
        }
        ShizukuFileHelper.fromJsonArray(raw, source)
    }

    suspend fun scanSingleSave(
        titleId: String,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE,
        treeUri: Uri? = null
    ): LocalSaveGame? = withContext(Dispatchers.IO) {
        val savesPath = savesPathFor(source, treeUri)
        val raw = withService { service ->
            when (source) {
                LocalSaveSource.ARMSX1 -> service.scanSingleArmsX1SaveJson(savesPath, titleId)
                LocalSaveSource.ARMSX2 -> service.scanSingleArmsX2SaveJson(savesPath, titleId)
                LocalSaveSource.ARMSX3 -> service.scanSingleArmsX3SaveJson(savesPath, titleId)
                else -> service.scanSingleSaveJson(savesPath, titleId)
            }
        } ?: return@withContext null
        ShizukuFileHelper.fromJsonObject(JSONObject(raw), source)
    }

    suspend fun exportSaveToZip(
        titleId: String,
        destZipFile: File,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE,
        treeUri: Uri? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val savesPath = savesPathFor(source, treeUri)
        val transferZip = createTransferZipFile("export_${source.name.lowercase()}_${titleId}_${System.currentTimeMillis()}.zip")
        try {
            val exported = withService { service ->
                when (source) {
                    LocalSaveSource.ARMSX1 -> service.exportArmsX1SaveToZip(savesPath, titleId, transferZip.absolutePath)
                    LocalSaveSource.ARMSX2 -> service.exportArmsX2SaveToZip(savesPath, titleId, transferZip.absolutePath)
                    LocalSaveSource.ARMSX3 -> service.exportArmsX3SaveToZip(savesPath, titleId, transferZip.absolutePath)
                    else -> service.exportTitleSaveToZip(savesPath, titleId, transferZip.absolutePath)
                }
            }
            if (!exported || !transferZip.exists() || transferZip.length() <= MIN_VALID_ZIP_BYTES) {
                return@withContext false
            }
            destZipFile.parentFile?.mkdirs()
            transferZip.copyTo(destZipFile, overwrite = true)
            true
        } finally {
            if (transferZip.exists()) transferZip.delete()
        }
    }

    suspend fun importSaveFromZip(
        titleId: String,
        srcZipFile: File,
        source: LocalSaveSource = LocalSaveSource.PEANUTS_NATIVE,
        treeUri: Uri? = null,
        onBackupExported: (File) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val isValidZip = when (source) {
            LocalSaveSource.ARMSX1 -> ArmsX1SaveLayout.validateZipFile(zipFile = srcZipFile, titleId = titleId)
            LocalSaveSource.ARMSX2 -> ArmsX2SaveLayout.validateZipFile(
                zipFile = srcZipFile,
                titleId = titleId,
                isArmsX2 = true
            )
            LocalSaveSource.ARMSX3 -> ArmsX3SaveLayout.validateZipFile(zipFile = srcZipFile, titleId = titleId)
            else -> ArmsX2SaveLayout.validateZipFile(
                zipFile = srcZipFile,
                titleId = titleId,
                isArmsX2 = false
            )
        }
        if (!isValidZip) {
            return@withContext false
        }
        val savesPath = savesPathFor(source, treeUri)

        // Crear respaldo previo si existía una partida en la carpeta destino
        val backupTransferZip = createTransferZipFile("backup_${source.name.lowercase()}_${titleId}_${System.currentTimeMillis()}.zip")
        try {
            val hadExisting = runCatching {
                withService { service ->
                    when (source) {
                        LocalSaveSource.ARMSX1 ->
                            service.exportArmsX1SaveToZip(savesPath, titleId, backupTransferZip.absolutePath)
                        LocalSaveSource.ARMSX2 ->
                            service.exportArmsX2SaveToZip(savesPath, titleId, backupTransferZip.absolutePath)
                        LocalSaveSource.ARMSX3 ->
                            service.exportArmsX3SaveToZip(savesPath, titleId, backupTransferZip.absolutePath)
                        else ->
                            service.exportTitleSaveToZip(savesPath, titleId, backupTransferZip.absolutePath)
                    }
                }
            }.getOrDefault(false)
            if (hadExisting && backupTransferZip.exists() && backupTransferZip.length() > MIN_VALID_ZIP_BYTES) {
                onBackupExported(backupTransferZip)
            }
        } finally {
            if (backupTransferZip.exists()) backupTransferZip.delete()
        }

        val importTransferZip = createTransferZipFile("import_${source.name.lowercase()}_${titleId}_${System.currentTimeMillis()}.zip")
        try {
            srcZipFile.copyTo(importTransferZip, overwrite = true)
            try {
                withService { service ->
                    when (source) {
                        LocalSaveSource.ARMSX1 ->
                            service.importArmsX1SaveFromZip(savesPath, titleId, importTransferZip.absolutePath)
                        LocalSaveSource.ARMSX2 ->
                            service.importArmsX2SaveFromZip(savesPath, titleId, importTransferZip.absolutePath)
                        LocalSaveSource.ARMSX3 ->
                            service.importArmsX3SaveFromZip(savesPath, titleId, importTransferZip.absolutePath)
                        else ->
                            service.importTitleSaveFromZip(savesPath, titleId, importTransferZip.absolutePath)
                    }
                }
            } catch (e: SecurityException) {
                if (source == LocalSaveSource.ARMSX3 &&
                    e.message?.contains(ShizukuFileHelper.ARMSX3_READONLY_PERMISSION_MARKER) == true
                ) {
                    throw IllegalStateException(
                        context.getString(R.string.msg_armsx3_shizuku_readonly),
                        e
                    )
                }
                throw e
            }
        } finally {
            if (importTransferZip.exists()) importTransferZip.delete()
        }
    }

    // Zona de intercambio accesible tanto por nuestra app como por el proceso shell de Shizuku
    private fun createTransferZipFile(fileName: String): File {
        val baseDir = context.externalCacheDir
            ?: throw IllegalStateException(context.getString(R.string.msg_shizuku_external_cache_unavailable))
        val transferDir = File(baseDir, "shizuku_transfer").apply { mkdirs() }
        return File(transferDir, fileName)
    }

    private suspend fun <T> withService(block: (IShizukuFileService) -> T): T =
        try {
            block(getOrBindService())
        } catch (e: RemoteException) {
            if (e is DeadObjectException || cachedService != null) {
                invalidateCachedService()
                block(getOrBindService())
            } else {
                throw e
            }
        }

    private suspend fun invalidateCachedService() = bindMutex.withLock {
        val oldConn = cachedConnection
        val oldArgs = cachedArgs
        cachedService = null
        cachedConnection = null
        cachedArgs = null
        if (oldConn != null && oldArgs != null) {
            runCatching { Shizuku.unbindUserService(oldArgs, oldConn, true) }
        }
    }

    private suspend fun getOrBindService(): IShizukuFileService = bindMutex.withLock {
        val existing = cachedService
        if (existing != null && existing.asBinder().isBinderAlive) {
            return@withLock existing
        }

        when (checkStatus()) {
            ShizukuStatus.NOT_INSTALLED ->
                throw IllegalStateException(context.getString(R.string.msg_shizuku_not_installed))
            ShizukuStatus.NOT_RUNNING ->
                throw IllegalStateException(context.getString(R.string.msg_shizuku_not_running))
            ShizukuStatus.PERMISSION_REQUIRED ->
                throw IllegalStateException(context.getString(R.string.msg_shizuku_permission_required))
            ShizukuStatus.READY -> Unit
        }

        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuFileService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_files")
            .debuggable(false)
            .version(6)

        withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        if (!cont.isActive) {
                            runCatching { Shizuku.unbindUserService(args, this, true) }
                            return
                        }
                        if (binder != null && binder.pingBinder()) {
                            val iface = IShizukuFileService.Stub.asInterface(binder)
                            cachedService = iface
                            cachedConnection = this
                            cachedArgs = args
                            cont.resume(iface)
                        } else {
                            runCatching { Shizuku.unbindUserService(args, this, true) }
                            cont.resumeWithException(
                                IllegalStateException(context.getString(R.string.msg_shizuku_bind_failed))
                            )
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (cachedConnection === this) {
                            cachedService = null
                            cachedConnection = null
                            cachedArgs = null
                        }
                    }
                }
                cont.invokeOnCancellation {
                    runCatching { Shizuku.unbindUserService(args, connection, true) }
                }
                Shizuku.bindUserService(args, connection)
            }
        } ?: throw IllegalStateException(context.getString(R.string.msg_shizuku_bind_failed))
    }
}
