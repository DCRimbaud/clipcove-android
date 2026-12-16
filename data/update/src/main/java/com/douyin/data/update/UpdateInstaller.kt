/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Defines the update installation port and result contract.
 */
package com.douyin.data.update

/** Terminal result of an update download/install attempt. */
sealed interface InstallResult {
    /** Android's package installer was opened successfully. */
    data object InstallerOpened : InstallResult
    /** The user must grant unknown-source installation permission first. */
    data object PermissionRequired : InstallResult
}

/** Live progress snapshot for one authenticated update download. */
data class UpdateDownloadProgress(
    val percent: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
)

/** Port that downloads, verifies, and opens Android update packages. */
interface UpdateInstaller {
    suspend fun downloadAndInstall(
        release: AppRelease,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ): InstallResult
}
