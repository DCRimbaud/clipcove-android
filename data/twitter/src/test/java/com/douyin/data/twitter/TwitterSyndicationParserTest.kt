/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Protects X/Twitter URL detection, gallery mapping, video selection, GIF mapping, and failures.
 */
package com.douyin.data.twitter

import com.douyin.core.model.MediaPlatform
import com.douyin.core.model.ParseFailureType
import com.douyin.core.model.ParseResult
import com.douyin.core.model.VideoSourceKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Protects public X/Twitter syndication normalization and failure classification. */
class TwitterSyndicationParserTest {

    /** Ensures official desktop, mobile, and i/web status URLs yield the numeric status ID. */
    @Test
    fun `extracts status id from official urls`() {
        assertEquals(
            ID,
            TwitterSyndicationParser.extractStatusId(
                "看看这条 https://x.com/NASA/status/$ID?s=20 复制链接"
            ),
        )
        assertEquals(
            "20",
            TwitterSyndicationParser.extractStatusId("https://twitter.com/jack/status/20"),
        )
        assertEquals(
            "456",
            TwitterSyndicationParser.extractStatusId(
                "https://mobile.twitter.com/example/status/456/video/1"
            ),
        )
        assertEquals(
            "789",
            TwitterSyndicationParser.extractStatusId("https://x.com/i/web/status/789"),
        )
        assertNull(TwitterSyndicationParser.extractStatusId("https://x.com/example"))
        assertNull(
            TwitterSyndicationParser.extractStatusId(
                "https://netflix.com/example/status/123456"
            )
        )
    }

    /** Ensures multi-photo tweets preserve original URL, PNG/JPG extensions, metadata, and counters. */
    @Test
    fun `maps multi photo tweet`() {
        val root = baseTweet()
            .put("text", "First line\nSecond line")
            .put("created_at", "2026-12-07T20:31:23.000Z")
            .put("favorite_count", 1234)
            .put("conversation_count", 56)
            .put("retweet_count", 78)
            .put("bookmark_count", 90)
            .put(
                "entities",
                JSONObject().put(
                    "hashtags",
                    JSONArray().put(JSONObject().put("text", "space")),
                ),
            )
            .put(
                "mediaDetails",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "photo")
                            .put("media_url_https", "http://pbs.twimg.com/media/one.jpg")
                            .put(
                                "original_info",
                                JSONObject().put("width", 1080).put("height", 1350),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("type", "photo")
                            .put("media_url_https", "https://pbs.twimg.com/media/two.png")
                            .put(
                                "sizes",
                                JSONObject().put(
                                    "large",
                                    JSONObject().put("w", 800).put("h", 600),
                                ),
                            ),
                    ),
            )

        val media = success(root)

