/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Aggregates parallel update-download bytes into progress and sliding-window speed snapshots.
 */
package com.douyin.data.update

/** Thread-safe byte accumulator with a sliding speed window and throttled progress callbacks. */
internal class UpdateProgressMeter(
    private val totalBytes: Long,
    initialBytes: Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val emit: (UpdateDownloadProgress) -> Unit,
) {
    private val lock = Any()
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var downloadedBytes = initialBytes.coerceIn(0L, totalBytes.coerceAtLeast(initialBytes))
    private var lastSpeedBytesPerSecond = 0L
    private var lastEmittedPercent = -1
    private var lastEmittedAt = Long.MIN_VALUE

    init {
        val now = nowMillis()
        samples.addLast(now to downloadedBytes)
        val snapshot = snapshotLocked()
        lastEmittedPercent = snapshot.percent
        lastEmittedAt = now
        emit(snapshot)
    }

    /** Adds newly written bytes from any segment worker and publishes throttled progress. */
    fun add(bytes: Long) {
        if (bytes <= 0L) return
        synchronized(lock) {
            val now = nowMillis()
            downloadedBytes = if (totalBytes > 0L) {
                (downloadedBytes + bytes).coerceAtMost(totalBytes)
            } else {
                downloadedBytes + bytes
            }
            samples.addLast(now to downloadedBytes)
            while (samples.size > 2 && now - samples.first().first > SPEED_WINDOW_MS) {
                samples.removeFirst()
            }
            val (firstTime, firstBytes) = samples.first()
            val elapsed = now - firstTime
            lastSpeedBytesPerSecond = if (elapsed > 0L) {
                ((downloadedBytes - firstBytes) * 1000L / elapsed).coerceAtLeast(0L)
            } else {
                lastSpeedBytesPerSecond
            }
            val snapshot = snapshotLocked(lastSpeedBytesPerSecond)
            if (snapshot.percent != lastEmittedPercent ||
                now - lastEmittedAt >= EMIT_INTERVAL_MS
            ) {
                lastEmittedPercent = snapshot.percent
                lastEmittedAt = now
                emit(snapshot)
            }
        }
    }

    /** Emits a terminal 100% snapshot after the complete file has been assembled. */
    fun finish() {
        synchronized(lock) {
            downloadedBytes = totalBytes
            lastSpeedBytesPerSecond = 0L
            lastEmittedPercent = 100
            lastEmittedAt = nowMillis()
            emit(
                UpdateDownloadProgress(
                    percent = 100,
                    downloadedBytes = totalBytes,
                    totalBytes = totalBytes,
                    bytesPerSecond = 0L,
                )
            )
        }
    }

    private fun snapshotLocked(speed: Long = lastSpeedBytesPerSecond): UpdateDownloadProgress {
        val percent = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
        return UpdateDownloadProgress(
            percent = percent,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            bytesPerSecond = speed,
        )
    }

    private companion object {
        const val SPEED_WINDOW_MS = 3_000L
        const val EMIT_INTERVAL_MS = 350L
    }
}
