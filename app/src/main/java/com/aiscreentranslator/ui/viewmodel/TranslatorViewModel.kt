package com.aiscreentranslator.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aiscreentranslator.AiScreenTranslatorApp
import com.aiscreentranslator.data.local.db.GlossaryEntity
import com.aiscreentranslator.data.local.db.McpServerEntity
import com.aiscreentranslator.data.local.db.TranslationHistoryEntity
import com.aiscreentranslator.data.mcp.McpConnectionStatus
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.AppLanguage
import com.aiscreentranslator.domain.model.AppSettings
import com.aiscreentranslator.domain.model.AppThemeMode
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.LiveSubtitleItem
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.ServiceStatus
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.toConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class TranslatorViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as AiScreenTranslatorApp).container

    val settings: StateFlow<AppSettings> = container.settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val hasApiKey: StateFlow<Boolean> = container.credentialStore.hasApiKey
    val serviceStatus: StateFlow<ServiceStatus> = container.runtimeState.serviceStatus
    val captureMode: StateFlow<CaptureMode> = container.runtimeState.captureMode
    val latestResult: StateFlow<TranslationResult?> = container.runtimeState.latestResult
    val latestError: StateFlow<TranslationError?> = container.runtimeState.latestError
    val protectedScreenNotice: StateFlow<String?> = container.runtimeState.protectedScreenNotice
    val liveSubtitles: StateFlow<List<LiveSubtitleItem>> = container.runtimeState.liveSubtitles
    val isBusy: StateFlow<Boolean> = container.runtimeState.isBusy
    val contextTurnCount: StateFlow<Int> = container.contextMemory.turnCount
    val quotaWarning: StateFlow<String?> = container.translationEngine.quotaWarning

    val recentHistory: StateFlow<List<TranslationHistoryEntity>> = container.historyDao.observeRecent(6)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val glossaryEntries: StateFlow<List<GlossaryEntity>> = container.glossaryDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mcpServers: StateFlow<List<McpServerEntity>> = container.mcpServerDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mcpServerStatuses: StateFlow<Map<Long, McpConnectionStatus>> = container.mcpManager.serverStatuses

    private val _historyQuery = MutableStateFlow("")
    val historyQuery: StateFlow<String> = _historyQuery.asStateFlow()

    private val _favoritesOnly = MutableStateFlow(false)
    val favoritesOnly: StateFlow<Boolean> = _favoritesOnly.asStateFlow()

    val filteredHistory: StateFlow<List<TranslationHistoryEntity>> =
        combine(_historyQuery, _favoritesOnly) { query, favOnly -> query.trim() to favOnly }
            .flatMapLatest { (query, favOnly) ->
                when {
                    query.isNotEmpty() -> container.historyDao.search(query)
                    favOnly -> container.historyDao.observeFavorites()
                    else -> container.historyDao.observeAll()
                }
            }
            .combine(_favoritesOnly) { list, favOnly ->
                if (favOnly) list.filter { it.isFavorite } else list
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    data class InAppAiMessage(
        val id: Long,
        val isUser: Boolean,
        val text: String,
        val providerLabel: String = "",
        val isError: Boolean = false
    )

    private val _manualInputText = MutableStateFlow("")
    val manualInputText: StateFlow<String> = _manualInputText.asStateFlow()

    private val _askAiInput = MutableStateFlow("")
    val askAiInput: StateFlow<String> = _askAiInput.asStateFlow()

    private val _askAiMessages = MutableStateFlow<List<InAppAiMessage>>(emptyList())
    val askAiMessages: StateFlow<List<InAppAiMessage>> = _askAiMessages.asStateFlow()

    private val _askAiLoading = MutableStateFlow(false)
    val askAiLoading: StateFlow<Boolean> = _askAiLoading.asStateFlow()

    private var askAiNextId = 1L

    private val _connectionTestMessage = MutableStateFlow<String?>(null)
    val connectionTestMessage: StateFlow<String?> = _connectionTestMessage.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    fun setManualInputText(text: String) {
        _manualInputText.value = text
    }

    fun setAskAiInput(text: String) {
        _askAiInput.value = text
    }

    fun submitInAppAskAi(
        question: String = _askAiInput.value,
        contextText: String = "",
        displayLabel: String? = null
    ) {
        val cleanQ = question.trim()
        if (cleanQ.isEmpty() || _askAiLoading.value) return
        val visibleUserText = displayLabel?.trim()?.takeIf { it.isNotEmpty() } ?: cleanQ
        if (question == _askAiInput.value) {
            _askAiInput.value = ""
        }
        val priorHistory = _askAiMessages.value
            .filter { !it.isError }
            .takeLast(10)
            .map { com.aiscreentranslator.data.ai.AiScreenAssistantEngine.ChatTurn(it.isUser, it.text) }

        _askAiMessages.value = _askAiMessages.value + InAppAiMessage(
            id = askAiNextId++,
            isUser = true,
            text = visibleUserText
        )

        viewModelScope.launch {
            _askAiLoading.value = true
            try {
                val effectiveContext = contextText.trim().ifEmpty {
                    _manualInputText.value.trim().ifEmpty { latestResult.value?.originalText.orEmpty() }
                }
                val answer = container.performAskScreenAi(
                    question = cleanQ,
                    screenOcrText = effectiveContext,
                    screenImageBase64 = null,
                    history = priorHistory
                )
                _askAiMessages.value = _askAiMessages.value + InAppAiMessage(
                    id = askAiNextId++,
                    isUser = false,
                    text = answer.answerText,
                    providerLabel = "${answer.providerLabel} • ${answer.latencyMs}ms",
                    isError = answer.isError
                )
            } finally {
                _askAiLoading.value = false
            }
        }
    }

    fun clearInAppAskAi() {
        _askAiMessages.value = emptyList()
    }

    fun translateManualText(forceBypassCache: Boolean = false) {
        val text = _manualInputText.value.trim()
        if (text.isEmpty()) return
        val current = settings.value
        viewModelScope.launch {
            container.runtimeState.setBusy(true)
            val request = TranslationRequest(
                text = text,
                sourceLanguageHint = current.sourceLanguage,
                targetLanguage = current.targetLanguage,
                style = current.translationStyle,
                gamingModeEnabled = current.gamingModeEnabled,
                forceBypassCache = forceBypassCache,
                requestAlternatives = true
            )
            container.performTranslation(request, saveToHistoryIfEnabled = true)
            container.runtimeState.setBusy(false)
        }
    }

    fun retranslateLatest() {
        val latest = latestResult.value ?: return
        _manualInputText.value = latest.originalText
        translateManualText(forceBypassCache = true)
    }

    fun clearContext() {
        container.contextMemory.clearContext()
    }

    fun clearLatestError() {
        container.runtimeState.publishError(null)
    }

    // History actions
    fun setHistoryQuery(query: String) { _historyQuery.value = query }
    fun setFavoritesOnly(enabled: Boolean) { _favoritesOnly.value = enabled }

    fun toggleFavorite(item: TranslationHistoryEntity) {
        viewModelScope.launch { container.historyDao.setFavorite(item.id, !item.isFavorite) }
    }

    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch { container.historyDao.deleteById(id) }
    }

    fun clearAllHistory() {
        viewModelScope.launch { container.historyDao.deleteAll() }
    }

    // Gaming Glossary actions
    fun addGlossaryTerm(sourceTerm: String, targetTerm: String, category: String, gameTitle: String) {
        viewModelScope.launch { container.addGlossaryEntry(sourceTerm, targetTerm, category, gameTitle) }
    }

    fun deleteGlossaryTerm(id: Long) {
        viewModelScope.launch { container.glossaryDao.deleteById(id) }
    }

    // MCP Server Management
    fun setMcpEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setMcpEnabled(enabled)
            container.translationEngine.clearCache()
        }
    }

    fun setMcpIntegrationMode(mode: McpIntegrationMode) {
        viewModelScope.launch {
            container.settingsRepository.setMcpIntegrationMode(mode)
            container.translationEngine.clearCache()
        }
    }

    fun addMcpServer(
        name: String,
        url: String,
        authHeaderName: String,
        authToken: String,
        preferredToolName: String
    ) {
        if (url.isBlank()) return
        viewModelScope.launch {
            val id = container.saveMcpServer(name, url, authHeaderName, authToken, preferredToolName)
            val saved = container.mcpServerDao.getAllOnce().firstOrNull { it.id == id }
            if (saved != null) {
                container.mcpManager.connectServer(saved.toConfig())
            }
        }
    }

    fun toggleMcpServer(server: McpServerEntity, enabled: Boolean) {
        viewModelScope.launch {
            container.mcpServerDao.setEnabled(server.id, enabled)
            if (!enabled) container.mcpManager.disconnectServer(server.id)
        }
    }

    fun connectMcpServer(server: McpServerEntity) {
        viewModelScope.launch {
            container.mcpManager.connectServer(server.toConfig())
        }
    }

    fun setMcpPreferredTool(serverId: Long, toolName: String) {
        viewModelScope.launch {
            container.mcpServerDao.setPreferredTool(serverId, toolName)
        }
    }

    fun deleteMcpServer(id: Long) {
        viewModelScope.launch { container.deleteMcpServer(id) }
    }

    // Settings updates
    fun selectProvider(provider: AiProviderType) {
        viewModelScope.launch { container.settingsRepository.updateProvider(provider) }
    }

    fun saveAiConfig(config: AiConfig) {
        viewModelScope.launch {
            container.settingsRepository.updateAiConfig(config)
            container.translationEngine.clearCache()
        }
    }

    fun saveApiKey(rawKey: String) {
        container.credentialStore.saveApiKey(rawKey)
        container.translationEngine.clearCache()
    }

    fun clearApiKey() {
        container.credentialStore.clearApiKey()
    }

    /**
     * Bug-fix: tests the user's CURRENT draft config & draft API key immediately (instead of stale saved values).
     */
    fun testApiConnection(draftConfig: AiConfig? = null, draftApiKey: String? = null) {
        viewModelScope.launch {
            _isTestingConnection.value = true
            _connectionTestMessage.value = null
            val effectiveConfig = draftConfig ?: settings.value.aiConfig
            val effectiveKey = if (!draftApiKey.isNullOrBlank()) draftApiKey.trim() else container.credentialStore.getApiKey()
            val outcome = container.translationEngine.testConnection(
                config = effectiveConfig,
                apiKey = effectiveKey,
                targetLanguage = settings.value.targetLanguage
            )
            _connectionTestMessage.value = when (outcome) {
                is TranslationOutcome.Success ->
                    "✓ OK (${outcome.result.providerName}, ${outcome.result.latencyMs}ms): \"${outcome.result.translatedText}\""
                is TranslationOutcome.Failure ->
                    "✕ ${outcome.error.userMessage}"
            }
            _isTestingConnection.value = false
        }
    }

    fun setDemoMode(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setDemoMode(enabled) }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch { container.settingsRepository.setAppLanguage(language) }
    }

    fun setSourceLanguage(language: SourceLanguage) {
        viewModelScope.launch {
            container.settingsRepository.setSourceLanguage(language)
            container.translationEngine.clearCache()
        }
    }

    fun setTargetLanguage(language: TargetLanguage) {
        viewModelScope.launch {
            container.settingsRepository.setTargetLanguage(language)
            container.translationEngine.clearCache()
        }
    }

    fun swapSourceAndTargetLanguages() {
        val current = settings.value
        val newSource = SourceLanguage.fromCode(current.targetLanguage.code)
        val newTarget = if (current.sourceLanguage == SourceLanguage.AUTO) {
            if (current.targetLanguage == TargetLanguage.THAI) TargetLanguage.ENGLISH else TargetLanguage.THAI
        } else {
            TargetLanguage.fromCode(current.sourceLanguage.code)
        }
        viewModelScope.launch {
            container.settingsRepository.setSourceLanguage(newSource)
            container.settingsRepository.setTargetLanguage(newTarget)
            container.translationEngine.clearCache()
        }
    }

    fun setTranslationStyle(style: TranslationStyle) {
        viewModelScope.launch { container.settingsRepository.setTranslationStyle(style) }
    }

    val builtInMcpUrl: String get() = container.embeddedMcpServer.endpointUrl
    val ownMcpServerState: StateFlow<com.aiscreentranslator.data.mcp.EmbeddedMcpServer.ServerState> =
        container.embeddedMcpServer.state

    fun setOwnMcpServerRunning(running: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.setOwnMcpServerRunning(running)
        }
    }

    fun setOwnMcpLanEnabled(enabled: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.setOwnMcpLanEnabled(enabled)
        }
    }

    fun setOwnMcpAuthEnabled(enabled: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.setOwnMcpAuthEnabled(enabled)
        }
    }

    fun regenerateOwnMcpToken() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.regenerateOwnMcpToken()
        }
    }

    fun refreshOwnMcpLanIp() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.embeddedMcpServer.refreshLanIp()
        }
    }

    fun buildOwnMcpClientConfigJson(useSse: Boolean = false): String =
        container.embeddedMcpServer.buildClientConfigJson(useSse = useSse)

    fun setPerformanceMode(mode: PerformanceMode) {
        viewModelScope.launch { container.settingsRepository.setPerformanceMode(mode) }
    }

    fun setOverlayDisplayStyle(style: com.aiscreentranslator.domain.model.OverlayDisplayStyle) {
        viewModelScope.launch { container.settingsRepository.setOverlayDisplayStyle(style) }
    }

    fun setFastFreeEngineEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setFastFreeEngineEnabled(enabled)
            container.translationEngine.clearCache()
        }
    }

    fun setGamingMode(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setGamingMode(enabled) }
    }

    fun updateOverlaySettings(sizeDp: Int, buttonOpacity: Float, liveOpacity: Float, showOriginal: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateOverlaySettings(sizeDp, buttonOpacity, liveOpacity, showOriginal)
        }
    }

    fun updateOcrSettings(smallTextBoost: Boolean, minConfidence: Float, suppressDuplicates: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.updateOcrSettings(smallTextBoost, minConfidence, suppressDuplicates)
        }
    }

    fun setSaveHistory(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setSaveHistory(enabled) }
    }

    fun acceptPrivacyNotice() {
        viewModelScope.launch { container.settingsRepository.setPrivacyNoticeAccepted(true) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { container.settingsRepository.setThemeMode(mode) }
    }

    fun setGlassFrost(frost: Float) {
        viewModelScope.launch { container.settingsRepository.setGlassFrost(frost) }
    }

    fun setFloatingButtonStyle(style: com.aiscreentranslator.domain.model.FloatingButtonStyle) {
        viewModelScope.launch { container.settingsRepository.setFloatingButtonStyle(style) }
    }

    fun setFloatingButtonAccentColor(argb: Int) {
        viewModelScope.launch { container.settingsRepository.setFloatingButtonAccentColor(argb) }
    }

    fun updateOverlayTextStyle(style: com.aiscreentranslator.domain.model.OverlayTextStyleConfig) {
        viewModelScope.launch { container.settingsRepository.updateOverlayTextStyle(style) }
    }

    fun applyOverlayTextStylePreset(preset: com.aiscreentranslator.domain.model.OverlayTextStylePreset) {
        viewModelScope.launch { container.settingsRepository.updateOverlayTextStyle(preset.config) }
    }
}