        assertEquals(MediaPlatform.TWITTER, media.platform)
        assertEquals(ID, media.id)
        assertEquals("First line", media.title)
        assertEquals("First line\nSecond line", media.description)
        assertEquals("example", media.author)
        assertEquals("example", media.authorHandle)
        assertEquals("42", media.authorId)
        assertEquals("https://pbs.twimg.com/profile_images/1/avatar_400x400.jpg", media.authorAvatarUrl)
        assertEquals("https://x.com/example/status/$ID", media.shareUrl)
        assertEquals(
            Instant.parse("2026-12-07T20:31:23Z").epochSecond,
            media.createdAtSeconds,
        )
        assertEquals(1234L, media.stats.diggCount)
        assertEquals(56L, media.stats.commentCount)
        assertEquals(78L, media.stats.shareCount)
        assertEquals(90L, media.stats.collectCount)
        assertEquals(listOf("space"), media.hashtags)
        assertEquals(2, media.images.size)
        assertEquals("https://pbs.twimg.com/media/one.jpg?name=large", media.images[0].url)
        assertEquals("https://pbs.twimg.com/media/one.jpg?name=orig", media.images[0].preferredUrl)
        assertEquals("jpg", media.images[0].preferredExtension)
        assertEquals("png", media.images[1].preferredExtension)
        assertEquals(800, media.images[1].width)
        assertEquals(600, media.images[1].height)
        assertEquals("https://pbs.twimg.com/media/one.jpg?name=orig", media.coverUrl)
        assertFalse(media.hasVideo)
    }

    /** Ensures video tweets choose the highest-bitrate MP4 and retain dimensions and duration. */
    @Test
    fun `maps video tweet and selects highest mp4`() {
        val info = JSONObject()
            .put("duration_millis", 71_716)
            .put(
                "variants",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("content_type", "application/x-mpegURL")
                            .put("url", "https://video.twimg.com/playlist.m3u8"),
                    )
                    .put(
                        mp4Variant(
                            "https://video.twimg.com/amplify_video/1/vid/avc1/640x360/a.mp4",
                            832_000,
                        )
                    )
                    .put(
                        mp4Variant(
                            "https://video.twimg.com/amplify_video/1/vid/avc1/1280x720/b.mp4",
                            2_176_000,
                        )
                    )
                    .put(
                        mp4Variant(
                            "https://video.twimg.com/amplify_video/1/vid/avc1/1920x1080/c.mp4",
                            10_368_000,
                        )
                    ),
            )
        val root = baseTweet().put(
            "mediaDetails",
            JSONArray().put(
                JSONObject()
                    .put("type", "video")
                    .put("media_url_https", "https://pbs.twimg.com/media/poster.png")
                    .put("video_info", info)
            ),
        )

        val media = success(root)

        assertTrue(media.hasVideo)
        assertEquals(
            "https://video.twimg.com/amplify_video/1/vid/avc1/1920x1080/c.mp4",
            media.videoUrl,
        )
        assertEquals(3, media.videoCandidates.size)
        assertEquals(10_368_000L, media.videoCandidates[0].bitrate)
        assertEquals(1920, media.videoCandidates[0].width)
        assertEquals(1080, media.videoCandidates[0].height)
        assertEquals(VideoSourceKind.ORIGINAL, media.videoCandidates[0].sourceKind)
        assertFalse(media.videoCandidates[0].watermarkRisk)
        assertEquals(71_716L, media.durationMs)
        assertEquals("https://pbs.twimg.com/media/poster.png", media.coverUrl)
        assertEquals("png", media.coverExtension)
        assertTrue(media.images.isEmpty())
    }

    /** Ensures animated_gif maps poster plus MP4 stream into the existing Live Photo model. */
    @Test
    fun `maps animated gif to live photo stream`() {
        val root = baseTweet()
            .put("text", "Looping animation")
            .put(
                "mediaDetails",
                JSONArray().put(
                    JSONObject()
                        .put("type", "animated_gif")
                        .put("media_url_https", "https://pbs.twimg.com/tweet_video_thumb/gif.jpg")
                        .put(
                            "original_info",
                            JSONObject().put("width", 800).put("height", 800),
                        )
                        .put(
                            "video_info",
                            JSONObject().put(
                                "variants",
                                JSONArray().put(
                                    JSONObject()
                                        .put("content_type", "video/mp4")
                                        .put("bitrate", 0)
                                        .put(
                                            "url",
                                            "https://video.twimg.com/tweet_video/gif.mp4",
                                        )
                                ),
                            ),
                        ),
                ),
            )

        val media = success(root)
        val image = media.images.single()

        assertFalse(media.hasVideo)
        assertTrue(media.hasImages)
        assertEquals("https://pbs.twimg.com/tweet_video_thumb/gif.jpg", image.url)
        assertEquals("https://video.twimg.com/tweet_video/gif.mp4", image.livePhotoUrl)
        assertEquals(800, image.width)
        assertEquals(800, image.height)
        assertEquals(image.url, media.coverUrl)
    }

    /** Ensures payloads exposing only root video variants still map MP4 candidates. */
    @Test
    fun `falls back to root video variants`() {
        val root = baseTweet().put(
            "video",
            JSONObject()
                .put("contentType", "media_entity")
                .put("durationMs", 12_000)
                .put("poster", "https://pbs.twimg.com/media/root-poster.jpg")
                .put(
                    "variants",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("type", "video/mp4")
                                .put(
                                    "src",
                                    "https://video.twimg.com/vid/avc1/480x270/low.mp4",
                                )
                        )
                        .put(
                            JSONObject()
                                .put("type", "video/mp4")
                                .put(
                                    "src",
                                    "https://video.twimg.com/vid/avc1/1280x720/high.mp4",
                                )
                        ),
                ),
        )

        val media = success(root)

        assertEquals("https://video.twimg.com/vid/avc1/1280x720/high.mp4", media.videoUrl)
        assertEquals(1280, media.videoCandidates.first().width)
        assertEquals(720, media.videoCandidates.first().height)
        assertEquals(12_000L, media.durationMs)
        assertEquals("https://pbs.twimg.com/media/root-poster.jpg", media.coverUrl)
    }

    /** Ensures empty syndication payloads are reported as unavailable rather than parse crashes. */
    @Test
    fun `returns unavailable for empty payload`() {
        val failure = TwitterSyndicationParser.parse("{}", url()) as ParseResult.Failure

        assertEquals(ParseFailureType.CONTENT_UNAVAILABLE, failure.error.type)
        assertFalse(failure.error.isRetryable)
    }

    /** Ensures restricted statuses return an explicit login-required failure. */
    @Test
    fun `reports tombstone as auth required`() {
        val failure = TwitterSyndicationParser.parse(
            """{"__typename":"TweetTombstone","tombstone":{}}""",
            url(),
        ) as ParseResult.Failure

        assertEquals(ParseFailureType.AUTH_REQUIRED, failure.error.type)
        assertFalse(failure.error.isRetryable)
    }

    /** Ensures text-only tweets return a dedicated non-retryable no-media failure. */
    @Test
    fun `returns no media for text only tweet`() {
        val root = baseTweet().put("text", "Text only")

        val failure = TwitterSyndicationParser.parse(root.toString(), url()) as ParseResult.Failure

        assertEquals(ParseFailureType.NO_MEDIA, failure.error.type)
        assertFalse(failure.error.isRetryable)
    }

    /** Ensures malformed JSON is classified as a retryable response-contract failure. */
    @Test
    fun `reports malformed json as response changed`() {
        val failure = TwitterSyndicationParser.parse("not-json", url()) as ParseResult.Failure

        assertEquals(ParseFailureType.RESPONSE_CHANGED, failure.error.type)
        assertTrue(failure.error.isRetryable)
    }

    private fun success(root: JSONObject) =
        (TwitterSyndicationParser.parse(root.toString(), url()) as ParseResult.Success).media

    private fun baseTweet(): JSONObject = JSONObject()
        .put("__typename", "Tweet")
        .put("id_str", ID)
        .put("text", "")
        .put(
            "user",
            JSONObject()
                .put("id_str", "42")
                .put("name", "Example User")
                .put("screen_name", "example")
                .put(
                    "profile_image_url_https",
                    "http://pbs.twimg.com/profile_images/1/avatar_normal.jpg",
                ),
        )

    private fun mp4Variant(url: String, bitrate: Long): JSONObject = JSONObject()
        .put("content_type", "video/mp4")
        .put("bitrate", bitrate)
        .put("url", url)

    private fun url(): String = "https://x.com/example/status/$ID"

    private companion object {
        const val ID = "1234567890123456789"
    }
}
