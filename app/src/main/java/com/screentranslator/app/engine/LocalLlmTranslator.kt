package com.screentranslator.app.engine

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.nehuatl.llamacpp.LlamaHelper

class LocalLlmTranslator(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val eventFlow = MutableSharedFlow<LlamaHelper.LLMEvent>(extraBufferCapacity = 64)
    private val mutex = Mutex()

    private var llamaHelper: LlamaHelper? = null
    private var loadedModelUri: String? = null

    @Volatile
    private var pendingLoad: CompletableDeferred<Unit>? = null

    @Volatile
    private var pendingPredict: CompletableDeferred<String>? = null

    init {
        scope.launch {
            eventFlow.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Loaded -> {
                        pendingLoad?.complete(Unit)
                    }
                    is LlamaHelper.LLMEvent.Done -> {
                        pendingPredict?.complete(event.fullText)
                    }
                    is LlamaHelper.LLMEvent.Error -> {
                        val err = IllegalStateException(event.message)
                        pendingLoad?.completeExceptionally(err)
                        pendingPredict?.completeExceptionally(err)
                    }
                    else -> Unit
                }
            }
        }
    }

    suspend fun translateBlocks(
        blocks: List<OcrBlock>,
        sourceLanguage: LanguageOption,
        targetLanguage: LanguageOption,
        modelUri: String
    ): List<TranslatedBlock> = mutex.withLock {
        if (blocks.isEmpty()) return@withLock emptyList()
        require(modelUri.isNotBlank()) { "请先在主界面选择本地 .gguf 模型文件" }

        ensureModelLoaded(modelUri)

        val inputArray = JSONArray().apply {
            blocks.forEachIndexed { index, block ->
                put(
                    JSONObject().apply {
                        put("id", index)
                        put("text", block.text)
                    }
                )
            }
        }

        val systemPrompt = "You are a precise translator. Output only valid JSON without markdown or extra explanation."
        val userPrompt = """
            Translate every item in the JSON array from ${sourceLanguage.displayName} to ${targetLanguage.displayName}.
            Keep the exact same "id" and return ONLY a JSON array in this format:
            [{"id":0,"translated":"..."}]
            Input:
            $inputArray
        """.trimIndent()

        val deferred = CompletableDeferred<String>()
        pendingPredict = deferred
        try {
            llamaHelper?.predict(userPrompt, systemPrompt, true)
            val rawOutput = withTimeout(90_000L) { deferred.await() }
            val translatedById = parseTranslatedMap(rawOutput, blocks.size)

            blocks.mapIndexed { index, block ->
                TranslatedBlock(
                    originalText = block.text,
                    translatedText = translatedById[index] ?: block.text,
                    boundingBox = block.boundingBox,
                    bgColor = block.bgColor,
                    textColor = block.textColor
                )
            }
        } finally {
            if (pendingPredict === deferred) {
                pendingPredict = null
            }
        }
    }

    private suspend fun ensureModelLoaded(modelUri: String) {
        if (loadedModelUri == modelUri && llamaHelper != null) return

        llamaHelper?.release()
        llamaHelper = null
        loadedModelUri = null

        val helper = LlamaHelper(appContext.contentResolver, scope, eventFlow)
        llamaHelper = helper

        val loadDeferred = CompletableDeferred<Unit>()
        pendingLoad = loadDeferred
        try {
            helper.load(modelUri, 2048, "") { _ ->
                loadDeferred.complete(Unit)
            }
            withTimeout(120_000L) { loadDeferred.await() }
            loadedModelUri = modelUri
        } catch (e: Exception) {
            helper.release()
            llamaHelper = null
            loadedModelUri = null
            throw IllegalStateException("本地模型加载失败: ${e.localizedMessage ?: "请确认文件为有效的 .gguf 模型"}", e)
        } finally {
            if (pendingLoad === loadDeferred) {
                pendingLoad = null
            }
        }
    }

    private fun parseTranslatedMap(rawOutput: String, expectedCount: Int): Map<Int, String> {
        val cleaned = rawOutput
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val map = mutableMapOf<Int, String>()
        runCatching {
            val start = cleaned.indexOf('[')
            val end = cleaned.lastIndexOf(']')
            if (start >= 0 && end > start) {
                val arr = JSONArray(cleaned.substring(start, end + 1))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optInt("id", i)
                    val translated = obj.optString("translated").trim()
                    if (translated.isNotBlank()) {
                        map[id] = translated
                    }
                }
            }
        }

        if (map.isEmpty() && expectedCount == 1 && cleaned.isNotBlank()) {
            map[0] = cleaned
        }
        return map
    }

    fun release() {
        pendingLoad?.cancel()
        pendingPredict?.cancel()
        llamaHelper?.release()
        llamaHelper = null
        loadedModelUri = null
        scope.cancel()
    }
}
