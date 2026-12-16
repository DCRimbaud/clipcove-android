/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Parses public X/Twitter syndication payloads into normalized media contracts without network access.
 */
package com.douyin.data.twitter

import com.douyin.core.model.MediaImage
import com.douyin.core.model.MediaInfo
import com.douyin.core.model.MediaPlatform
import com.douyin.core.model.MediaStats
import com.douyin.core.model.ParseFailure
import com.douyin.core.model.ParseFailureType
import com.douyin.core.model.ParseResult
import com.douyin.core.model.VideoCandidate
import com.douyin.core.model.VideoSourceKind
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Pure parser for public X/Twitter syndication tweet JSON. */
object TwitterSyndicationParser {

    private val statusUrl = Regex(
        """(?i)https?://(?:www\.|mobile\.|m\.)?(?:x\.com|twitter\.com)/""" +
            """(?:i/web|[^\s/?#]+)/status(?:es)?/([0-9]{1,20})(?=[/?#\s]|$)"""
    )
    private val resolutionPattern = Regex("""/(\d{2,5})x(\d{2,5})/""")

    /**
     * Extracts a numeric status ID from an official X/Twitter URL.
     *
     * @param input Share text or URL containing an `x.com` or `twitter.com` status link.
     * @return Numeric status ID, or null when no supported status URL is present.
     */
    fun extractStatusId(input: String): String? =
        statusUrl.find(input.trim())?.groupValues?.getOrNull(1)

    /**
     * Maps one public syndication response into normalized media metadata.
     *
     * @param raw Syndication JSON returned for a public status.
     * @param sourceUrl Original user-supplied link used for source and fallback identity.
     * @return Normalized media or a typed failure.
     */
    fun parse(raw: String, sourceUrl: String): ParseResult {
        val root = runCatching { JSONObject(raw) }.getOrElse {
            return failure(
                ParseFailureType.RESPONSE_CHANGED,
                "Twitter/X 返回内容无法解析",
                it.message,
            )
        }
        if (root.optString("__typename") in setOf("TweetTombstone", "TweetUnavailable")) {
            return failure(
                ParseFailureType.AUTH_REQUIRED,
                "这条推文需要登录、确认年龄或当前账号无权访问",
            )
        }
        if (root.length() == 0) {
            return failure(
                ParseFailureType.CONTENT_UNAVAILABLE,
                "推文不存在、受保护或当前不可见",
            )
        }
        val user = root.optJSONObject("user")
            ?: return failure(
                ParseFailureType.CONTENT_UNAVAILABLE,
                "推文作者信息不可见",
            )
        val id = root.optString("id_str").trim()
            .ifBlank { extractStatusId(sourceUrl).orEmpty() }
        if (id.isBlank()) {
            return failure(
                ParseFailureType.RESPONSE_CHANGED,
                "Twitter/X 返回内容缺少推文 ID",
            )
        }
        return try {
            normalize(root, user, id, sourceUrl)
        } catch (e: Exception) {
            failure(
                ParseFailureType.RESPONSE_CHANGED,
                "Twitter/X 推文解析失败",
                e.message,
            )
        }
    }

