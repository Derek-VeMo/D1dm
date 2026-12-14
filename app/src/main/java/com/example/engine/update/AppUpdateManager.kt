package com.example.engine.update

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.security.MessageDigest
import com.example.BuildConfig
import com.example.core.storage.StorageCleanupManager
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppUpdateInfo
import com.example.domain.model.AppUpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class AppUpdateManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val storageCleanupManager: StorageCleanupManager? = null,
    private val settingsRepository: SettingsRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val _installEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val installEvents: SharedFlow<String> = _installEvents.asSharedFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    private val updatesDir: File
        get() = File(context.cacheDir, "updates")

    fun cleanupOldApks() {
        val keepPendingUpdate = _state.value is AppUpdateState.Downloading ||
            _state.value is AppUpdateState.ReadyToInstall
        scope.launch {
            if (storageCleanupManager != null) {
                runCatching {
                    storageCleanupManager.runStartupMaintenance(keepActiveUpdateApk = keepPendingUpdate)
                }
            } else if (!keepPendingUpdate) {
                runCatching {
                    updatesDir.listFiles()?.forEach { it.delete() }
                }
            }
        }
    }

    fun checkForUpdates(manual: Boolean = false) {
        val current = _state.value
        if (current is AppUpdateState.Downloading || current is AppUpdateState.Checking) return
        if (checkJob?.isActive == true) return

        checkJob = scope.launch {
            if (manual) {
                _state.value = AppUpdateState.Checking
            }
            val result = runCatching { fetchLatestUpdateInfo() }
            result.fold(
                onSuccess = { (remote, diagnostic) ->
                    if (remote == null) {
                        _state.value = if (manual) {
                            AppUpdateState.Error(
                                diagnostic
                                    ?: "No se encontró ninguna versión publicada en GitHub para ${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}."
                            )
                        } else {
                            AppUpdateState.Idle
                        }
                        return@launch
                    }

                    if (isUpdateNewer(remote)) {
                        _state.value = AppUpdateState.Available(info = remote, showDialog = true)
                    } else {
                        // Already on latest version — ensure no stale update APKs remain on disk
                        cleanupOldApks()
                        _state.value = if (manual) {
                            AppUpdateState.UpToDate(
                                currentVersionName = BuildConfig.VERSION_NAME,
                                currentBuildSha = BuildConfig.BUILD_SHA
                            )
                        } else {
                            AppUpdateState.Idle
                        }
                    }
                },
                onFailure = { error ->
                    _state.value = if (manual) {
                        AppUpdateState.Error(
                            error.message ?: "No se pudo comprobar si hay actualizaciones."
                        )
                    } else {
                        AppUpdateState.Idle
                    }
                }
            )
        }
    }

    fun showUpdateDialog() {
        when (val current = _state.value) {
            is AppUpdateState.Available -> _state.value = current.copy(showDialog = true)
            is AppUpdateState.ReadyToInstall -> _state.value = current.copy(showDialog = true)
            else -> Unit
        }
    }

    fun dismissDialog() {
        when (val current = _state.value) {
            is AppUpdateState.Available -> _state.value = current.copy(showDialog = false)
            is AppUpdateState.ReadyToInstall -> _state.value = current.copy(showDialog = false)
            is AppUpdateState.Error -> {
                if (current.info != null) {
                    _state.value = AppUpdateState.Available(info = current.info, showDialog = false)
                } else {
                    _state.value = AppUpdateState.Idle
                }
            }
            is AppUpdateState.UpToDate -> _state.value = AppUpdateState.Idle
            else -> Unit
        }
    }

    fun startDownloadAndInstall(info: AppUpdateInfo) {
        if (downloadJob?.isActive == true) return

        downloadJob = scope.launch {
            _state.value = AppUpdateState.Downloading(
                info = info,
                downloadedBytes = 0L,
                totalBytes = -1L,
                progress = 0f
            )

            val result = runCatching { downloadApkFile(info) }
            result.fold(
                onSuccess = { apkFile ->
                    val compatibility = verifyDownloadedApkCompatibility(apkFile)
                    if (compatibility.fatalError != null) {
                        apkFile.delete()
                        _state.value = AppUpdateState.Error(
                            message = compatibility.fatalError,
                            info = info
                        )
                        return@fold
                    }

                    val canInstall = canRequestPackageInstalls()
                    val hasSigConflict = compatibility.signatureMismatch
                    _state.value = AppUpdateState.ReadyToInstall(
                        info = info,
                        apkFilePath = apkFile.absolutePath,
                        needsInstallPermission = !canInstall,
                        showDialog = true,
                        signatureConflict = hasSigConflict
                    )
                    if (canInstall && !hasSigConflict) {
                        _installEvents.tryEmit(apkFile.absolutePath)
                    }
                },
                onFailure = { error ->
                    _state.value = AppUpdateState.Error(
                        message = error.message ?: "Error al descargar la actualización.",
                        info = info
                    )
                }
            )
        }
    }

    fun onHostResumed() {
        val current = _state.value
        if (current is AppUpdateState.ReadyToInstall && current.needsInstallPermission) {
            if (canRequestPackageInstalls()) {
                _state.value = current.copy(needsInstallPermission = false)
                if (!current.signatureConflict) {
                    _installEvents.tryEmit(current.apkFilePath)
                }
            }
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallIntent(apkFilePath: String): Intent {
        val apkFile = File(apkFilePath)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun buildAppDetailsSettingsIntent(): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun exportUpdateApkToDownloads() {
        val current = _state.value as? AppUpdateState.ReadyToInstall ?: return
        val sourceFile = File(current.apkFilePath)
        if (!sourceFile.exists()) return

        scope.launch {
            val safeVer = current.info.versionName.removePrefix("v").replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val fileName = "D1dm-v$safeVer.apk"
            val savedLabel = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/D1dm")
                        put(MediaStore.Downloads.SIZE, sourceFile.length())
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("No se pudo crear el archivo en Descargas.")
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(sourceFile).use { input -> input.copyTo(out, 64 * 1024) }
                    } ?: throw IllegalStateException("No se pudo escribir el APK en Descargas.")
                    val finishValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, finishValues, null, null)
                    "Descargas/D1dm/$fileName"
                } else {
                    val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: updatesDir
                    dir.mkdirs()
                    val dest = File(dir, fileName)
                    sourceFile.copyTo(dest, overwrite = true)
                    dest.absolutePath
                }
            }.getOrNull()

            if (!savedLabel.isNullOrBlank()) {
                val latest = _state.value
                if (latest is AppUpdateState.ReadyToInstall) {
                    _state.value = latest.copy(savedToDownloadsLabel = savedLabel)
                }
            }
        }
    }

    private data class ApkCompatibilityCheck(
        val signatureMismatch: Boolean = false,
        val fatalError: String? = null
    )

    private fun verifyDownloadedApkCompatibility(apkFile: File): ApkCompatibilityCheck {
        return runCatching {
            val pm = context.packageManager ?: return ApkCompatibilityCheck()
            val archiveInfo = getPackageArchiveInfoCompat(pm, apkFile.absolutePath)
                ?: return ApkCompatibilityCheck()

            if (archiveInfo.packageName != context.packageName) {
                return ApkCompatibilityCheck(
                    fatalError = "El APK descargado (${archiveInfo.packageName}) no coincide con el identificador de D1dm (${context.packageName})."
                )
            }

            val installedInfo = getInstalledPackageInfoCompat(pm, context.packageName)
            if (installedInfo != null) {
                val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
                val installedCode = PackageInfoCompat.getLongVersionCode(installedInfo)
                if (archiveCode > 0L && installedCode > 0L && archiveCode < installedCode) {
                    return ApkCompatibilityCheck(
                        fatalError = "No se puede instalar una compilación anterior (#$archiveCode) sobre la instalada (#$installedCode)."
                    )
                }

                val installedCerts = extractCertSha256Set(installedInfo)
                val archiveCerts = extractCertSha256Set(archiveInfo)
                if (!hasMatchingSigningCertificate(installedCerts, archiveCerts)) {
                    return ApkCompatibilityCheck(signatureMismatch = true)
                }
            }
            ApkCompatibilityCheck()
        }.getOrDefault(ApkCompatibilityCheck())
    }

    @Suppress("DEPRECATION")
    private fun getPackageArchiveInfoCompat(pm: PackageManager, path: String): PackageInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(path, flags)
            }
            if (info != null && extractCertSha256Set(info).isNotEmpty()) return info
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong()))
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfoCompat(pm: PackageManager, pkg: String): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
                } else {
                    pm.getPackageInfo(pkg, flags)
                }
                if (extractCertSha256Set(info).isNotEmpty()) return@runCatching info
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong()))
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun extractCertSha256Set(info: PackageInfo): Set<String> {
        val result = linkedSetOf<String>()
        val md = MessageDigest.getInstance("SHA-256")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.let { sInfo ->
                val signers = if (sInfo.hasMultipleSigners()) sInfo.apkContentsSigners else sInfo.signingCertificateHistory
                signers?.forEach { sig ->
                    result += md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
                }
            }
        }
        if (result.isEmpty()) {
            info.signatures?.forEach { sig ->
                result += md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }
        return result
    }

    private suspend fun fetchLatestUpdateInfo(): Pair<AppUpdateInfo?, String?> {
        val token = settingsRepository?.settings?.firstOrNull()?.githubToken?.trim().orEmpty()
        var lastHttpCode: Int? = null

        // 1. Try direct version.json from latest release download
        val versionJsonUrl =
            "https://github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest/download/version.json"

        val versionReqBuilder = Request.Builder()
            .url(versionJsonUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", "D1dm-Updater/${BuildConfig.VERSION_NAME}")
        if (token.isNotBlank()) {
            versionReqBuilder.header("Authorization", "Bearer $token")
        }

        runCatching {
            okHttpClient.newCall(versionReqBuilder.build()).execute().use { response ->
                lastHttpCode = response.code
                if (response.isSuccessful) {
                    val bodyStr = response.body?.string().orEmpty()
                    if (bodyStr.isNotBlank()) {
                        parseVersionJson(bodyStr)?.let { return Pair(it, null) }
                    }
                }
            }
        }

        // 2. Try GitHub Releases API: /releases/latest
        val apiUrl =
            "https://api.github.com/repos/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest"
        val apiReqBuilder = Request.Builder()
            .url(apiUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "D1dm-Updater/${BuildConfig.VERSION_NAME}")
        if (token.isNotBlank()) {
            apiReqBuilder.header("Authorization", "Bearer $token")
        }

        runCatching {
            okHttpClient.newCall(apiReqBuilder.build()).execute().use { response ->
                lastHttpCode = response.code
                if (response.isSuccessful) {
                    val bodyStr = response.body?.string().orEmpty()
                    if (bodyStr.isNotBlank()) {
                        parseGitHubReleaseApi(bodyStr)?.let { return Pair(it, null) }
                    }
                }
            }
        }

        // 3. Fallback: try list of all releases: /releases
        val listUrl =
            "https://api.github.com/repos/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases?per_page=5"
        val listReqBuilder = Request.Builder()
            .url(listUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "D1dm-Updater/${BuildConfig.VERSION_NAME}")
        if (token.isNotBlank()) {
            listReqBuilder.header("Authorization", "Bearer $token")
        }

        runCatching {
            okHttpClient.newCall(listReqBuilder.build()).execute().use { response ->
                lastHttpCode = response.code
                if (response.isSuccessful) {
                    val bodyStr = response.body?.string().orEmpty()
                    if (bodyStr.isNotBlank()) {
                        parseGitHubReleasesList(bodyStr)?.let { return Pair(it, null) }
                    }
                }
            }
        }

        val diagnostic = when (lastHttpCode) {
            404 -> "No se encontró ningún release en GitHub (Error 404). Si el repositorio '${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}' es privado en GitHub, hazlo Público en GitHub (Settings > Danger Zone > Change visibility) para actualizar sin claves, o ingresa un Personal Access Token abajo."
            403 -> "Acceso denegado o límite de GitHub alcanzado (Error 403). Si el repositorio es privado, configura un Token de GitHub en Ajustes."
            else -> "No se encontró ninguna versión publicada en GitHub para ${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}."
        }
        return Pair(null, diagnostic)
    }

    private suspend fun downloadApkFile(info: AppUpdateInfo): File {
        val token = settingsRepository?.settings?.firstOrNull()?.githubToken?.trim().orEmpty()
        updatesDir.mkdirs()
        // Remove any previous or duplicate update APKs/temp packages before downloading
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
        context.externalCacheDir?.let { File(it, "updates") }?.listFiles()?.forEach { it.deleteRecursively() }
        val tmpFile = File(updatesDir, "d1dm-update.apk.tmp")
        val targetFile = File(updatesDir, "d1dm-update.apk")

        val reqBuilder = Request.Builder()
            .url(info.apkUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", "D1dm-Updater/${BuildConfig.VERSION_NAME}")
        if (token.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
            reqBuilder.header("Accept", "application/octet-stream")
        }

        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Error HTTP ${response.code} al descargar el APK.")
            }
            val body = response.body ?: throw IllegalStateException("Respuesta vacía del servidor.")
            val totalBytes = body.contentLength()
            var downloaded = 0L
            var lastEmitTime = 0L

            body.byteStream().use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime >= 100L) {
                            lastEmitTime = now
                            val progress = if (totalBytes > 0L) {
                                (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            _state.value = AppUpdateState.Downloading(
                                info = info,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                progress = progress
                            )
                        }
                    }
                    output.flush()
                }
            }
        }

        if (!isValidApkFile(tmpFile)) {
            tmpFile.delete()
            throw IllegalStateException("El archivo descargado no es un APK válido.")
        }

        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }
        return targetFile
    }

    private fun isValidApkFile(file: File): Boolean {
        if (!file.exists() || file.length() < 100_000L) return false
        val header = ByteArray(2)
        return runCatching {
            FileInputStream(file).use { it.read(header) == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() }
        }.getOrDefault(false)
    }

    companion object {
        internal fun parseVersionJson(rawJson: String): AppUpdateInfo? {
            return runCatching {
                val json = Json.parseToJsonElement(rawJson).jsonObject
                val versionCode = json["versionCode"]?.jsonPrimitive?.intOrNull ?: 1
                val versionName = json["versionName"]?.jsonPrimitive?.contentOrNull ?: "1.0"
                val shortSha = json["shortSha"]?.jsonPrimitive?.contentOrNull ?: ""
                val commitMessage = json["commitMessage"]?.jsonPrimitive?.contentOrNull ?: ""
                val apkUrl = json["apkUrl"]?.jsonPrimitive?.contentOrNull
                    ?: "https://github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest/download/app-debug.apk"
                AppUpdateInfo(
                    versionCode = versionCode,
                    versionName = versionName,
                    shortSha = shortSha,
                    commitMessage = commitMessage,
                    apkUrl = apkUrl
                )
            }.getOrNull()
        }

        internal fun parseGitHubReleaseApi(rawJson: String): AppUpdateInfo? {
            return runCatching {
                val json = Json.parseToJsonElement(rawJson).jsonObject
                val assets = json["assets"]?.jsonArray ?: return@runCatching null
                var apkUrl: String? = null
                for (element in assets) {
                    val asset = element.jsonObject
                    val name = asset["name"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull
                            ?: asset["url"]?.jsonPrimitive?.contentOrNull
                        break
                    }
                }
                if (apkUrl.isNullOrBlank()) return@runCatching null
                val tagName = json["tag_name"]?.jsonPrimitive?.contentOrNull ?: "1.0"
                val targetCommitish = (json["target_commitish"]?.jsonPrimitive?.contentOrNull ?: "").take(7)
                val body = (json["body"]?.jsonPrimitive?.contentOrNull ?: "").lineSequence().firstOrNull().orEmpty()
                val parsedCode = parseVersionCodeFromTag(tagName) ?: 2
                AppUpdateInfo(
                    versionCode = parsedCode,
                    versionName = tagName,
                    shortSha = targetCommitish,
                    commitMessage = body,
                    apkUrl = apkUrl
                )
            }.getOrNull()
        }

        internal fun parseGitHubReleasesList(rawJson: String): AppUpdateInfo? {
            return runCatching {
                val arr = Json.parseToJsonElement(rawJson).jsonArray
                for (elem in arr) {
                    val info = parseGitHubReleaseApi(elem.toString())
                    if (info != null) return info
                }
                null
            }.getOrNull()
        }

        private fun parseVersionCodeFromTag(tag: String): Int? {
            val digits = Regex("\\d+").findAll(tag).mapNotNull { it.value.toIntOrNull() }.toList()
            return when {
                digits.size >= 3 -> digits[0] * 10000 + digits[1] * 100 + digits[2]
                digits.size == 2 -> digits[0] * 100 + digits[1]
                digits.size == 1 -> digits[0]
                else -> null
            }
        }

        internal fun hasMatchingSigningCertificate(
            installedSha256Set: Set<String>,
            archiveSha256Set: Set<String>
        ): Boolean {
            if (installedSha256Set.isEmpty() || archiveSha256Set.isEmpty()) return true
            return installedSha256Set.any { it in archiveSha256Set }
        }

        internal fun isUpdateNewer(
            remote: AppUpdateInfo,
            currentVersionCode: Int = BuildConfig.VERSION_CODE,
            currentBuildSha: String = BuildConfig.BUILD_SHA
        ): Boolean {
            if (remote.versionCode < currentVersionCode) return false
            if (remote.versionCode > currentVersionCode) return true
            if (currentBuildSha.equals("local", ignoreCase = true) && remote.shortSha.isNotBlank()) {
                return true
            }
            if (remote.shortSha.isNotBlank() && !remote.shortSha.equals(currentBuildSha, ignoreCase = true)) {
                return true
            }
            return false
        }
    }
}
