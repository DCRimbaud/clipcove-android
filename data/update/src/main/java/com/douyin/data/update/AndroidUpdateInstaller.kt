/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Downloads resumable GitHub updates in the app scope, verifies them, and opens Android's installer.
 */
package com.douyin.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Downloads a published APK directly from GitHub, verifies it, and opens Android's installer. */
class AndroidUpdateInstaller(
    context: Context,
    private val fileProviderAuthority: String,
    private val client: OkHttpClient = defaultClient(),
) : UpdateInstaller {

    private val appContext = context.applicationContext
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Deferred<InstallResult>>()
    private val liveProgress = MutableStateFlow<UpdateDownloadProgress?>(null)

    private val checksumClient by lazy {
        client.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun downloadAndInstall(
        release: AppRelease,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ): InstallResult {
        val key = release.tagName
        val deferred = synchronized(activeJobs) {
            activeJobs[key] ?: downloadScope.async(start = CoroutineStart.LAZY) {
                performDownloadAndInstall(release) { snapshot ->
                    liveProgress.value = snapshot
                }
            }.also { job ->
                activeJobs[key] = job
                job.invokeOnCompletion {
                    synchronized(activeJobs) {
                        if (activeJobs.remove(key, job)) {
                            liveProgress.value = null
                        }
                    }
                }
                job.start()
            }
        }
        val collector = downloadScope.launch {
            liveProgress.filterNotNull().collect { onProgress(it) }
        }
        return try {
            deferred.await()
        } finally {
            collector.cancel()
        }
    }

    private suspend fun performDownloadAndInstall(
        release: AppRelease,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ): InstallResult {
        if (!canRequestInstall()) {
            openInstallPermissionSettings()
            return InstallResult.PermissionRequired
        }

        val apkAsset = UpdateAssetSelector.selectApk(release.assets, Build.SUPPORTED_ABIS.toList())
            ?: throw UpdateException("该版本没有适用于当前设备的安装包，请打开 GitHub 发布页手动下载")
        val checksumAsset = UpdateAssetSelector.checksumFor(release.assets, apkAsset)
            ?: throw UpdateException("该版本缺少对应安装包的校验文件，请打开 GitHub 发布页手动下载")
        val expectedHash = try {
            fetchChecksum(checksumAsset)
        } catch (error: Exception) {
            throw UpdateException("无法从 GitHub 获取更新校验文件，请确认 VPN 或网络后重试")
                .apply { initCause(error) }
        } ?: throw UpdateException("更新包校验文件无效，请稍后重试")

        val updateDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
        val apkFile = File(updateDir, safeApkName(release.tagName))
        val partFile = File(updateDir, apkFile.name + ".part")
        val segmentsDir = File(updateDir, apkFile.name + ".parts")
        cleanupOldUpdates(updateDir, setOf(apkFile.name, partFile.name, segmentsDir.name))
        ensureStorageAvailable(
            directory = updateDir,
            expectedBytes = apkAsset.sizeBytes,
            existingBytes = existingDownloadedBytes(partFile, segmentsDir),
        )

        val reusable = apkFile.isFile && apkFile.length() > 0L &&
            (apkAsset.sizeBytes <= 0L || apkFile.length() == apkAsset.sizeBytes) &&
            UpdatePackageVerifier.sha256(apkFile) == expectedHash
        if (reusable) {
            onProgress(
                UpdateDownloadProgress(
                    percent = 100,
                    downloadedBytes = apkFile.length(),
                    totalBytes = apkAsset.sizeBytes,
                    bytesPerSecond = 0L,
                )
            )
        } else {
            apkFile.delete()
            SegmentedUpdateDownloader(client).download(
                asset = apkAsset,
                expectedHash = expectedHash,
                destination = apkFile,
                partFile = partFile,
                segmentsDir = segmentsDir,
                onProgress = onProgress,
            )
        }

        if (apkAsset.sizeBytes > 0L && apkFile.length() != apkAsset.sizeBytes) {
            apkFile.delete()
            throw UpdateException("下载文件不完整，请重试")
        }
        if (UpdatePackageVerifier.sha256(apkFile) != expectedHash) {
            apkFile.delete()
            partFile.delete()
            segmentsDir.deleteRecursively()
            throw UpdateException("更新包 SHA-256 校验失败，请重试")
        }

        validateApkPackage(apkFile, release)
        return openInstaller(apkFile)
    }

    private fun canRequestInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()

    private fun openInstallPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
    }

    private fun ensureStorageAvailable(
        directory: File,
        expectedBytes: Long,
        existingBytes: Long,
    ) {
        if (expectedBytes <= 0L) return
        val remaining = (expectedBytes - existingBytes).coerceAtLeast(0L)
        val reserve = 16L * 1024L * 1024L
        val available = StatFs(directory.absolutePath).availableBytes
        if (available < remaining + reserve) {
            throw UpdateException("手机存储空间不足，无法下载更新")
        }
    }

    private fun existingDownloadedBytes(partFile: File, segmentsDir: File): Long {
        val direct = if (partFile.isFile) partFile.length() else 0L
        val segments = segmentsDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("seg-") }
            ?.sumOf { it.length() }
            ?: 0L
        return maxOf(direct, segments)
    }

    private fun cleanupOldUpdates(directory: File, keepNames: Set<String>) {
        directory.listFiles()?.forEach { file ->
            if (file.name !in keepNames) file.deleteRecursively()
        }
    }

    private fun fetchChecksum(asset: ReleaseAsset): String? {
        val request = Request.Builder()
            .url(asset.downloadUrl)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        return checksumClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            val text = response.body?.string().orEmpty()
            UpdatePackageVerifier.parseExpectedSha256(text)
        }
    }

    private fun validateApkPackage(apkFile: File, release: AppRelease) {
        val flags = signatureFlags()
        val installed = installedPackageInfo(flags)
        val archive = archivePackageInfo(apkFile, flags)
            ?: throw UpdateException("无法读取更新包信息，请手动安装")
        if (archive.packageName != appContext.packageName) {
            throw UpdateException("更新包应用标识不匹配，已停止安装")
        }
        val expectedVersion = release.tagName.removePrefix("v").trim()
        if (archive.versionName != expectedVersion) {
            throw UpdateException("更新包版本与发布记录不一致，已停止安装")
        }
        if (archiveVersionCode(archive) <= archiveVersionCode(installed)) {
            throw UpdateException("更新包版本号没有提升，已停止安装")
        }
        val installedSigners = certificateDigests(installed)
        val archiveSigners = certificateDigests(archive)
        if (installedSigners.isEmpty() || archiveSigners.isEmpty() || installedSigners != archiveSigners) {
            throw UpdateException("更新包签名与当前版本不一致，请打开 GitHub 发布页手动安装")
        }
    }

    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun installedPackageInfo(flags: Int): PackageInfo = if (Build.VERSION.SDK_INT >= 33) {
        appContext.packageManager.getPackageInfo(
            appContext.packageName,
            PackageManager.PackageInfoFlags.of(flags.toLong()),
        )
    } else {
        @Suppress("DEPRECATION")
        appContext.packageManager.getPackageInfo(appContext.packageName, flags)
    }

    private fun archivePackageInfo(apkFile: File, flags: Int): PackageInfo? =
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }

    private fun archiveVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun certificateDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty()
        }
        return signatures.mapTo(linkedSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte) }
        }
    }

    private fun openInstaller(apkFile: File): InstallResult {
        val apkUri = FileProvider.getUriForFile(appContext, fileProviderAuthority, apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(installIntent)
        return InstallResult.InstallerOpened
    }

    private fun safeApkName(tag: String): String =
        "clipcove-${tag.replace(Regex("""[^A-Za-z0-9._-]"""), "_")}.apk"

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    private companion object {
        const val USER_AGENT = "ClipCove-Android-Updater"

        /** Creates the long-lived client used for checksum and APK streaming. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .followRedirects(true)
            .build()
    }
}

/** User-actionable update failure exposed to the settings state holder. */
class UpdateException(message: String) : IOException(message)
