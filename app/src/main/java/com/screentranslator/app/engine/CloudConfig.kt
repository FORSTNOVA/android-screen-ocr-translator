package com.screentranslator.app.engine

import android.content.Context

enum class EngineMode(val displayName: String) {
    OFFLINE_MLKIT("纯离线 (Google ML Kit)"),
    LOCAL_GGUF("本地大模型 (GGUF)"),
    CLOUD_VISION_LLM("云端大模型 (高精度识图)")
}

data class CloudConfig(
    val mode: EngineMode = EngineMode.OFFLINE_MLKIT,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val localModelUri: String = "",
    val localModelName: String = ""
)

class CloudConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("translator_config", Context.MODE_PRIVATE)

    fun load(): CloudConfig {
        val modeName = prefs.getString(KEY_MODE, EngineMode.OFFLINE_MLKIT.name)
        val mode = runCatching { EngineMode.valueOf(modeName ?: "") }
            .getOrDefault(EngineMode.OFFLINE_MLKIT)
        return CloudConfig(
            mode = mode,
            baseUrl = prefs.getString(KEY_BASE_URL, "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            model = prefs.getString(KEY_MODEL, "gpt-4o-mini") ?: "gpt-4o-mini",
            localModelUri = prefs.getString(KEY_LOCAL_MODEL_URI, "") ?: "",
            localModelName = prefs.getString(KEY_LOCAL_MODEL_NAME, "") ?: ""
        )
    }

    fun save(config: CloudConfig) {
        prefs.edit()
            .putString(KEY_MODE, config.mode.name)
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim())
            .putString(KEY_LOCAL_MODEL_URI, config.localModelUri.trim())
            .putString(KEY_LOCAL_MODEL_NAME, config.localModelName.trim())
            .apply()
    }

    fun loadLanguages(): Pair<LanguageOption, LanguageOption> {
        val src = prefs.getString(KEY_SOURCE_LANG, LanguageOption.ENGLISH.name)
            ?.let { runCatching { LanguageOption.valueOf(it) }.getOrNull() }
            ?: LanguageOption.ENGLISH
        val tgt = prefs.getString(KEY_TARGET_LANG, LanguageOption.CHINESE.name)
            ?.let { runCatching { LanguageOption.valueOf(it) }.getOrNull() }
            ?: LanguageOption.CHINESE
        return src to tgt
    }

    fun saveLanguages(source: LanguageOption, target: LanguageOption) {
        prefs.edit()
            .putString(KEY_SOURCE_LANG, source.name)
            .putString(KEY_TARGET_LANG, target.name)
            .apply()
    }

    private companion object {
        const val KEY_MODE = "engine_mode"
        const val KEY_BASE_URL = "cloud_base_url"
        const val KEY_API_KEY = "cloud_api_key"
        const val KEY_MODEL = "cloud_model"
        const val KEY_LOCAL_MODEL_URI = "local_model_uri"
        const val KEY_LOCAL_MODEL_NAME = "local_model_name"
        const val KEY_SOURCE_LANG = "source_language"
        const val KEY_TARGET_LANG = "target_language"
    }
}
