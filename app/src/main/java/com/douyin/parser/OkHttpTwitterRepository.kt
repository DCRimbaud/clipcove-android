/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Fetches public X/Twitter status payloads with OkHttp and delegates normalization to data:twitter.
 */
package com.douyin.parser

import android.util.Log
import com.douyin.core.common.diagnostics.DiagnosticSanitizer
import com.douyin.core.model.ParseFailure
import com.douyin.core.model.ParseFailureType
import com.douyin.core.model.ParseResult
import com.douyin.data.twitter.TwitterRepository
import com.douyin.data.twitter.TwitterSyndicationParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Public X/Twitter syndication adapter backed by the app's OkHttp client. */
class OkHttpTwitterRepository(
    private val client: OkHttpClient = defaultClient(),
) : TwitterRepository {

    override suspend fun resolve(url: String): ParseResult = withContext(Dispatchers.IO) {
        val statusId = TwitterSyndicationParser.extractStatusId(url)
            ?: return@withContext ParseResult.Failure(
                ParseFailure(
                    ParseFailureType.INVALID_LINK,
                    "无法识别 Twitter/X 推文链接",
                )
            )
        val requestUrl = "$BASE_URL?id=$statusId&lang=en&token=${syndicationToken(statusId)}"
        try {
            val request = Request.Builder()
                .url(requestUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://platform.twitter.com/")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                Log.d(TAG, "Twitter status id=$statusId http=${response.code} bytes=${body.length}")
                when {
                    response.code == 401 || response.code == 403 ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.AUTH_REQUIRED,
                                "这条推文需要登录或当前账号无权访问",
                                "HTTP ${response.code}",
                            )
                        )
                    response.code == 429 ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.RISK_CONTROL,
                                "Twitter/X 暂时限制了访问，请稍后重试",
                                "HTTP ${response.code}",
                            )
                        )
                    response.code == 404 || response.code == 410 ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.CONTENT_UNAVAILABLE,
                                "推文不存在、受保护或当前不可见",
                                "HTTP ${response.code}",
                            )
                        )
                    response.code >= 500 ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.NETWORK,
                                "Twitter/X 服务暂时不可用，请稍后重试",
                                "HTTP ${response.code}",
                            )
                        )
                    !response.isSuccessful ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.RESPONSE_CHANGED,
                                "Twitter/X 返回异常响应",
                                "HTTP ${response.code}",
                            )
                        )
                    body.isBlank() ->
                        ParseResult.Failure(
                            ParseFailure(
                                ParseFailureType.RESPONSE_CHANGED,
                                "Twitter/X 返回了空白响应",
                                "bytes=0",
                            )
                        )
                    else -> TwitterSyndicationParser.parse(body, url)
                }
            }
        } catch (e: IOException) {
            Log.w(
                TAG,
                "Twitter status fetch failed id=$statusId: ${DiagnosticSanitizer.sanitize(e.message)}",
            )
            ParseResult.Failure(
                ParseFailure(
                    ParseFailureType.NETWORK,
                    "连接 Twitter/X 失败，请检查网络或 VPN 后重试",
                    e.message,
                )
            )
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Unexpected Twitter resolver failure: ${e::class.java.simpleName}: " +
                    DiagnosticSanitizer.sanitize(e.message),
            )
            ParseResult.Failure(
                ParseFailure(
                    ParseFailureType.UNKNOWN,
                    "Twitter/X 解析失败，请稍后重试",
                    e.message,
                )
            )
        }
    }

    private fun syndicationToken(statusId: String): String {
        val value = ((statusId.toDoubleOrNull() ?: 1.0) / 1e15) * Math.PI
        val whole = value.toLong().coerceAtLeast(1L)
        val fraction = (value - whole).coerceIn(0.0, 0.999999999999)
        val fractionCode = (fraction * 1_000_000_000_000.0)
            .toLong()
            .coerceAtLeast(1L)
            .toString(36)
        return (whole.toString(36) + fractionCode)
            .replace("0", "")
            .ifBlank { "1" }
    }

    private companion object {
        const val BASE_URL = "https://cdn.syndication.twimg.com/tweet-result"
        const val TAG = "TwitterRepository"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

        /** Creates the bounded client used for public status metadata requests. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