    private fun normalize(
        root: JSONObject,
        user: JSONObject,
        id: String,
        sourceUrl: String,
    ): ParseResult {
        val text = root.optString("text").trim()
        val screenName = user.optString("screen_name").trim()
        val displayName = user.optString("name").trim()
        val rootVideo = root.optJSONObject("video")
        val images = mutableListOf<MediaImage>()
        val candidates = mutableListOf<VideoCandidate>()
        var coverUrl = ""
        var durationMs = 0L
        var hasGif = false

        val mediaDetails = root.optJSONArray("mediaDetails")
        if (mediaDetails != null) {
            for (index in 0 until mediaDetails.length()) {
                val item = mediaDetails.optJSONObject(index) ?: continue
                when (item.optString("type").lowercase()) {
                    "photo" -> mapPhoto(item)?.let { image ->
                        images += image
                        if (coverUrl.isBlank()) coverUrl = image.preferredUrl
                    }
                    "animated_gif" -> mapAnimatedGif(item, rootVideo)?.let { image ->
                        images += image
                        hasGif = true
                        if (coverUrl.isBlank()) coverUrl = image.preferredUrl
                    }
                    "video" -> {
                        val info = item.optJSONObject("video_info")
                        val poster = posterUrl(item)
                        if (coverUrl.isBlank() && poster.isNotBlank()) coverUrl = poster
                        val variants = mp4Variants(info?.optJSONArray("variants"))
                        if (variants.isNotEmpty()) {
                            candidates += variants.map(::toVideoCandidate)
                            if (durationMs == 0L) {
                                durationMs = info?.optLong("duration_millis", 0L)
                                    ?.coerceAtLeast(0L) ?: 0L
                            }
                        }
                    }
                }
            }
        }

        if (rootVideo != null) {
            val poster = secureUrl(rootVideo.optString("poster").trim())
            if (poster.isNotBlank() && coverUrl.isBlank()) coverUrl = poster
            if (durationMs == 0L) {
                durationMs = rootVideo.optLong("durationMs", 0L).coerceAtLeast(0L)
            }
        }
        if (candidates.isEmpty() && rootVideo != null) {
            val variants = mp4Variants(rootVideo.optJSONArray("variants"))
            val isGif = rootVideo.optString("contentType").equals("gif", ignoreCase = true)
            val poster = secureUrl(rootVideo.optString("poster").trim())
            if (variants.isNotEmpty()) {
                if (isGif) {
                    if (!hasGif && poster.isNotBlank()) {
                        val best = variants.maxByOrNull { it.bitrate } ?: variants.first()
                        images += MediaImage(
                            url = poster,
                            originalUrl = poster,
                            livePhotoUrl = best.url,
                        )
                        hasGif = true
                        if (coverUrl.isBlank()) coverUrl = poster
                    }
                } else {
                    candidates += variants.map(::toVideoCandidate)
                }
            }
        }

        if (images.isEmpty()) {
            val rootPhotos = root.optJSONArray("photos")
            if (rootPhotos != null) {
                for (index in 0 until rootPhotos.length()) {
                    val photo = rootPhotos.optJSONObject(index) ?: continue
                    val url = secureUrl(photo.optString("url").trim())
                    if (url.isBlank()) continue
                    images += MediaImage(
                        url = withName(url, "large"),
                        originalUrl = withName(url, "orig"),
                        width = photo.optInt("width", 0).coerceAtLeast(0),
                        height = photo.optInt("height", 0).coerceAtLeast(0),
                    )
                }
                if (coverUrl.isBlank()) coverUrl = images.firstOrNull()?.preferredUrl.orEmpty()
            }
        }

        val orderedCandidates = candidates
            .distinctBy { it.url }
            .sortedWith(
                compareByDescending<VideoCandidate> { it.bitrate > 0L }
                    .thenByDescending { it.bitrate }
                    .thenByDescending { it.width.toLong() * it.height.toLong() }
            )
        val primaryVideo = orderedCandidates.firstOrNull()
        if (primaryVideo == null && images.isEmpty()) {
            return failure(
                ParseFailureType.NO_MEDIA,
                "这条推文没有可下载的图片或视频",
            )
        }
        if (coverUrl.isBlank()) {
            coverUrl = images.firstOrNull()?.preferredUrl.orEmpty()
        }

        val avatar = secureUrl(user.optString("profile_image_url_https").trim())
            .replace("_normal.", "_400x400.")
        val canonicalShareUrl = "https://x.com/${screenName.ifBlank { "i" }}/status/$id"
        return ParseResult.Success(
            MediaInfo(
                id = id,
                platform = MediaPlatform.TWITTER,
                title = tweetTitle(text),
                author = screenName.ifBlank { displayName },
                coverUrl = coverUrl,
                createdAtSeconds = parseIsoTimestamp(root.optString("created_at")),
                durationMs = durationMs,
                stats = MediaStats(
                    diggCount = root.optLong("favorite_count", 0L).coerceAtLeast(0L),
                    commentCount = root.optLong("conversation_count", 0L).coerceAtLeast(0L),
                    collectCount = root.optLong("bookmark_count", 0L).coerceAtLeast(0L),
                    shareCount = root.optLong("retweet_count", 0L).coerceAtLeast(0L),
                    playCount = rootVideo?.optLong("viewCount", 0L)?.coerceAtLeast(0L) ?: 0L,
                ),
                description = text,
                authorId = user.optString("id_str").trim(),
                authorHandle = screenName,
                authorAvatarUrl = avatar,
                hashtags = root.optJSONObject("entities")
                    ?.optJSONArray("hashtags")
                    .toHashtags(),
                shareUrl = canonicalShareUrl.ifBlank { sourceUrl },
                videoUrl = primaryVideo?.url.orEmpty(),
                videoCandidates = orderedCandidates,
                images = images,
            )
        )
    }

