/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 DCRimbaud
 * Author: DCRimbaud
 *
 * Defines user preference flows for saving, parsing, and language.
 */
package com.douyin.data.settings

import kotlinx.coroutines.flow.StateFlow

/**
 * Settings repository contract for global preference flows.
 */
interface SettingsRepository {

    /** Whether completed downloads are copied to the public Downloads collection. */
    val autoSaveToDownloads: StateFlow<Boolean>

    /** Auto-parse links received through Android's share sheet. */
    val autoParseSharedLinks: StateFlow<Boolean>

    /** Current app-language preference. */
    val appLanguage: StateFlow<AppLanguage>

    /** Persists whether completed downloads are copied to public Downloads. */
    fun setAutoSave(value: Boolean)
    /** Persists whether supported shared text starts parsing automatically. */
    fun setAutoParseSharedLinks(value: Boolean)
    /** Persists the app-language choice; the activity applies it on recreation. */
    fun setAppLanguage(language: AppLanguage)
}
