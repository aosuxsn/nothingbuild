package com.aiscreentranslator

import android.app.Application
import android.util.Log
import com.aiscreentranslator.data.ai.AiScreenAssistantEngine
import com.aiscreentranslator.data.ai.TranslationEngine
import com.aiscreentranslator.data.local.db.AppDatabase
import com.aiscreentranslator.data.local.db.GlossaryEntity
import com.aiscreentranslator.data.local.db.McpServerEntity
import com.aiscreentranslator.data.local.db.TranslationHistoryEntity
import com.aiscreentranslator.data.local.preferences.SecureCredentialStore
import com.aiscreentranslator.data.local.preferences.SettingsRepository
import com.aiscreentranslator.data.mcp.EmbeddedMcpServer
import com.aiscreentranslator.data.mcp.McpClient
import com.aiscreentranslator.data.mcp.McpManager
import com.aiscreentranslator.data.mcp.McpServerConfig
import com.aiscreentranslator.data.ocr.MlKitOcrEngine
import com.aiscreentranslator.data.ocr.ScreenOcrEngine
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.GlossaryEntry
import com.aiscreentranslator.domain.model.LiveSubtitleItem
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.ServiceStatus
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

class RuntimeTranslatorState {
    private val _serviceStatus = MutableStateFlow(ServiceStatus.STOPPED)
    val serviceStatus: StateFlow<ServiceStatus> = _serviceStatus.asStateFlow()

    private val _captureMode = MutableStateFlow(CaptureMode.INSTANT)
    val captureMode: StateFlow<CaptureMode> = _captureMode.asStateFlow()

    private val _latestResult = MutableStateFlow<TranslationResult?>(null)
    val latestResult: StateFlow<TranslationResult?> = _latestResult.asStateFlow()

    private val _latestError = MutableStateFlow<TranslationError?>(null)
    val latestError: StateFlow<TranslationError?> = _latestError.asStateFlow()

    private val _protectedScreenNotice = MutableStateFlow<String?>(null)
    val protectedScreenNotice: StateFlow<String?> = _protectedScreenNotice.asStateFlow()

    private val _liveSubtitles = MutableStateFlow<List<LiveSubtitleItem>>(emptyList())
    val liveSubtitles: StateFlow<List<LiveSubtitleItem>> = _liveSubtitles.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _isOwnAppForeground = MutableStateFlow(false)
    val isOwnAppForeground: StateFlow<Boolean> = _isOwnAppForeground.asStateFlow()

    fun updateServiceStatus(status: ServiceStatus) { _serviceStatus.value = status }
    fun updateCaptureMode(mode: CaptureMode) { _captureMode.value = mode }
    fun publishResult(result: TranslationResult) {
        _latestResult.value = result
        _latestError.value = null
    }
    fun publishError(error: TranslationError?) { _latestError.value = error }
    fun setProtectedScreenNotice(message: String?) { _protectedScreenNotice.value = message }
    fun updateLiveSubtitles(items: List<LiveSubtitleItem>) { _liveSubtitles.value = items }
    fun setBusy(busy: Boolean) { _isBusy.value = busy }
    fun setOwnAppForeground(foreground: Boolean) { _isOwnAppForeground.value = foreground }
}