    private fun mapPhoto(item: JSONObject): MediaImage? {
        val mediaUrl = secureUrl(
            item.optString("media_url_https").trim()
                .ifBlank { item.optString("media_url").trim() }
        )
        if (mediaUrl.isBlank()) return null
        val (width, height) = imageDimensions(item)
        return MediaImage(
            url = withName(mediaUrl, "large"),
            originalUrl = withName(mediaUrl, "orig"),
            width = width,
            height = height,
        )
    }

    private fun mapAnimatedGif(item: JSONObject, rootVideo: JSONObject?): MediaImage? {
        val poster = posterUrl(item).ifBlank {
            secureUrl(rootVideo?.optString("poster").orEmpty())
        }
        if (poster.isBlank()) return null
        val info = item.optJSONObject("video_info")
        val variants = mp4Variants(info?.optJSONArray("variants"))
            .ifEmpty { mp4Variants(rootVideo?.optJSONArray("variants")) }
        val best = variants.maxByOrNull { it.bitrate } ?: return null
        val (width, height) = imageDimensions(item)
        return MediaImage(
            url = poster,
            originalUrl = poster,
            livePhotoUrl = best.url,
            width = width,
            height = height,
        )
    }

    private fun posterUrl(item: JSONObject): String = secureUrl(
        item.optString("media_url_https").trim()
            .ifBlank { item.optString("media_url").trim() }
    )

    private fun imageDimensions(item: JSONObject): Pair<Int, Int> {
        val original = item.optJSONObject("original_info")
        val large = item.optJSONObject("sizes")?.optJSONObject("large")
        val width = original?.optInt("width", 0)?.takeIf { it > 0 }
            ?: large?.optInt("w", 0)?.takeIf { it > 0 }
            ?: 0
        val height = original?.optInt("height", 0)?.takeIf { it > 0 }
            ?: large?.optInt("h", 0)?.takeIf { it > 0 }
            ?: 0
        return width to height
    }

    private fun mp4Variants(variants: JSONArray?): List<Mp4Variant> {
        if (variants == null) return emptyList()
        return buildList {
            for (index in 0 until variants.length()) {
                val item = variants.optJSONObject(index) ?: continue
                val contentType = item.optString("content_type")
                    .ifBlank { item.optString("contentType") }
                    .ifBlank { item.optString("type") }
                if (!contentType.equals("video/mp4", ignoreCase = true)) continue
                val url = secureUrl(
                    item.optString("url").trim().ifBlank { item.optString("src").trim() }
                )
                if (url.isBlank()) continue
                add(Mp4Variant(url = url, bitrate = item.optLong("bitrate", 0L).coerceAtLeast(0L)))
            }
        }
    }

    private fun toVideoCandidate(variant: Mp4Variant): VideoCandidate {
        val match = resolutionPattern.find(variant.url)
        val width = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val height = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        return VideoCandidate(
            label = "X MP4",
            url = variant.url,
            bitrate = variant.bitrate,
            width = width,
            height = height,
            sourceKind = VideoSourceKind.ORIGINAL,
            watermarkRisk = false,
        )
    }

    private fun JSONArray?.toHashtags(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val tag = optJSONObject(index)?.optString("text")?.trim().orEmpty()
                if (tag.isNotBlank() && tag !in this) add(tag)
            }
        }
    }

    private fun tweetTitle(text: String): String {
        val firstLine = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return when {
            firstLine.isBlank() -> "(无标题)"
            firstLine.length > 180 -> firstLine.take(177).trimEnd() + "..."
            else -> firstLine
        }
    }

    private fun parseIsoTimestamp(raw: String): Long {
        val value = raw.trim()
        if (value.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "EEE MMM dd HH:mm:ss Z yyyy",
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = false
                }.parse(value)?.time
            }.getOrNull()
            if (parsed != null) return parsed / 1000L
        }
        return 0L
    }

    private fun secureUrl(url: String): String =
        if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url

    private fun withName(url: String, name: String): String {
        val separator = if (url.contains('?')) '&' else '?'
        return "$url${separator}name=$name"
    }

    private fun failure(
        type: ParseFailureType,
        message: String,
        detail: String? = null,
    ): ParseResult.Failure = ParseResult.Failure(
        ParseFailure(type = type, message = message, debugDetail = detail)
    )

    private data class Mp4Variant(val url: String, val bitrate: Long)
}
