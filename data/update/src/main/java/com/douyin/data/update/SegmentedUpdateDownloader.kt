/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Downloads resumable update artifacts with parallel range requests and falls back safely.
 */
package com.douyin.data.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Downloads one update asset directly from GitHub.
 *
 * Large known-size assets are split into deterministic byte ranges. Each worker uses its own
 * connection pool and persists completed bytes to a segment file, so route changes, process
 * restarts, and retries resume from the last valid offset. If Range is unsupported, the downloader
 * falls back to the original resumable single-stream path.
 */
internal class SegmentedUpdateDownloader(
    private val client: OkHttpClient,
    private val segmentCount: Int = DEFAULT_SEGMENT_COUNT,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
) {

    /** Downloads [asset] into [destination], preserving partial progress on failures. */
    suspend fun download(
        asset: ReleaseAsset,
        expectedHash: String,
        destination: File,
        partFile: File,
        segmentsDir: File,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ) {
        val totalBytes = asset.sizeBytes
        if (totalBytes <= 0L || segmentCount <= 1) {
            downloadSingle(asset, destination, partFile, onProgress)
            return
        }

        val plan = UpdateSegmentPlanner.plan(totalBytes, segmentCount)
        if (plan.isEmpty()) {
            downloadSingle(asset, destination, partFile, onProgress)
            return
        }
        val signatureFile = File(segmentsDir, SIGNATURE_FILE)
        val signature = buildString {
            append(expectedHash)
            append('\n')
            append(asset.name)
            append('\n')
            append(totalBytes)
            append('\n')
            append(plan.size)
        }
        if (segmentsDir.exists() &&
            (!signatureFile.isFile || signatureFile.readText(Charsets.UTF_8) != signature)
        ) {
            segmentsDir.deleteRecursively()
        }
        segmentsDir.mkdirs()
        signatureFile.writeText(signature, Charsets.UTF_8)

        val expectedNames = plan.map { segmentFileName(it.index) }.toSet() + SIGNATURE_FILE
        segmentsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in expectedNames) file.delete()
        }

        val segmentFiles = plan.map { segment -> File(segmentsDir, segmentFileName(segment.index)) }
        var initialBytes = 0L
        plan.forEachIndexed { index, segment ->
            val file = segmentFiles[index]
            if (file.exists() && file.length() > segment.length) file.delete()
            if (file.exists()) initialBytes += file.length()
        }
        val meter = UpdateProgressMeter(totalBytes, initialBytes, nowMillis, onProgress)
        if (initialBytes == totalBytes && plan.indices.all { segmentFiles[it].length() == plan[it].length }) {
            assembleSegments(plan, segmentFiles, partFile, destination, totalBytes)
            segmentsDir.deleteRecursively()
            meter.finish()
            return
        }

        val rangeSupported = try {
            probeRangeSupport(asset, totalBytes)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw UpdateException("无法连接 GitHub 更新资产，请检查网络后重试").apply {
                initCause(error)
            }
        }
        if (!rangeSupported) {
            segmentsDir.deleteRecursively()
            downloadSingle(asset, destination, partFile, onProgress)
            return
        }

        try {
            coroutineScope {
                plan.mapIndexed { index, segment ->
                    async(Dispatchers.IO) {
                        downloadSegment(
                            asset = asset,
                            segment = segment,
                            target = segmentFiles[index],
                            meter = meter,
                        )
                    }
                }.awaitAll()
            }
            assembleSegments(plan, segmentFiles, partFile, destination, totalBytes)
            segmentsDir.deleteRecursively()
            meter.finish()
        } catch (error: RangeUnsupportedException) {
            segmentsDir.deleteRecursively()
            downloadSingle(asset, destination, partFile, onProgress)
        } catch (error: CancellationException) {
            throw error
        } catch (error: UpdateException) {
            throw error
        } catch (error: Exception) {
            throw UpdateException("更新下载中断，已完成的分段进度已保留，请重试").apply {
                initCause(error)
            }
        }
    }

    private fun probeRangeSupport(asset: ReleaseAsset, totalBytes: Long): Boolean {
        val request = Request.Builder()
            .url(asset.downloadUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/octet-stream")
            .header("Range", "bytes=0-0")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 200) return false
            if (response.code == 416) return false
            if (response.code != 206) throw RangeHttpException(response.code)
            val range = parseContentRange(response.header("Content-Range")) ?: return false
            return range.first == 0L && range.second == 0L && range.third == totalBytes
        }
    }

    private suspend fun downloadSegment(
        asset: ReleaseAsset,
        segment: UpdateSegment,
        target: File,
        meter: UpdateProgressMeter,
    ) {
        val segmentClient = client.newBuilder()
            .connectionPool(ConnectionPool(1, 5, TimeUnit.MINUTES))
            .build()
        var attempt = 0
        var lastError: Exception? = null
        while (attempt <= MAX_ATTEMPTS) {
            var offset = if (target.exists()) target.length() else 0L
            if (offset > segment.length) {
                target.delete()
                offset = 0L
            }
            if (offset == segment.length) return
            val rangeStart = segment.start + offset
            try {
                downloadRangeOnce(
                    assetUrl = asset.downloadUrl,
                    start = rangeStart,
                    end = segment.endInclusive,
                    target = target,
                    append = offset > 0L,
                    segmentClient = segmentClient,
                    meter = meter,
                )
                if (target.length() != segment.length) {
                    throw IOException(
                        "Segment ${segment.index} incomplete: ${target.length()}/${segment.length}"
                    )
                }
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: RangeUnsupportedException) {
                throw error
            } catch (error: RangeHttpException) {
                lastError = error
                if (error.code == 416) target.delete()
                if (!isRetryable(error) || attempt >= MAX_ATTEMPTS) break
            } catch (error: IOException) {
                lastError = error
                if (attempt >= MAX_ATTEMPTS) break
            }
            attempt++
            delay(retryBaseDelayMs * attempt)
        }
        throw UpdateException("更新分段 ${segment.index + 1} 下载失败").apply {
            lastError?.let(::initCause)
        }
    }

    private suspend fun downloadRangeOnce(
        assetUrl: String,
        start: Long,
        end: Long,
        target: File,
        append: Boolean,
        segmentClient: OkHttpClient,
        meter: UpdateProgressMeter,
    ) {
        val request = Request.Builder()
            .url(assetUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/octet-stream")
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        segmentClient.newCall(request).execute().use { response ->
            if (response.code == 200) throw RangeUnsupportedException()
            if (response.code != 206) throw RangeHttpException(response.code)
            val contentRange = response.header("Content-Range")
                ?: throw RangeUnsupportedException()
            val parsed = parseContentRange(contentRange)
                ?: throw IOException("Invalid Content-Range: $contentRange")
            if (parsed.first != start || parsed.second != end) {
                throw IOException("Unexpected Content-Range: $contentRange")
            }
            val expectedBytes = end - start + 1L
            val body = response.body ?: throw IOException("Empty response body")
            var written = 0L
            FileOutputStream(target, append).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        meter.add(read.toLong())
                    }
                }
            }
            if (written != expectedBytes) {
                throw IOException("Short range body: $written/$expectedBytes")
            }
        }
    }

    private suspend fun downloadSingle(
        asset: ReleaseAsset,
        destination: File,
        partFile: File,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ) {
        var attempt = 0
        var lastError: Exception? = null
        while (attempt <= MAX_ATTEMPTS) {
            val startBytes = if (partFile.exists()) partFile.length() else 0L
            val request = Request.Builder()
                .url(asset.downloadUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/octet-stream")
                .apply { if (startBytes > 0L) header("Range", "bytes=$startBytes-") }
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 416) {
                        if (asset.sizeBytes > 0L && startBytes == asset.sizeBytes) {
                            movePartToDestination(partFile, destination)
                            onProgress(
                                UpdateDownloadProgress(
                                    percent = 100,
                                    downloadedBytes = asset.sizeBytes,
                                    totalBytes = asset.sizeBytes,
                                    bytesPerSecond = 0L,
                                )
                            )
                            return
                        }
                        partFile.delete()
                        throw RangeHttpException(416)
                    }
                    if (!response.isSuccessful) throw RangeHttpException(response.code)
                    val body = response.body ?: throw IOException("Empty response body")
                    val resuming = response.code == 206 && startBytes > 0L
                    if (!resuming) partFile.delete()
                    val contentRange = parseContentRange(response.header("Content-Range"))
                    if (resuming && contentRange != null && contentRange.first != startBytes) {
                        throw IOException("Unexpected resume range: ${response.header("Content-Range")}")
                    }
                    val totalBytes = asset.sizeBytes.takeIf { it > 0L }
                        ?: contentRange?.third
                        ?: body.contentLength().takeIf { it > 0L }
                        ?: 0L
                    val meter = UpdateProgressMeter(
                        totalBytes = totalBytes,
                        initialBytes = if (resuming) startBytes else 0L,
                        nowMillis = nowMillis,
                        emit = onProgress,
                    )
                    FileOutputStream(partFile, resuming).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                meter.add(read.toLong())
                            }
                        }
                    }
                    if (totalBytes > 0L && partFile.length() != totalBytes) {
                        throw IOException("Incomplete update file: ${partFile.length()}/$totalBytes")
                    }
                    meter.finish()
                }
                movePartToDestination(partFile, destination)
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: RangeUnsupportedException) {
                throw error
            } catch (error: RangeHttpException) {
                lastError = error
                if (!isRetryable(error) || attempt >= MAX_ATTEMPTS) break
            } catch (error: IOException) {
                lastError = error
                if (attempt >= MAX_ATTEMPTS) break
            }
            attempt++
            delay(retryBaseDelayMs * attempt)
        }
        throw UpdateException("无法从 GitHub 直接下载更新，请确认 VPN 或网络后重试").apply {
            lastError?.let(::initCause)
        }
    }

    private suspend fun assembleSegments(
        plan: List<UpdateSegment>,
        segmentFiles: List<File>,
        partFile: File,
        destination: File,
        totalBytes: Long,
    ) {
        plan.forEachIndexed { index, segment ->
            if (segmentFiles[index].length() != segment.length) {
                throw IOException(
                    "Segment ${segment.index} size mismatch: " +
                        "${segmentFiles[index].length()}/${segment.length}"
                )
            }
        }
        partFile.delete()
        FileOutputStream(partFile, false).use { output ->
            val buffer = ByteArray(64 * 1024)
            segmentFiles.forEach { segmentFile ->
                currentCoroutineContext().ensureActive()
                segmentFile.inputStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
        }
        if (partFile.length() != totalBytes) {
            partFile.delete()
            throw IOException("Assembled update size mismatch: ${partFile.length()}/$totalBytes")
        }
        movePartToDestination(partFile, destination)
    }

    private fun movePartToDestination(partFile: File, destination: File) {
        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
    }

    private fun parseContentRange(value: String?): Triple<Long, Long, Long>? {
        if (value.isNullOrBlank()) return null
        val match = CONTENT_RANGE.find(value.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        return Triple(start, end, total)
    }

    private fun isRetryable(error: RangeHttpException): Boolean =
        error.code >= 500 || error.code == 408 || error.code == 429 || error.code == 416

    private fun segmentFileName(index: Int): String =
        "seg-${index.toString().padStart(2, '0')}.part"

    private class RangeUnsupportedException : IOException("Range requests are unsupported")

    private class RangeHttpException(val code: Int) : IOException("HTTP $code")

    private companion object {
        const val DEFAULT_SEGMENT_COUNT = 4
        const val MAX_ATTEMPTS = 3
        const val DEFAULT_RETRY_DELAY_MS = 800L
        const val SIGNATURE_FILE = "signature.txt"
        const val USER_AGENT = "ClipCove-Android-Updater"
        val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""")
    }
}