class AppContainer(application: Application) {
    // Background work must never be able to take the whole app down: log instead of crashing the process.
    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, t -> Log.e("AppContainer", "Unhandled background error", t) }
    )

    val database: AppDatabase = AppDatabase.getInstance(application)
    val historyDao = database.translationHistoryDao()
    val glossaryDao = database.glossaryDao()
    val mcpServerDao = database.mcpServerDao()

    val settingsRepository = SettingsRepository(application)
    val credentialStore = SecureCredentialStore(application)
    val contextMemory = ContextMemoryManager()
    val runtimeState = RuntimeTranslatorState()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .build()

    val assistantEngine = AiScreenAssistantEngine(okHttpClient)

    // Real Built-in MCP Server (Streamable HTTP /mcp + Legacy SSE /sse + CORS + optional Wi-Fi LAN)
    // Connects BOTH to external AI apps (Claude, Cursor, Windsurf, Gemini, ChatGPT, Cherry Studio)
    // AND serves internally so users without an API key can translate immediately!
    val embeddedMcpServer = EmbeddedMcpServer(
        httpClient = okHttpClient,
        bridge = EmbeddedMcpServer.AppMcpBridge(
            getLatestScreen = {
                val res = runtimeState.latestResult.value
                if (res == null) null
                else EmbeddedMcpServer.ScreenSnapshot(
                    originalText = res.originalText,
                    translatedText = res.translatedText,
                    sourceLanguage = res.detectedLanguage.nativeLabel,
                    targetLanguage = res.targetLanguage.nativeLabel,
                    providerName = res.providerName,
                    serviceStatus = runtimeState.serviceStatus.value.name,
                    timestampMs = res.timestampMs
                )
            },
            getLiveSubtitles = {
                runtimeState.liveSubtitles.value.map { sub ->
                    EmbeddedMcpServer.SubtitleSnapshot(
                        originalText = sub.originalText,
                        translatedText = sub.translatedText,
                        timestampMs = sub.timestampMs
                    )
                }
            },
            searchHistory = { query, limit ->
                runCatching {
                    kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                        val rows = if (query.isBlank()) historyDao.getRecentOnce(limit)
                        else historyDao.searchOnce(query, limit)
                        rows.map { r ->
                            EmbeddedMcpServer.HistorySnapshot(
                                originalText = r.originalText,
                                translatedText = r.translatedText,
                                sourceLanguage = r.sourceLanguage,
                                targetLanguage = r.targetLanguage,
                                timestampMs = r.timestampMs,
                                isFavorite = r.isFavorite
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            },
            getUserGlossary = {
                runCatching {
                    kotlinx.coroutines.runBlocking(Dispatchers.IO) { loadUserGlossary() }
                }.getOrDefault(emptyList())
            },
            addGlossaryTerm = { src, tgt, cat, game ->
                runCatching {
                    kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                        addGlossaryEntry(src, tgt, cat, game)
                        true
                    }
                }.getOrDefault(false)
            },
            askScreenAi = { question, screenText, targetCode ->
                runCatching {
                    kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                        val s = settingsRepository.getCurrentSettings()
                        val key = credentialStore.getApiKey()
                        val target = com.aiscreentranslator.domain.model.TargetLanguage.fromCode(targetCode)
                        assistantEngine.ask(
                            question = question,
                            screenOcrText = screenText,
                            screenImageBase64 = null,
                            history = emptyList(),
                            targetLanguage = target,
                            config = s.aiConfig,
                            apiKey = key
                        ).answerText
                    }
                }.getOrNull()
            }
        )
    )

    val mcpClient = McpClient(okHttpClient)
    val mcpManager = McpManager(
        mcpClient = mcpClient,
        loadServers = {
            mcpServerDao.getAllOnce().map { it.toConfig() }
        },
        loadTokenForServer = { serverId ->
            credentialStore.getMcpToken(serverId)
        }
    )

    val ocrEngine: ScreenOcrEngine = MlKitOcrEngine()
    val translationEngine = TranslationEngine(
        contextMemory = contextMemory,
        okHttpClient = okHttpClient,
        mcpManager = mcpManager
    )

    private val json = Json { ignoreUnknownKeys = true }

    init {
        // Start embedded MCP server with persisted LAN / Bearer Auth settings and ensure internal loopback link exists.
        // Done OFF the main thread (Android Keystore + socket bind can be slow) and fully guarded so a failure here
        // can never stop the app from launching.
        appScope.launch {
            runCatching { startOwnMcpServerWithSavedConfig() }
                .onFailure { Log.e("AppContainer", "Embedded MCP server failed to start", it) }
            runCatching { seedBuiltInFreeMcpServer() }
                .onFailure { Log.e("AppContainer", "Seeding built-in MCP server failed", it) }
        }
    }

    fun startOwnMcpServerWithSavedConfig() {
        val exposeLan = credentialStore.isOwnMcpLanEnabled()
        val authToken = if (credentialStore.isOwnMcpAuthEnabled()) {
            credentialStore.getOrCreateOwnMcpServerToken()
        } else {
            ""
        }
        embeddedMcpServer.start(exposeOnLan = exposeLan, authToken = authToken)
    }

    fun setOwnMcpServerRunning(running: Boolean) {
        if (running) {
            startOwnMcpServerWithSavedConfig()
        } else {
            embeddedMcpServer.stop()
        }
    }

    fun setOwnMcpLanEnabled(enabled: Boolean) {
        credentialStore.setOwnMcpLanEnabled(enabled)
        if (embeddedMcpServer.state.value.isRunning) {
            startOwnMcpServerWithSavedConfig()
        }
    }

    fun setOwnMcpAuthEnabled(enabled: Boolean) {
        credentialStore.setOwnMcpAuthEnabled(enabled)
        val token = if (enabled) credentialStore.getOrCreateOwnMcpServerToken() else ""
        embeddedMcpServer.updateAuth(token)
    }

    fun regenerateOwnMcpToken(): String {
        val newToken = credentialStore.regenerateOwnMcpServerToken()
        if (credentialStore.isOwnMcpAuthEnabled()) {
            embeddedMcpServer.updateAuth(newToken)
        }
        return newToken
    }

    private suspend fun seedBuiltInFreeMcpServer() {
        val existing = mcpServerDao.getAllOnce()
        val builtinUrl = embeddedMcpServer.endpointUrl
        val alreadyHasBuiltin = existing.any {
            it.name == EmbeddedMcpServer.DEFAULT_SERVER_NAME || it.serverUrl.contains("127.0.0.1")
        }
        if (!alreadyHasBuiltin) {
            val id = mcpServerDao.upsert(
                McpServerEntity(
                    name = EmbeddedMcpServer.DEFAULT_SERVER_NAME,
                    serverUrl = builtinUrl,
                    enabled = true,
                    authHeaderName = "Authorization",
                    preferredToolName = EmbeddedMcpServer.TOOL_TRANSLATE
                )
            )
            mcpManager.connectServer(
                McpServerConfig(
                    id = id,
                    name = EmbeddedMcpServer.DEFAULT_SERVER_NAME,
                    serverUrl = builtinUrl,
                    enabled = true,
                    preferredToolName = EmbeddedMcpServer.TOOL_TRANSLATE
                )
            )
        } else {
            val builtin = existing.first {
                it.name == EmbeddedMcpServer.DEFAULT_SERVER_NAME || it.serverUrl.contains("127.0.0.1")
            }
            if (builtin.serverUrl != builtinUrl) {
                mcpServerDao.upsert(builtin.copy(serverUrl = builtinUrl))
            }
            if (builtin.enabled) {
                mcpManager.connectServer(builtin.copy(serverUrl = builtinUrl).toConfig())
            }
        }
    }

    suspend fun performTranslation(
        request: TranslationRequest,
        saveToHistoryIfEnabled: Boolean = true
    ): TranslationOutcome {
        val settings = settingsRepository.getCurrentSettings()
        val apiKey = credentialStore.getApiKey()
        val userGlossary = loadUserGlossary()

        val outcome = translationEngine.translate(
            rawRequest = request,
            config = settings.aiConfig,
            apiKey = apiKey,
            glossaryEntries = userGlossary,
            saveToContext = true,
            mcpEnabled = settings.mcpEnabled,
            mcpIntegrationMode = settings.mcpIntegrationMode,
            fastFreeEngineEnabled = settings.fastFreeEngineEnabled
        )

        handleOutcomeSideEffects(outcome, request.gamingModeEnabled, saveToHistoryIfEnabled && settings.saveTranslationHistory)
        return outcome
    }

    /**
     * Translates ALL screen OCR blocks in 1 fast batch call for Always-On In-Place Overlay!
     */
    suspend fun performBatchOverlayTranslation(
        blocks: List<OcrBlock>,
        detectedLanguage: SourceLanguage,
        saveToHistoryIfEnabled: Boolean = true
    ): Pair<List<TranslatedOverlayBlock>, TranslationOutcome> {
        val settings = settingsRepository.getCurrentSettings()
        val apiKey = credentialStore.getApiKey()
        val userGlossary = loadUserGlossary()
        val effectiveStyle = if (settings.gamingModeEnabled) TranslationStyle.GAMING else settings.translationStyle
        // Preserve AUTO so mixed English+Chinese screens detect language PER BLOCK instead of forcing one language on all blocks!
        val srcLang = if (settings.sourceLanguage == SourceLanguage.AUTO) SourceLanguage.AUTO else settings.sourceLanguage

        val (overlayBlocks, outcome) = translationEngine.translateBlocksForOverlay(
            blocks = blocks,
            sourceLanguage = srcLang,
            targetLanguage = settings.targetLanguage,
            style = effectiveStyle,
            gamingModeEnabled = settings.gamingModeEnabled,
            config = settings.aiConfig,
            apiKey = apiKey,
            glossaryEntries = userGlossary,
            mcpEnabled = settings.mcpEnabled,
            mcpIntegrationMode = settings.mcpIntegrationMode,
            fastFreeEngineEnabled = settings.fastFreeEngineEnabled
        )

        handleOutcomeSideEffects(outcome, settings.gamingModeEnabled, saveToHistoryIfEnabled && settings.saveTranslationHistory)
        return overlayBlocks to outcome
    }

    /**
     * Stage-2 Background Natural AI Refinement for Hybrid Mode!
     * Upgrades visible fast-translated blocks into natural idiomatic translations (using user API key if set,
     * or free keyless AI automatically) and populates the refined cache for future 0ms lookups.
     */
    suspend fun performAiRefinementForOverlay(blocks: List<OcrBlock>): Map<String, String> {
        if (blocks.isEmpty()) return emptyMap()
        val settings = settingsRepository.getCurrentSettings()
        if (settings.aiConfig.demoModeEnabled) return emptyMap()
        val apiKey = credentialStore.getApiKey()
        val userGlossary = loadUserGlossary()
        val effectiveStyle = if (settings.gamingModeEnabled) TranslationStyle.GAMING else settings.translationStyle
        val srcLang = if (settings.sourceLanguage == SourceLanguage.AUTO) SourceLanguage.AUTO else settings.sourceLanguage

        return translationEngine.refineOverlayBlocksWithAi(
            blocks = blocks,
            sourceLanguage = srcLang,
            targetLanguage = settings.targetLanguage,
            style = effectiveStyle,
            gamingModeEnabled = settings.gamingModeEnabled,
            config = settings.aiConfig,
            apiKey = apiKey,
            glossaryEntries = userGlossary
        )
    }

    suspend fun performAiRefinementForSubtitle(
        originalText: String,
        detectedLanguage: SourceLanguage
    ): String? {
        val settings = settingsRepository.getCurrentSettings()
        if (settings.aiConfig.demoModeEnabled) return null
        val apiKey = credentialStore.getApiKey()
        val userGlossary = loadUserGlossary()
        val effectiveStyle = if (settings.gamingModeEnabled) TranslationStyle.GAMING else settings.translationStyle
        val srcLang = if (settings.sourceLanguage == SourceLanguage.AUTO) detectedLanguage else settings.sourceLanguage

        return translationEngine.refineSingleTextWithAi(
            originalText = originalText,
            sourceLanguage = srcLang,
            targetLanguage = settings.targetLanguage,
            style = effectiveStyle,
            gamingModeEnabled = settings.gamingModeEnabled,
            config = settings.aiConfig,
            apiKey = apiKey,
            glossaryEntries = userGlossary
        )
    }

    fun getRefinedHashes(texts: Collection<String>, settings: com.aiscreentranslator.domain.model.AppSettings): Set<String> {
        val effectiveStyle = if (settings.gamingModeEnabled) TranslationStyle.GAMING else settings.translationStyle
        return translationEngine.getRefinedHashes(texts, settings.targetLanguage, effectiveStyle)
    }

    /**
     * Gemini-Style Screen AI Assistant & Answer Mode!
     * Works with Gemini Vision API, OpenRouter / OpenAI, OR Free Built-in Keyless AI!
     */
    suspend fun performAskScreenAi(
        question: String,
        screenOcrText: String,
        screenImageBase64: String? = null,
        history: List<AiScreenAssistantEngine.ChatTurn> = emptyList()
    ): AiScreenAssistantEngine.AssistantAnswer {
        val settings = settingsRepository.getCurrentSettings()
        val apiKey = credentialStore.getApiKey()
        return assistantEngine.ask(
            question = question,
            screenOcrText = screenOcrText,
            screenImageBase64 = screenImageBase64,
            history = history,
            targetLanguage = settings.targetLanguage,
            config = settings.aiConfig,
            apiKey = apiKey
        )
    }

    private suspend fun loadUserGlossary(): List<GlossaryEntry> =
        glossaryDao.getAllOnce().map {
            GlossaryEntry(
                id = it.id,
                sourceTerm = it.sourceTerm,
                targetTerm = it.targetTerm,
                category = it.category,
                gameTitle = it.gameTitle,
                encounterCount = it.encounterCount
            )
        }

    private suspend fun handleOutcomeSideEffects(
        outcome: TranslationOutcome,
        gamingModeEnabled: Boolean,
        shouldSaveHistory: Boolean
    ) {
        when (outcome) {
            is TranslationOutcome.Success -> {
                val res = outcome.result
                runtimeState.publishResult(res)
                if (shouldSaveHistory) {
                    historyDao.insert(
                        TranslationHistoryEntity(
                            originalText = res.originalText,
                            translatedText = res.translatedText,
                            alternativesJson = json.encodeToString(res.alternatives),
                            sourceLanguage = res.detectedLanguage.code,
                            targetLanguage = res.targetLanguage.code,
                            translationStyle = res.style.id,
                            timestampMs = res.timestampMs,
                            providerName = res.providerName,
                            isDemo = res.isDemoResult
                        )
                    )
                }
                if (gamingModeEnabled && res.preservedTerms.isNotEmpty()) {
                    res.preservedTerms.take(5).forEach { term ->
                        glossaryDao.incrementEncounter(term)
                    }
                }
            }
            is TranslationOutcome.Failure -> {
                runtimeState.publishError(outcome.error)
            }
        }
    }

    suspend fun addGlossaryEntry(sourceTerm: String, targetTerm: String, category: String, gameTitle: String) {
        if (sourceTerm.isBlank() || targetTerm.isBlank()) return
        glossaryDao.upsert(
            GlossaryEntity(
                sourceTerm = sourceTerm.trim(),
                targetTerm = targetTerm.trim(),
                category = category.ifBlank { "Gaming" },
                gameTitle = gameTitle.trim()
            )
        )
    }

    suspend fun saveMcpServer(
        name: String,
        url: String,
        authHeaderName: String,
        authToken: String,
        preferredToolName: String
    ): Long {
        val id = mcpServerDao.upsert(
            McpServerEntity(
                name = name.trim().ifBlank { "MCP Server" },
                serverUrl = url.trim(),
                enabled = true,
                authHeaderName = authHeaderName.trim().ifBlank { "Authorization" },
                preferredToolName = preferredToolName.trim()
            )
        )
        if (authToken.isNotBlank()) {
            credentialStore.saveMcpToken(id, authToken)
        }
        return id
    }

    suspend fun deleteMcpServer(id: Long) {
        mcpServerDao.deleteById(id)
        credentialStore.clearMcpToken(id)
        mcpManager.disconnectServer(id)
    }
}

fun McpServerEntity.toConfig(): McpServerConfig = McpServerConfig(
    id = id,
    name = name,
    serverUrl = serverUrl,
    enabled = enabled,
    authHeaderName = authHeaderName,
    preferredToolName = preferredToolName,
    timeoutSeconds = timeoutSeconds
)

class AiScreenTranslatorApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
