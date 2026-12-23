package com.voiceagent.app.config

import android.content.Context

data class AgentSettings(
    val apiKey: String = "",
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-chat",
    val wakeWord: String = "",
    val autoExecuteSensitive: Boolean = true,
    val contextRepairEnabled: Boolean = true,
    val attachScreenshot: Boolean = false,
    val maxSteps: Int = 15
)

object AgentConfig {
    private const val PREF_NAME = "voice_agent_prefs"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_MODEL = "model"
    private const val KEY_WAKE_WORD = "wake_word"
    private const val KEY_AUTO_SENSITIVE = "auto_sensitive"
    private const val KEY_CONTEXT_REPAIR = "context_repair"
    private const val KEY_ATTACH_SCREENSHOT = "attach_screenshot"
    private const val KEY_MAX_STEPS = "max_steps"

    fun load(context: Context): AgentSettings {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return AgentSettings(
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            baseUrl = prefs.getString(KEY_BASE_URL, "https://api.deepseek.com") ?: "https://api.deepseek.com",
            model = prefs.getString(KEY_MODEL, "deepseek-chat") ?: "deepseek-chat",
            wakeWord = prefs.getString(KEY_WAKE_WORD, "") ?: "",
            autoExecuteSensitive = prefs.getBoolean(KEY_AUTO_SENSITIVE, true),
            contextRepairEnabled = prefs.getBoolean(KEY_CONTEXT_REPAIR, true),
            attachScreenshot = prefs.getBoolean(KEY_ATTACH_SCREENSHOT, false),
            maxSteps = prefs.getInt(KEY_MAX_STEPS, 15).coerceIn(1, 30)
        )
    }

    fun save(context: Context, settings: AgentSettings) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY, settings.apiKey.trim())
            .putString(KEY_BASE_URL, settings.baseUrl.trim().trimEnd('/'))
            .putString(KEY_MODEL, settings.model.trim())
            .putString(KEY_WAKE_WORD, settings.wakeWord.trim())
            .putBoolean(KEY_AUTO_SENSITIVE, settings.autoExecuteSensitive)
            .putBoolean(KEY_CONTEXT_REPAIR, settings.contextRepairEnabled)
            .putBoolean(KEY_ATTACH_SCREENSHOT, settings.attachScreenshot)
            .putInt(KEY_MAX_STEPS, settings.maxSteps.coerceIn(1, 30))
            .apply()
    }
}
