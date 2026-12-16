/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Splits update artifacts into deterministic byte ranges for parallel downloads and resume.
 */
package com.douyin.data.update

/** One inclusive byte range inside an update artifact. */
internal data class UpdateSegment(
    val index: Int,
    val start: Long,
    val endInclusive: Long,
) {
    /** Number of bytes represented by this segment. */
    val length: Long get() = endInclusive - start + 1L
}

/** Deterministic segment planner shared by downloader workers and tests. */
internal object UpdateSegmentPlanner {

    /** Splits a non-empty byte length into at most [segmentCount] balanced ranges. */
    fun plan(totalBytes: Long, segmentCount: Int): List<UpdateSegment> {
        if (totalBytes <= 0L || segmentCount <= 0) return emptyList()
        val count = minOf(segmentCount.toLong(), totalBytes).toInt()
        val baseLength = totalBytes / count
        val remainder = totalBytes % count
        var cursor = 0L
        return (0 until count).map { index ->
            val length = baseLength + if (index < remainder) 1L else 0L
            val segment = UpdateSegment(
                index = index,
                start = cursor,
                endInclusive = cursor + length - 1L,
            )
            cursor += length
            segment
        }
    }
}
