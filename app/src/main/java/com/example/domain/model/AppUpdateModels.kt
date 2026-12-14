package com.example.domain.model

data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val shortSha: String,
    val commitMessage: String,
    val apkUrl: String
) {
    val displayVersion: String
        get() = buildString {
            append("v")
            append(versionName.removePrefix("v"))
            if (shortSha.isNotBlank() && shortSha != "local") {
                append(" (")
                append(shortSha)
                append(")")
            }
        }
}

sealed interface AppUpdateState {
    data object Idle : AppUpdateState

    data object Checking : AppUpdateState

    data class UpToDate(
        val currentVersionName: String,
        val currentBuildSha: String
    ) : AppUpdateState

    data class Available(
        val info: AppUpdateInfo,
        val showDialog: Boolean = true
    ) : AppUpdateState

    data class Downloading(
        val info: AppUpdateInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val progress: Float
    ) : AppUpdateState

    data class ReadyToInstall(
        val info: AppUpdateInfo,
        val apkFilePath: String,
        val needsInstallPermission: Boolean,
        val showDialog: Boolean = true,
        val signatureConflict: Boolean = false,
        val savedToDownloadsLabel: String? = null
    ) : AppUpdateState

    data class Error(
        val message: String,
        val info: AppUpdateInfo? = null
    ) : AppUpdateState
}
