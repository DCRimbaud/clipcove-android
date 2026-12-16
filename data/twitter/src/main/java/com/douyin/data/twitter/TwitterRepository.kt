/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Defines the public X/Twitter status resolution port consumed by feature code.
 */
package com.douyin.data.twitter

import com.douyin.core.model.ParseResult

/** X/Twitter public status resolution port. */
interface TwitterRepository {
    suspend fun resolve(url: String): ParseResult
}
