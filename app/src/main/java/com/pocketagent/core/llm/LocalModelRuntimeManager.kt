package com.pocketagent.core.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Abstraction over LiteRT-LM native inference so LocalOnDeviceProvider stays pure JVM unit-testable.
 */
interface LocalInferenceBackend {
    val runtimeState: StateFlow<LocalRuntimeState>
    fun streamGenerate(
        modelPath: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Float,
        maxTokens: Int
    ): Flow<String>
    suspend fun testModel(modelPath: String): ConnectionTestResult
    fun release(reason: String = "manual")
}

sealed interface LocalRuntimeState {
    data object Idle : LocalRuntimeState
    data class Loading(val modelName: String) : LocalRuntimeState
    data class Ready(val modelPath: String, val backendName: String) : LocalRuntimeState
    data class Error(val message: String) : LocalRuntimeState
}

/**
 * Manages a single reusable LiteRT-LM Engine instance off the main thread.
 * Tries GPU acceleration first and falls back to CPU automatically; releases on low memory.
 */
class LocalModelRuntimeManager(
    context: Context
) : LocalInferenceBackend {

    private val appContext = context.applicationContext
    private val engineMutex = Mutex()
    private val _runtimeState = MutableStateFlow<LocalRuntimeState>(LocalRuntimeState.Idle)
    override val runtimeState: StateFlow<LocalRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    private var loadedEngine: Engine? = null
    @Volatile
    private var loadedModelPath: String? = null
    @Volatile
    private var loadedMaxTokens: Int = 0
    @Volatile
    private var loadedBackendName: String = "CPU"

    override fun streamGenerate(
        modelPath: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Float,
        maxTokens: Int
    ): Flow<String> = flow {
        val safeMaxTokens = maxTokens.coerceIn(512, 8_192)
        val engine = getOrLoadEngine(modelPath, safeMaxTokens)
        val sysMsg = systemPrompt.takeIf { it.isNotBlank() }?.let { Message.of(it) }
        val sampler = SamplerConfig(
            topK = 40,
            topP = 0.95,
            temperature = temperature.toDouble().coerceIn(0.0, 2.0),
            seed = 0
        )
        val conversation = engine.createConversation(
            ConversationConfig(
                systemMessage = sysMsg,
                tools = emptyList(),
                samplerConfig = sampler
            )
        )
        try {
            conversation.sendMessageAsync(Message.of(userPrompt)).collect { msg ->
                val text = extractText(msg)
                if (text.isNotEmpty()) {
                    emit(text)
                }
            }
        } finally {
            runCatching { conversation.cancelProcess() }
            runCatching { conversation.close() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun testModel(modelPath: String): ConnectionTestResult = withContext(Dispatchers.IO) {
        val file = File(modelPath)
        if (!file.exists() || !file.isFile || file.length() <= 1_024L) {
            return@withContext ConnectionTestResult(false, 0L, "模型文件不存在或无效：$modelPath")
        }
        val startedAt = System.currentTimeMillis()
        runCatching {
            getOrLoadEngine(file.absolutePath, maxTokens = 2_048)
        }.fold(
            onSuccess = {
                val elapsed = System.currentTimeMillis() - startedAt
                ConnectionTestResult(true, elapsed, "端侧模型已加载就绪（$loadedBackendName · ${elapsed}ms）")
            },
            onFailure = { err ->
                val elapsed = System.currentTimeMillis() - startedAt
                ConnectionTestResult(false, elapsed, "加载失败：${err.message ?: err::class.simpleName}")
            }
        )
    }

    override fun release(reason: String) {
        val engineToClose = loadedEngine
        loadedEngine = null
        loadedModelPath = null
        loadedMaxTokens = 0
        _runtimeState.value = LocalRuntimeState.Idle
        if (engineToClose != null) {
            runCatching { engineToClose.close() }
        }
    }

    private suspend fun getOrLoadEngine(modelPath: String, maxTokens: Int): Engine =
        engineMutex.withLock {
            val file = File(modelPath)
            require(file.exists() && file.isFile && file.length() > 1_024L) {
                "端侧模型文件不存在或损坏：$modelPath"
            }

            val current = loadedEngine
            if (current != null &&
                current.isInitialized() &&
                loadedModelPath == file.absolutePath &&
                loadedMaxTokens >= maxTokens
            ) {
                return@withLock current
            }

            if (current != null) {
                runCatching { current.close() }
                loadedEngine = null
                loadedModelPath = null
                loadedMaxTokens = 0
            }

            _runtimeState.value = LocalRuntimeState.Loading(file.name)
            val cacheDir = File(appContext.cacheDir, "litertlm_cache").apply { mkdirs() }.absolutePath

            var lastError: Throwable? = null
            for (backend in listOf(Backend.GPU, Backend.CPU)) {
                val candidate = runCatching {
                    val config = EngineConfig(
                        modelPath = file.absolutePath,
                        backend = backend,
                        visionBackend = null,
                        audioBackend = null,
                        maxNumTokens = maxTokens,
                        cacheDir = cacheDir
                    )
                    Engine(config).also { it.initialize() }
                }
                if (candidate.isSuccess) {
                    val engine = candidate.getOrThrow()
                    loadedEngine = engine
                    loadedModelPath = file.absolutePath
                    loadedMaxTokens = maxTokens
                    loadedBackendName = backend.name
                    _runtimeState.value = LocalRuntimeState.Ready(file.absolutePath, backend.name)
                    return@withLock engine
                } else {
                    lastError = candidate.exceptionOrNull()
                }
            }

            val msg = "LiteRT-LM 初始化失败：${lastError?.message ?: lastError?.javaClass?.simpleName ?: "未知错误"}"
            _runtimeState.value = LocalRuntimeState.Error(msg)
            throw IllegalStateException(msg, lastError)
        }

    private fun extractText(message: Message): String {
        val textParts = message.contents.filterIsInstance<Content.Text>()
        return if (textParts.isNotEmpty()) {
            textParts.joinToString("") { it.text }
        } else {
            message.toString()
        }
    }
}
