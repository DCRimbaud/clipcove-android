/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Protects parallel range downloads, persistent resume, and single-stream fallback.
 */
package com.douyin.data.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Protects range concurrency, persistent segment reuse, and fallback behavior. */
class SegmentedUpdateDownloaderTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** Ensures a failed segment preserves completed ranges and the next attempt resumes them. */
    @Test
    fun `resumes completed segments after partial failure`() = runBlocking {
        val payload = ByteArray(64 * 1024) { index -> (index * 31 + 7).toByte() }
        val server = MockWebServer()
        val phase = AtomicInteger(1)
        val failSecondSegment = AtomicBoolean(true)
        val requests = Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
        server.dispatcher = rangeDispatcher(payload, failSecondSegment, phase, requests)
        server.start()
        try {
            val asset = ReleaseAsset("app.apk", server.url("/asset").toString(), payload.size.toLong())
            val dir = temporaryFolder.newFolder("partial")
            val destination = File(dir, "app.apk")
            val partFile = File(dir, "app.apk.part")
            val segmentsDir = File(dir, "app.apk.parts")
            val downloader = SegmentedUpdateDownloader(
                client = OkHttpClient(),
                segmentCount = 4,
                retryBaseDelayMs = 1L,
            )

            val firstError = runCatching {
                downloader.download(
                    asset = asset,
                    expectedHash = "hash",
                    destination = destination,
                    partFile = partFile,
                    segmentsDir = segmentsDir,
                ) {}
            }.exceptionOrNull()
            assertTrue(firstError is UpdateException)
            assertFalse(destination.exists())
            assertTrue(segmentsDir.listFiles().orEmpty().count { it.name.startsWith("seg-") } >= 2)

            phase.set(2)
            failSecondSegment.set(false)
            val completed = mutableListOf<UpdateDownloadProgress>()
            downloader.download(
                asset = asset,
                expectedHash = "hash",
                destination = destination,
                partFile = partFile,
                segmentsDir = segmentsDir,
                onProgress = completed::add,
            )

            assertArrayEquals(payload, destination.readBytes())
            assertEquals(100, completed.last().percent)
            assertFalse(segmentsDir.exists())
            val secondPhaseRanges = requests.filter { it.first == 2 }.map { it.second }
            assertFalse(secondPhaseRanges.contains("bytes=0-16383"))
            assertTrue(secondPhaseRanges.any { it != "bytes=0-0" })
        } finally {
            server.shutdown()
        }
    }

    /** Ensures servers that ignore Range fall back to one resumable direct stream. */
    @Test
    fun `falls back when range is unsupported`() = runBlocking {
        val payload = ByteArray(24 * 1024) { index -> (index * 13 + 3).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
        }
        server.start()
        try {
            val asset = ReleaseAsset("app.apk", server.url("/asset").toString(), payload.size.toLong())
            val dir = temporaryFolder.newFolder("fallback")
            val destination = File(dir, "app.apk")
            val snapshots = mutableListOf<UpdateDownloadProgress>()

            SegmentedUpdateDownloader(OkHttpClient(), segmentCount = 4, retryBaseDelayMs = 1L).download(
                asset = asset,
                expectedHash = "hash",
                destination = destination,
                partFile = File(dir, "app.apk.part"),
                segmentsDir = File(dir, "app.apk.parts"),
                onProgress = snapshots::add,
            )

            assertArrayEquals(payload, destination.readBytes())
            assertEquals(100, snapshots.last().percent)
            assertFalse(File(dir, "app.apk.parts").exists())
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private fun rangeDispatcher(
        payload: ByteArray,
        failSecondSegment: AtomicBoolean,
        phase: AtomicInteger,
        requests: MutableList<Pair<Int, String>>,
    ) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range").orEmpty()
            requests += phase.get() to range
            val match = Regex("""bytes=(\d+)-(\d+)""").find(range)
                ?: return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            val start = match.groupValues[1].toInt()
            val end = match.groupValues[2].toInt()
            val secondStart = payload.size / 2
            if (failSecondSegment.get() && start >= secondStart) {
                return MockResponse().setResponseCode(503)
            }
            val body = payload.copyOfRange(start, end + 1)
            return MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                .setHeader("Content-Length", body.size.toString())
                .setBody(Buffer().write(body))
        }
    }
}
