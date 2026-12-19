package com.aiscreentranslator.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.BuildConfig
import com.aiscreentranslator.data.mcp.EmbeddedMcpServer
import com.aiscreentranslator.data.mcp.McpConnectionStatus
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.AppLanguage
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.FormatColorText
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import com.aiscreentranslator.domain.model.AppThemeMode
import com.aiscreentranslator.domain.model.FloatingButtonStyle
import com.aiscreentranslator.domain.model.OverlayBgMode
import com.aiscreentranslator.domain.model.OverlayFontFamily
import com.aiscreentranslator.domain.model.OverlayTextStylePreset
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.ui.i18n.LocalAppStrings
import com.aiscreentranslator.ui.theme.CyanGlow
import com.aiscreentranslator.ui.theme.GlassCard
import com.aiscreentranslator.ui.theme.LiquidBlue
import com.aiscreentranslator.ui.theme.LiquidGlassSlider
import com.aiscreentranslator.ui.theme.LiquidGlassSwitch
import com.aiscreentranslator.ui.theme.LocalLiquidGlass
import com.aiscreentranslator.ui.theme.OrbViolet
import com.aiscreentranslator.ui.theme.SectionHeader
import com.aiscreentranslator.ui.theme.StatusError
import com.aiscreentranslator.ui.theme.StatusPill
import com.aiscreentranslator.ui.theme.StatusSuccess
import com.aiscreentranslator.ui.theme.StatusWarning
import com.aiscreentranslator.ui.viewmodel.TranslatorViewModel
import kotlin.math.roundToInt
import androidx.compose.material3.Slider

