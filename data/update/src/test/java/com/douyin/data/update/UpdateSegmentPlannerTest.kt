/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Protects deterministic range planning and live update speed snapshots.
 */
package com.douyin.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Protects segment boundaries, full coverage, and progress meter calculations. */
class UpdateSegmentPlannerTest {

    /** Ensures a normal APK size splits into balanced, gap-free inclusive ranges. */
    @Test
    fun `plans complete non overlapping ranges`() {
        val total = 39_023_492L
        val plan = UpdateSegmentPlanner.plan(total, 4)

        assertEquals(4, plan.size)
        assertEquals(0L, plan.first().start)
        assertEquals(total - 1L, plan.last().endInclusive)
        assertEquals(total, plan.sumOf { it.length })
        plan.zipWithNext().forEach { (left, right) ->
            assertEquals(left.endInclusive + 1L, right.start)
            assertTrue(left.length >= right.length)
            assertTrue(left.length - right.length <= 1L)
        }
    }

    /** Ensures tiny payloads never create empty ranges. */
    @Test
    fun `caps segment count at available bytes`() {
        val plan = UpdateSegmentPlanner.plan(2L, 4)

        assertEquals(2, plan.size)
        assertEquals(listOf(0L to 0L, 1L to 1L), plan.map { it.start to it.endInclusive })
        assertTrue(UpdateSegmentPlanner.plan(0L, 4).isEmpty())
    }

    /** Ensures aggregated bytes produce bounded percentages and a positive sliding-window speed. */
    @Test
    fun `progress meter reports speed and terminal snapshot`() {
        var now = 0L
        val snapshots = mutableListOf<UpdateDownloadProgress>()
        val meter = UpdateProgressMeter(
            totalBytes = 1_000L,
            initialBytes = 0L,
            nowMillis = { now },
            emit = snapshots::add,
        )

        now = 1_000L
        meter.add(500L)
        val active = snapshots.last()
        assertEquals(50, active.percent)
        assertEquals(500L, active.downloadedBytes)
        assertEquals(500L, active.bytesPerSecond)

        meter.finish()
        assertEquals(100, snapshots.last().percent)
        assertEquals(1_000L, snapshots.last().downloadedBytes)
        assertEquals(0L, snapshots.last().bytesPerSecond)
    }
}