@Composable
fun SettingsScreen(viewModel: TranslatorViewModel) {
    val context = LocalContext.current
    val s = LocalAppStrings.current
    val lg = LocalLiquidGlass.current
    val accent = if (lg.isDark) CyanGlow else LiquidBlue

    val settings by viewModel.settings.collectAsState()
    val hasApiKey by viewModel.hasApiKey.collectAsState()
    val testMessage by viewModel.connectionTestMessage.collectAsState()
    val isTesting by viewModel.isTestingConnection.collectAsState()
    val mcpServers by viewModel.mcpServers.collectAsState()
    val mcpStatuses by viewModel.mcpServerStatuses.collectAsState()
    val ownMcpState by viewModel.ownMcpServerState.collectAsState()

    var showOwnMcpToken by remember { mutableStateOf(false) }

    fun copyText(label: String, text: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
    }

    var endpointDraft by remember(settings.aiConfig.endpoint) { mutableStateOf(settings.aiConfig.endpoint) }
    var modelDraft by remember(settings.aiConfig.modelName) { mutableStateOf(settings.aiConfig.modelName) }
    var apiKeyDraft by remember { mutableStateOf("") }
    var tempDraft by remember(settings.aiConfig.temperature) { mutableFloatStateOf(settings.aiConfig.temperature) }
    // Unlimited Max Tokens text draft: blank = Unlimited/Auto, or ANY positive integer!
    var maxTokensDraft by remember(settings.aiConfig.maxTokens) {
        mutableStateOf(settings.aiConfig.maxTokens?.takeIf { it > 0 }?.toString() ?: "")
    }
    var timeoutDraft by remember(settings.aiConfig.timeoutSeconds) { mutableIntStateOf(settings.aiConfig.timeoutSeconds) }
    var useProxyDraft by remember(settings.aiConfig.useBackendProxy) { mutableStateOf(settings.aiConfig.useBackendProxy) }
    var showAddMcpDialog by remember { mutableStateOf(false) }

    LaunchedEffect(settings.aiConfig) {
        endpointDraft = settings.aiConfig.endpoint
        modelDraft = settings.aiConfig.modelName
        tempDraft = settings.aiConfig.temperature
        maxTokensDraft = settings.aiConfig.maxTokens?.takeIf { it > 0 }?.toString() ?: ""
        timeoutDraft = settings.aiConfig.timeoutSeconds
        useProxyDraft = settings.aiConfig.useBackendProxy
    }

    fun buildDraftAiConfig(): AiConfig {
        val parsedMaxTokens = maxTokensDraft.trim().toIntOrNull()?.takeIf { it > 0 }
        return settings.aiConfig.copy(
            endpoint = endpointDraft.trim(),
            modelName = modelDraft.trim(),
            temperature = tempDraft,
            maxTokens = parsedMaxTokens,
            timeoutSeconds = timeoutDraft,
            useBackendProxy = useProxyDraft
        )
    }

    if (showAddMcpDialog) {
        AddMcpServerDialog(
            onAdd = { name, url, header, token, tool ->
                viewModel.addMcpServer(name, url, header, token, tool)
                showAddMcpDialog = false
            },
            onDismiss = { showAddMcpDialog = false }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Liquid Glass Theme & Frost Control (directly matching liquid_glass.html!)
        item {
            GlassCard {
                SectionHeader(
                    title = s.liquidGlassHeader,
                    icon = Icons.Rounded.BlurOn,
                    subtitle = s.liquidGlassSubtitle
                )
                Spacer(modifier = Modifier.height(10.dp))
                SettingSwitchRow(
                    title = s.darkModeSwitchLabel,
                    subtitle = if (lg.isDark) "Dark (#0C1030)" else "Light (#F7F9FF)",
                    checked = settings.themeMode == AppThemeMode.LIQUID_GLASS_DARK || (settings.themeMode == AppThemeMode.SYSTEM && lg.isDark),
                    onCheckedChange = { dark ->
                        viewModel.setThemeMode(if (dark) AppThemeMode.LIQUID_GLASS_DARK else AppThemeMode.LIQUID_GLASS_LIGHT)
                    }
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            label = { Text(mode.thaiLabel) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(s.glassFrostLabel, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                    Text("${(settings.glassFrost * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = accent)
                }
                LiquidGlassSlider(
                    value = settings.glassFrost,
                    onValueChange = { viewModel.setGlassFrost(it) },
                    valueRange = 0f..1f
                )
            }
        }

        // 2. App Language & Translation Languages (Source + Target)
        item {
            GlassCard {
                SectionHeader(
                    title = s.appLanguageHeader,
                    icon = Icons.Rounded.Language,
                    subtitle = s.appLanguageSubtitle
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text("App UI Language", style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppLanguage.entries.forEach { appLang ->
                        FilterChip(
                            selected = settings.appLanguage == appLang,
                            onClick = { viewModel.setAppLanguage(appLang) },
                            label = { Text(appLang.nativeName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(s.sourceLangLabel, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SourceLanguage.entries.forEach { src ->
                        FilterChip(
                            selected = settings.sourceLanguage == src,
                            onClick = { viewModel.setSourceLanguage(src) },
                            label = { Text(src.nativeLabel) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(s.targetLangLabel, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TargetLanguage.entries.forEach { tgt ->
                        FilterChip(
                            selected = settings.targetLanguage == tgt,
                            onClick = { viewModel.setTargetLanguage(tgt) },
                            label = { Text(tgt.nativeLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OrbViolet.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else OrbViolet
                            )
                        )
                    }
                }
            }
        }

        // 3. AI Provider & Unlimited Max Tokens Configuration
        item {
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(title = s.settingsAiHeader, icon = Icons.Rounded.Key, modifier = Modifier.weight(1f))
                    StatusPill(
                        label = if (hasApiKey) s.keySavedBadge else s.keyMissingBadge,
                        color = if (hasApiKey) StatusSuccess else StatusWarning
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AiProviderType.entries.forEach { provider ->
                        FilterChip(
                            selected = settings.aiConfig.providerType == provider,
                            onClick = { viewModel.selectProvider(provider) },
                            label = { Text(provider.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = endpointDraft,
                    onValueChange = { endpointDraft = it },
                    label = { Text(s.endpointLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = liquidFieldColors()
                )

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    label = { Text(if (hasApiKey) s.apiKeyLabelSaved else s.apiKeyLabelNew) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = liquidFieldColors()
                )

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelDraft,
                    onValueChange = { modelDraft = it },
                    label = { Text(s.modelNameLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = liquidFieldColors()
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    settings.aiConfig.providerType.recommendedModels.forEach { preset ->
                        FilterChip(selected = modelDraft == preset, onClick = { modelDraft = preset }, label = { Text(preset) })
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                // UNLIMITED MAX TOKENS INPUT (ANY positive integer, or blank/0 = Unlimited!)
                OutlinedTextField(
                    value = maxTokensDraft,
                    onValueChange = { input ->
                        // Allow digits only (any length up to Int.MAX_VALUE) or empty for Unlimited
                        if (input.isEmpty() || input.all { it.isDigit() }) {
                            maxTokensDraft = input.take(9)
                        }
                    },
                    label = { Text(s.maxTokensLabel) },
                    placeholder = { Text(s.maxTokensHint, color = lg.secondaryText) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = liquidFieldColors()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = maxTokensDraft.isBlank() || maxTokensDraft == "0",
                        onClick = { maxTokensDraft = "" },
                        label = { Text(s.unlimitedLabel) }
                    )
                    listOf("2048", "4096", "8192", "16384", "32768", "65536", "128000").forEach { preset ->
                        FilterChip(
                            selected = maxTokensDraft == preset,
                            onClick = { maxTokensDraft = preset },
                            label = { Text(preset) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("Temperature: ${"%.2f".format(tempDraft)}", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(value = tempDraft, onValueChange = { tempDraft = it }, valueRange = 0f..1.5f)

                Text("Request Timeout: ${timeoutDraft}s", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(value = timeoutDraft.toFloat(), onValueChange = { timeoutDraft = it.roundToInt() }, valueRange = 10f..120f)

                SettingSwitchRow(
                    title = "Backend Proxy Mode",
                    subtitle = "Connect without client-side API key (server handles secrets)",
                    checked = useProxyDraft,
                    onCheckedChange = { useProxyDraft = it }
                )

                SettingSwitchRow(
                    title = s.demoModeLabel,
                    subtitle = "Offline UI preview only — never masquerades as real AI",
                    checked = settings.aiConfig.demoModeEnabled,
                    onCheckedChange = { viewModel.setDemoMode(it) }
                )

                Spacer(modifier = Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (apiKeyDraft.isNotBlank()) {
                                viewModel.saveApiKey(apiKeyDraft)
                                apiKeyDraft = ""
                            }
                            viewModel.saveAiConfig(buildDraftAiConfig())
                            Toast.makeText(context, s.savedToast, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                    ) { Text(s.saveSettingsAction) }

                    // Bug-fix: passes current unsaved draft config & draft API key directly!
                    OutlinedButton(
                        onClick = {
                            val draftCfg = buildDraftAiConfig()
                            if (apiKeyDraft.isNotBlank()) {
                                viewModel.saveApiKey(apiKeyDraft)
                            }
                            viewModel.saveAiConfig(draftCfg)
                            viewModel.testApiConnection(draftConfig = draftCfg, draftApiKey = apiKeyDraft)
                        },
                        enabled = !isTesting,
                        border = BorderStroke(1.dp, accent)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                        } else {
                            Text(s.testApiAction, color = accent)
                        }
                    }
                }

                if (hasApiKey) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { viewModel.clearApiKey() },
                        border = BorderStroke(1.dp, StatusError)
                    ) { Text(s.deleteApiKeyAction, color = StatusError) }
                }

                testMessage?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (msg.startsWith("✓")) StatusSuccess else StatusError
                    )
                }
            }
        }

        // 3B. THIS APP'S OWN MCP SERVER (Connect Claude / Cursor / Windsurf / Gemini / ChatGPT / Cherry Studio!)
        item {
            GlassCard(
                borderColor = if (ownMcpState.isRunning) StatusSuccess else null,
                glowTint = (if (ownMcpState.isRunning) StatusSuccess else OrbViolet).copy(alpha = 0.08f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        title = "เซิร์ฟเวอร์ MCP ของตัวแอป (เชื่อมกับ AI)",
                        icon = Icons.Rounded.Dns,
                        subtitle = "เอาลิงก์ MCP ของแอปนี้ไปเชื่อมใน Claude, Cursor, Windsurf, Gemini CLI, ChatGPT หรือ Cherry Studio เพื่อให้ AI อ่านหน้าจอ/ประวัติ/แปลภาษา/ถามตอบได้ตรงๆ",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(
                        label = if (ownMcpState.isRunning) {
                            "ออนไลน์ • พอร์ต ${ownMcpState.boundPort} • ${EmbeddedMcpServer.ALL_TOOL_NAMES.size} Tools"
                        } else {
                            "ปิดเซิร์ฟเวอร์อยู่"
                        },
                        color = if (ownMcpState.isRunning) StatusSuccess else StatusWarning,
                        pulsing = ownMcpState.isRunning
                    )
                    if (ownMcpState.requestCount > 0) {
                        StatusPill(
                            label = "AI เรียกใช้แล้ว ${ownMcpState.requestCount} ครั้ง",
                            color = accent
                        )
                    }
                    if (ownMcpState.activeSseClients > 0) {
                        StatusPill(
                            label = "SSE เชื่อมต่อ ${ownMcpState.activeSseClients}",
                            color = OrbViolet,
                            pulsing = true
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                SettingSwitchRow(
                    title = "เปิดเซิร์ฟเวอร์ MCP ของแอปนี้",
                    subtitle = "รองรับทั้ง Streamable HTTP (/mcp), Legacy SSE (/sse) และ CORS",
                    checked = ownMcpState.isRunning,
                    onCheckedChange = { viewModel.setOwnMcpServerRunning(it) }
                )

                SettingSwitchRow(
                    title = "เปิดแชร์ผ่าน Wi-Fi / LAN (เชื่อมจากคอม/AI ภายนอก)",
                    subtitle = if (ownMcpState.exposeOnLan) {
                        "เปิดอยู่ • อุปกรณ์ใน Wi-Fi เดียวกันเชื่อมต่อผ่าน IP มือถือนี้ได้"
                    } else {
                        "เฉพาะในเครื่องนี้ (127.0.0.1) • เปิดเพื่อให้คอมหรือแอป AI อื่นเชื่อมเข้ามา"
                    },
                    checked = ownMcpState.exposeOnLan,
                    onCheckedChange = { viewModel.setOwnMcpLanEnabled(it) }
                )

                if (ownMcpState.isRunning) {
                    Spacer(modifier = Modifier.height(8.dp))
                    // Copyable Live Endpoints Pocket
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (lg.isDark) Color.Black.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.65f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "ลิงก์ MCP (Streamable HTTP — แนะนำ)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = lg.secondaryText
                                )
                                Text(
                                    text = ownMcpState.primaryMcpUrl,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = accent,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row {
                                IconButton(onClick = {
                                    viewModel.refreshOwnMcpLanIp()
                                    Toast.makeText(context, "อัปเดต IP ล่าสุดแล้ว", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "รีเฟรช IP", tint = lg.secondaryText, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = {
                                    copyText("MCP Streamable HTTP URL", ownMcpState.primaryMcpUrl, "คัดลอกลิงก์ MCP แล้ว!")
                                }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "คัดลอกลิงก์ MCP", tint = accent, modifier = Modifier.size(19.dp))
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "ลิงก์ MCP แบบ SSE (สำหรับ AI ที่รองรับ SSE)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = lg.secondaryText
                                )
                                Text(
                                    text = ownMcpState.primarySseUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = lg.primaryText,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            IconButton(onClick = {
                                copyText("MCP SSE URL", ownMcpState.primarySseUrl, "คัดลอกลิงก์ SSE แล้ว!")
                            }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "คัดลอกลิงก์ SSE", tint = OrbViolet, modifier = Modifier.size(19.dp))
                            }
                        }

                        if (ownMcpState.exposeOnLan && ownMcpState.lanIp == null) {
                            Text(
                                text = "ยังไม่พบ IP ของ Wi-Fi — กรุณาเชื่อม Wi-Fi แล้วกดปุ่มรีเฟรชด้านบน",
                                style = MaterialTheme.typography.labelMedium,
                                color = StatusWarning
                            )
                        }
                    }

                    // Bearer Token Protection when Wi-Fi LAN is ON
                    if (ownMcpState.exposeOnLan) {
                        Spacer(modifier = Modifier.height(6.dp))
                        SettingSwitchRow(
                            title = "ป้องกันด้วย Bearer Token (แนะนำเมื่อแชร์ Wi-Fi)",
                            subtitle = "ต้องส่ง Header Authorization: Bearer <token> หรือ ?token=...",
                            checked = ownMcpState.authEnabled,
                            onCheckedChange = { viewModel.setOwnMcpAuthEnabled(it) }
                        )
                        if (ownMcpState.authEnabled && ownMcpState.authToken.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (lg.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.55f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (showOwnMcpToken) ownMcpState.authToken else "mcp_••••••••••••••••••••",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = lg.primaryText,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f)
                                )
                                Row {
                                    IconButton(onClick = { showOwnMcpToken = !showOwnMcpToken }) {
                                        Icon(
                                            imageVector = if (showOwnMcpToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = "แสดง/ซ่อน Token",
                                            tint = lg.secondaryText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = {
                                        copyText("MCP Bearer Token", ownMcpState.authToken, "คัดลอก Bearer Token แล้ว!")
                                    }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = "คัดลอก Token", tint = accent, modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = {
                                        viewModel.regenerateOwnMcpToken()
                                        Toast.makeText(context, "สุ่ม Token ใหม่แล้ว", Toast.LENGTH_SHORT).show()
                                    }) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "สุ่ม Token ใหม่", tint = StatusWarning, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val cfg = viewModel.buildOwnMcpClientConfigJson(useSse = false)
                                copyText("MCP JSON Config", cfg, "คัดลอก JSON Config (HTTP) สำหรับวางในแอป AI แล้ว!")
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("คัดลอก JSON (HTTP)", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                val cfg = viewModel.buildOwnMcpClientConfigJson(useSse = true)
                                copyText("MCP SSE JSON Config", cfg, "คัดลอก JSON Config (SSE) แล้ว!")
                            },
                            border = BorderStroke(1.dp, OrbViolet)
                        ) {
                            Text("JSON (SSE)", color = OrbViolet, maxLines = 1)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "เครื่องมือ MCP ที่ AI ภายนอกเรียกใช้ได้ (${EmbeddedMcpServer.ALL_TOOL_NAMES.size} Tools + 3 Resources):",
                        style = MaterialTheme.typography.labelMedium,
                        color = lg.secondaryText
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EmbeddedMcpServer.ALL_TOOL_NAMES.forEach { toolName ->
                            FilterChip(
                                selected = true,
                                onClick = { copyText("MCP Tool", toolName, "คัดลอกชื่อเครื่องมือ $toolName แล้ว") },
                                label = { Text(toolName) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LiquidBlue.copy(alpha = if (lg.isDark) 0.22f else 0.14f),
                                    selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                                )
                            )
                        }
                    }
                }
            }
        }

        // 4. External MCP (Model Context Protocol) Client Connections
        item {
            GlassCard(borderColor = if (settings.mcpEnabled) OrbViolet else null) {
                SectionHeader(title = s.mcpHeader, icon = Icons.Rounded.Hub, subtitle = s.mcpSubtitle)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "เชื่อมเข้าเซิร์ฟเวอร์ของแอปอัตโนมัติ: ${viewModel.builtInMcpUrl} (ใช้ได้ทันทีโดยไม่ต้องมี API Key)",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent
                )
                Spacer(modifier = Modifier.height(8.dp))

                SettingSwitchRow(
                    title = s.mcpEnableSwitch,
                    subtitle = settings.mcpIntegrationMode.label,
                    checked = settings.mcpEnabled,
                    onCheckedChange = { viewModel.setMcpEnabled(it) }
                )

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    McpIntegrationMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.mcpIntegrationMode == mode,
                            onClick = { viewModel.setMcpIntegrationMode(mode) },
                            label = { Text(mode.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OrbViolet.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else OrbViolet
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = { showAddMcpDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = OrbViolet)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(s.mcpAddServerAction)
                }

                Spacer(modifier = Modifier.height(10.dp))
                if (mcpServers.isEmpty()) {
                    Text(s.mcpNoServersHint, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        mcpServers.forEach { server ->
                            val status = mcpStatuses[server.id] ?: McpConnectionStatus.Disconnected
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (lg.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.6f))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(server.name, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                                        Text(server.serverUrl, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                                    }
                                    LiquidGlassSwitch(
                                        checked = server.enabled,
                                        onCheckedChange = { viewModel.toggleMcpServer(server, it) }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    when (status) {
                                        is McpConnectionStatus.Connected -> StatusPill(
                                            label = "${s.mcpConnectedLabel} • ${status.tools.size} tools",
                                            color = StatusSuccess
                                        )
                                        is McpConnectionStatus.Connecting -> StatusPill(label = "Connecting...", color = accent, pulsing = true)
                                        is McpConnectionStatus.Error -> StatusPill(label = "Error: ${status.message.take(36)}", color = StatusError)
                                        McpConnectionStatus.Disconnected -> StatusPill(label = "Idle", color = lg.secondaryText)
                                    }

                                    Row {
                                        IconButton(onClick = { viewModel.connectMcpServer(server) }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = s.mcpConnectTestAction, tint = accent, modifier = Modifier.size(19.dp))
                                        }
                                        IconButton(onClick = { viewModel.deleteMcpServer(server.id) }) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = StatusError, modifier = Modifier.size(19.dp))
                                        }
                                    }
                                }

                                if (status is McpConnectionStatus.Connected && status.tools.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        status.tools.forEach { tool ->
                                            FilterChip(
                                                selected = server.preferredToolName.equals(tool.name, ignoreCase = true),
                                                onClick = { viewModel.setMcpPreferredTool(server.id, tool.name) },
                                                label = { Text(tool.name) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Translation Style Default
        item {
            GlassCard {
                SectionHeader(title = s.styleLabel, icon = Icons.Rounded.AutoAwesome)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TranslationStyle.entries.forEach { style ->
                        FilterChip(
                            selected = settings.translationStyle == style,
                            onClick = { viewModel.setTranslationStyle(style) },
                            label = { Text(style.displayName) }
                        )
                    }
                }
                Text(settings.translationStyle.description, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
            }
        }

        // 6. OCR Settings
        item {
            GlassCard {
                SectionHeader(title = s.ocrSettingsHeader, icon = Icons.Rounded.DocumentScanner)
                Spacer(modifier = Modifier.height(8.dp))
                SettingSwitchRow(
                    title = "Small Text Boost",
                    subtitle = "Upscale & enhance contrast for tiny game/chat fonts",
                    checked = settings.ocrSmallTextBoost,
                    onCheckedChange = { viewModel.updateOcrSettings(it, settings.ocrMinConfidence, settings.ocrSuppressDuplicates) }
                )
                SettingSwitchRow(
                    title = "Duplicate Box Suppression",
                    subtitle = "Merge overlapping EN/ZH boxes cleanly",
                    checked = settings.ocrSuppressDuplicates,
                    onCheckedChange = { viewModel.updateOcrSettings(settings.ocrSmallTextBoost, settings.ocrMinConfidence, it) }
                )
                Text("Min OCR Confidence: ${(settings.ocrMinConfidence * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(
                    value = settings.ocrMinConfidence,
                    onValueChange = { viewModel.updateOcrSettings(settings.ocrSmallTextBoost, it, settings.ocrSuppressDuplicates) },
                    valueRange = 0.25f..0.80f
                )
            }
        }

        // 7. Floating Button & Overlay Settings
        item {
            GlassCard {
                SectionHeader(title = s.overlaySettingsHeader, icon = Icons.Rounded.Layers)
                Spacer(modifier = Modifier.height(8.dp))
                Text("Floating Button Size: ${settings.floatingButtonSizeDp} dp", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(
                    value = settings.floatingButtonSizeDp.toFloat(),
                    onValueChange = {
                        viewModel.updateOverlaySettings(it.roundToInt(), settings.floatingButtonOpacity, settings.liveOverlayOpacity, settings.showOriginalInOverlay)
                    },
                    valueRange = 44f..76f
                )
                Text("Button Opacity: ${(settings.floatingButtonOpacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(
                    value = settings.floatingButtonOpacity,
                    onValueChange = {
                        viewModel.updateOverlaySettings(settings.floatingButtonSizeDp, it, settings.liveOverlayOpacity, settings.showOriginalInOverlay)
                    },
                    valueRange = 0.35f..1.0f
                )
                Text("Live Subtitle Opacity: ${(settings.liveOverlayOpacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                LiquidGlassSlider(
                    value = settings.liveOverlayOpacity,
                    onValueChange = {
                        viewModel.updateOverlaySettings(settings.floatingButtonSizeDp, settings.floatingButtonOpacity, it, settings.showOriginalInOverlay)
                    },
                    valueRange = 0.45f..1.0f
                )
                SettingSwitchRow(
                    title = "Show Original Text in Overlay",
                    subtitle = "Display OCR source text above translation",
                    checked = settings.showOriginalInOverlay,
                    onCheckedChange = {
                        viewModel.updateOverlaySettings(settings.floatingButtonSizeDp, settings.floatingButtonOpacity, settings.liveOverlayOpacity, it)
                    }
                )
            }
        }

        // 7A. Custom Floating Button Style (Zero Emojis)
        item {
            GlassCard {
                SectionHeader(title = "รูปแบบปุ่มลอยสร้างเอง", icon = Icons.Rounded.Palette)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "เลือกทรงปุ่มเวกเตอร์และสีเน้นขอบปุ่มลอย (วาดด้วย Canvas 100% ไม่ใช้อีโมจิ)",
                    style = MaterialTheme.typography.bodySmall,
                    color = lg.secondaryText
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FloatingButtonStyle.entries.forEach { btnStyle ->
                        val selected = settings.floatingButtonStyle == btnStyle
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setFloatingButtonStyle(btnStyle) },
                            label = { Text(btnStyle.thaiLabel) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text("สีเน้นปุ่มลอย", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(6.dp))
                val btnAccents = listOf(
                    0xFF38BDF8.toInt(),
                    0xFF0A84FF.toInt(),
                    0xFF8B5CF6.toInt(),
                    0xFF34D399.toInt(),
                    0xFFF59E0B.toInt(),
                    0xFFF472B6.toInt()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    btnAccents.forEach { argb ->
                        val isPicked = settings.floatingButtonAccentColor == argb
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (isPicked) 2.5.dp else 1.dp,
                                    color = if (isPicked) Color.White else Color.White.copy(alpha = 0.45f),
                                    shape = CircleShape
                                )
                                .clickable { viewModel.setFloatingButtonAccentColor(argb) }
                        )
                    }
                }
            }
        }

        // 7B. Overlay Text Styling Customizer with Live Preview
        item {
            val txtStyle = settings.overlayTextStyle
            GlassCard {
                SectionHeader(title = "แต่งข้อความแปลบนจอ", icon = Icons.Rounded.FormatColorText)
                Spacer(modifier = Modifier.height(8.dp))

                // Live Preview Box
                val previewBg = when (txtStyle.bgMode) {
                    OverlayBgMode.TRANSPARENT_OUTLINE -> Color(txtStyle.bgColorArgb).copy(alpha = txtStyle.bgOpacity.coerceAtMost(0.4f))
                    OverlayBgMode.GLASS_DARK -> Color(txtStyle.bgColorArgb).copy(alpha = txtStyle.bgOpacity.coerceIn(0.3f, 0.9f))
                    else -> Color(txtStyle.bgColorArgb).copy(alpha = txtStyle.bgOpacity)
                }
                val previewTextColor = if (txtStyle.useCustomTextColor) Color(txtStyle.textColorArgb) else Color.White
                val previewFontFamily = when (txtStyle.fontFamily) {
                    OverlayFontFamily.SANS_SERIF -> FontFamily.SansSerif
                    OverlayFontFamily.ROUNDED -> FontFamily.SansSerif
                    OverlayFontFamily.SERIF -> FontFamily.Serif
                    OverlayFontFamily.MONOSPACE -> FontFamily.Monospace
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                        .padding(vertical = 16.dp, horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(txtStyle.cornerRadiusDp.dp))
                            .background(previewBg)
                            .border(
                                width = if (txtStyle.bgMode == OverlayBgMode.GLASS_DARK) 1.dp else 0.dp,
                                color = Color.White.copy(alpha = 0.30f),
                                shape = RoundedCornerShape(txtStyle.cornerRadiusDp.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "ตัวอย่างข้อความแปลภาษาไทย",
                            color = previewTextColor,
                            fontSize = (15f * txtStyle.fontScale).coerceIn(11f, 26f).sp,
                            fontWeight = if (txtStyle.isBold) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = previewFontFamily,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                shadow = if (txtStyle.shadowEnabled || txtStyle.strokeEnabled) {
                                    Shadow(
                                        color = Color(txtStyle.strokeColorArgb).copy(alpha = 0.92f),
                                        offset = Offset(0f, 1.5f),
                                        blurRadius = if (txtStyle.strokeEnabled) (txtStyle.strokeWidthDp * 2.2f) else 3.5f
                                    )
                                } else null
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text("พรีเซ็ตแต่งข้อความด่วน", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlayTextStylePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = txtStyle == preset.config,
                            onClick = { viewModel.applyOverlayTextStylePreset(preset) },
                            label = { Text(preset.thaiLabel) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text("ขนาดตัวอักษร: ${(txtStyle.fontScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Slider(
                    value = txtStyle.fontScale,
                    onValueChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(fontScale = it)) },
                    valueRange = 0.70f..1.80f
                )

                Text("ความทึบพื้นหลังข้อความ: ${(txtStyle.bgOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Slider(
                    // AUTO-REPAIR: disabled -- unresolved reference 'it' (was: value = txtStyle.bgOpacity,)
                    onValueChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(bgOpacity = it)) },
                    valueRange = 0f..1f
                )

                Text("ความโค้งมุมกล่อง: ${txtStyle.cornerRadiusDp.toInt()} dp", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Slider(
                    value = txtStyle.cornerRadiusDp,
                    onValueChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(cornerRadiusDp = it)) },
                    valueRange = 0f..20f
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text("รูปแบบพื้นหลัง", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlayBgMode.entries.forEach { bgMode ->
                        FilterChip(
                            selected = txtStyle.bgMode == bgMode,
                            onClick = { viewModel.updateOverlayTextStyle(txtStyle.copy(bgMode = bgMode)) },
                            label = { Text(bgMode.thaiLabel) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("รูปแบบฟอนต์", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlayFontFamily.entries.forEach { ff ->
                        FilterChip(
                            selected = txtStyle.fontFamily == ff,
                            onClick = { viewModel.updateOverlayTextStyle(txtStyle.copy(fontFamily = ff)) },
                            label = { Text(ff.thaiLabel) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("สีตัวอักษร", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(6.dp))
                val textSwatches = listOf(
                    0xFFFFFFFF.toInt(),
                    0xFF111827.toInt(),
                    0xFFFFE066.toInt(),
                    0xFF38BDF8.toInt(),
                    0xFF34D399.toInt(),
                    0xFFF472B6.toInt(),
                    0xFFFB923C.toInt()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = !txtStyle.useCustomTextColor,
                        onClick = { viewModel.updateOverlayTextStyle(txtStyle.copy(useCustomTextColor = false)) },
                        label = { Text("อัตโนมัติ") }
                    )
                    textSwatches.forEach { argb ->
                        val picked = txtStyle.useCustomTextColor && txtStyle.textColorArgb == argb
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (picked) 2.5.dp else 1.dp,
                                    color = if (picked) accent else Color.White.copy(alpha = 0.45f),
                                    shape = CircleShape
                                )
                                .clickable {
                                    viewModel.updateOverlayTextStyle(txtStyle.copy(useCustomTextColor = true, textColorArgb = argb))
                                }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("สีพื้นหลัง (เมื่อเลือกพื้นหลังกำหนดเอง/กระจก)", style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                Spacer(modifier = Modifier.height(6.dp))
                val bgSwatches = listOf(
                    0xFF090D16.toInt(),
                    0xFF101522.toInt(),
                    0xFF1E293B.toInt(),
                    0xFFFFFFFF.toInt(),
                    0xFF1E1B4B.toInt(),
                    0xFF064E3B.toInt()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    bgSwatches.forEach { argb ->
                        val picked = txtStyle.bgColorArgb == argb
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (picked) 2.5.dp else 1.dp,
                                    color = if (picked) accent else Color.White.copy(alpha = 0.45f),
                                    shape = CircleShape
                                )
                                .clickable {
                                    viewModel.updateOverlayTextStyle(txtStyle.copy(bgColorArgb = argb))
                                }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                SettingSwitchRow(
                    title = "ขอบตัวอักษร (Text Outline)",
                    subtitle = "เพิ่มเส้นขอบรอบตัวอักษรให้อ่านชัดแม้พื้นหลังโปร่งใส",
                    checked = txtStyle.strokeEnabled,
                    onCheckedChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(strokeEnabled = it)) }
                )
                if (txtStyle.strokeEnabled) {
                    Text("ความหนาขอบอักษร: ${"%.1f".format(txtStyle.strokeWidthDp)} dp", style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                    Slider(
                        value = txtStyle.strokeWidthDp,
                        onValueChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(strokeWidthDp = it)) },
                        valueRange = 0.8f..5.0f
                    )
                }
                SettingSwitchRow(
                    title = "ตัวอักษรหนา (Bold)",
                    subtitle = "ทำตัวอักษรหนาอ่านง่ายขึ้นในเกมและมังงะ",
                    checked = txtStyle.isBold,
                    onCheckedChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(isBold = it)) }
                )
                SettingSwitchRow(
                    title = "เงาตัวอักษร (Drop Shadow)",
                    subtitle = "เพิ่มมิติให้ข้อความลอยคมชัดบนฉากหลังสว่าง",
                    checked = txtStyle.shadowEnabled,
                    onCheckedChange = { viewModel.updateOverlayTextStyle(txtStyle.copy(shadowEnabled = it)) }
                )
            }
        }

        // 8. Live Translation & Battery Optimization
        item {
            GlassCard {
                SectionHeader(title = s.liveBatteryHeader, icon = Icons.Rounded.BatterySaver)
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PerformanceMode.entries.forEach { mode ->
                        val selected = settings.performanceMode == mode
                        OutlinedButton(
                            onClick = { viewModel.setPerformanceMode(mode) },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, if (selected) accent else Color.White.copy(alpha = 0.3f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) LiquidBlue.copy(alpha = 0.20f) else Color.Transparent
                            )
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text("${mode.displayName} — ${mode.thaiLabel}", color = lg.primaryText, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${mode.frameIntervalMs}ms sample • ${mode.debounceMs}ms debounce • max ${mode.maxRequestsPerMinute} req/min",
                                    color = lg.secondaryText,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }
        }

        // 9. Privacy & About
        item {
            GlassCard {
                SectionHeader(title = s.privacyHeader, icon = Icons.Rounded.Security)
                Spacer(modifier = Modifier.height(8.dp))
                SettingSwitchRow(
                    title = "Save Translation History (Room DB)",
                    subtitle = "Screenshots are never auto-saved",
                    checked = settings.saveTranslationHistory,
                    onCheckedChange = { viewModel.setSaveHistory(it) }
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.clearContext() }) { Text(s.clearContext, color = accent) }
                    OutlinedButton(onClick = { viewModel.clearAllHistory() }, border = BorderStroke(1.dp, StatusError)) {
                        Text(s.deleteAllAction, color = StatusError)
                    }
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(title = s.aboutHeader, icon = Icons.Rounded.Info)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "AI Screen Translator — Liquid Glass Edition v${BuildConfig.VERSION_NAME}\n" +
                        "Kotlin • Jetpack Compose • Material 3 • ML Kit OCR • MCP JSON-RPC 2.0\n" +
                        "Android API ${Build.VERSION.SDK_INT} (Android 10–16, ARM64)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = lg.secondaryText
                )
            }
        }
    }
}

@Composable
private fun AddMcpServerDialog(
    onAdd: (name: String, url: String, authHeader: String, token: String, preferredTool: String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var authHeader by remember { mutableStateOf("Authorization") }
    var token by remember { mutableStateOf("") }
    var preferredTool by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add MCP Server (Streamable HTTP)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Name (e.g. Glossary MCP)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("MCP Endpoint URL (https://.../mcp)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authHeader,
                    onValueChange = { authHeader = it },
                    label = { Text("Auth Header (default: Authorization)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Bearer Token / Key (Optional, encrypted)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = preferredTool,
                    onValueChange = { preferredTool = it },
                    label = { Text("Preferred Tool Name (Optional, auto-discovered)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (url.trim().startsWith("http")) {
                        onAdd(name.ifBlank { "MCP Server" }, url, authHeader, token, preferredTool)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = OrbViolet)
            ) { Text("Connect & Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val lg = LocalLiquidGlass.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
            Text(text = subtitle, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
        }
        Spacer(modifier = Modifier.width(8.dp))
        LiquidGlassSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun liquidFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = if (LocalLiquidGlass.current.isDark) CyanGlow else LiquidBlue,
    unfocusedBorderColor = Color.White.copy(alpha = if (LocalLiquidGlass.current.isDark) 0.28f else 0.72f),
    focusedTextColor = LocalLiquidGlass.current.primaryText,
    unfocusedTextColor = LocalLiquidGlass.current.primaryText
)
