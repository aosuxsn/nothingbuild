package com.aiscreentranslator.ui.dashboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.domain.model.AppThemeMode
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.ServiceStatus
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.ui.i18n.LocalAppStrings
import com.aiscreentranslator.ui.theme.AppBrandLogo
import com.aiscreentranslator.ui.theme.CyanGlow
import com.aiscreentranslator.ui.theme.ElectricBlue
import com.aiscreentranslator.ui.theme.GamingIndigo
import com.aiscreentranslator.ui.theme.GlassCard
import com.aiscreentranslator.ui.theme.LiquidBlue
import com.aiscreentranslator.ui.theme.LiquidGlassActionButton
import com.aiscreentranslator.ui.theme.LiquidGlassPillButton
import com.aiscreentranslator.ui.theme.LiquidGlassSwitch
import com.aiscreentranslator.ui.theme.LiveViolet
import com.aiscreentranslator.ui.theme.LocalLiquidGlass
import com.aiscreentranslator.ui.theme.OrbSky
import com.aiscreentranslator.ui.theme.OrbViolet
import com.aiscreentranslator.ui.theme.SectionHeader
import com.aiscreentranslator.ui.theme.StatusError
import com.aiscreentranslator.ui.theme.StatusPill
import com.aiscreentranslator.ui.theme.StatusSuccess
import com.aiscreentranslator.ui.theme.StatusWarning
import com.aiscreentranslator.ui.viewmodel.TranslatorViewModel

@Composable
fun DashboardScreen(
    viewModel: TranslatorViewModel,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartCapture: (CaptureMode) -> Unit,
    onStartAskAiOverlay: () -> Unit = {},
    onStartCircleAskAiOverlay: () -> Unit = {},
    onStopCapture: () -> Unit,
    onSwitchLiveMode: (CaptureMode) -> Unit,
    onOpenTranslateTab: () -> Unit,
    onOpenAskAiTab: () -> Unit = {},
    onOpenSettingsTab: () -> Unit,
    onTranslateNow: () -> Unit = {},
    onShowFloatingButton: () -> Unit = {}
) {
    val context = LocalContext.current
    val s = LocalAppStrings.current
    val lg = LocalLiquidGlass.current

    val settings by viewModel.settings.collectAsState()
    val hasApiKey by viewModel.hasApiKey.collectAsState()
    val serviceStatus by viewModel.serviceStatus.collectAsState()
    val captureMode by viewModel.captureMode.collectAsState()
    val latestResult by viewModel.latestResult.collectAsState()
    val recentHistory by viewModel.recentHistory.collectAsState()
    val protectedNotice by viewModel.protectedScreenNotice.collectAsState()
    val quotaWarning by viewModel.quotaWarning.collectAsState()
    val contextCount by viewModel.contextTurnCount.collectAsState()
    val mcpServers by viewModel.mcpServers.collectAsState()

    var showPrivacyDialog by remember { mutableStateOf(false) }
    var pendingCaptureMode by remember { mutableStateOf<CaptureMode?>(null) }
    var pendingAskAiLaunch by remember { mutableStateOf(false) }
    var pendingCircleAiLaunch by remember { mutableStateOf(false) }

    val isServiceRunning = serviceStatus == ServiceStatus.ACTIVE_INSTANT ||
        serviceStatus == ServiceStatus.ACTIVE_LIVE ||
        serviceStatus == ServiceStatus.PROTECTED_SCREEN

    val accentColor = if (lg.isDark) CyanGlow else LiquidBlue

    fun initiateStart(mode: CaptureMode) {
        if (!settings.privacyNoticeAccepted) {
            pendingAskAiLaunch = false
            pendingCircleAiLaunch = false
            pendingCaptureMode = mode
            showPrivacyDialog = true
            return
        }
        if (!hasOverlayPermission) {
            onRequestOverlayPermission()
            return
        }
        onStartCapture(mode)
    }

    fun initiateAskAiOverlay() {
        if (!settings.privacyNoticeAccepted) {
            pendingAskAiLaunch = true
            pendingCircleAiLaunch = false
            pendingCaptureMode = CaptureMode.INSTANT
            showPrivacyDialog = true
            return
        }
        if (!hasOverlayPermission) {
            onRequestOverlayPermission()
            return
        }
        onStartAskAiOverlay()
    }

    fun initiateCircleAskAiOverlay() {
        if (!settings.privacyNoticeAccepted) {
            pendingAskAiLaunch = false
            pendingCircleAiLaunch = true
            pendingCaptureMode = CaptureMode.INSTANT
            showPrivacyDialog = true
            return
        }
        if (!hasOverlayPermission) {
            onRequestOverlayPermission()
            return
        }
        onStartCircleAskAiOverlay()
    }

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            icon = { Icon(Icons.Rounded.Security, contentDescription = null, tint = accentColor) },
            title = { Text(s.privacyHeader) },
            text = {
                Text(
                    text = "• แอปจะขออนุญาตจับภาพหน้าจอ (MediaProjection) ทุกครั้งก่อนเริ่มใช้งาน\n" +
                        "• ภาพหน้าจอถูกประมวลผลในหน่วยความจำเท่านั้น และจะไม่ถูกบันทึกลงเครื่องอัตโนมัติ\n" +
                        "• เฉพาะข้อความหรือพื้นที่ที่เลือก/วงกลมเท่านั้นที่จะถูกส่งให้ AI แปลหรือหาคำตอบ\n" +
                        "• ระบบเคารพหน้าจอที่ป้องกันการจับภาพ (FLAG_SECURE) เสมอ"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.acceptPrivacyNotice()
                        showPrivacyDialog = false
                        val askAi = pendingAskAiLaunch
                        val circleAi = pendingCircleAiLaunch
                        val mode = pendingCaptureMode ?: CaptureMode.INSTANT
                        pendingAskAiLaunch = false
                        pendingCircleAiLaunch = false
                        if (!hasOverlayPermission) {
                            onRequestOverlayPermission()
                        } else if (circleAi) {
                            onStartCircleAskAiOverlay()
                        } else if (askAi) {
                            onStartAskAiOverlay()
                        } else {
                            onStartCapture(mode)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                ) { Text("ตกลง") }
            },
            dismissButton = {
                TextButton(onClick = { showPrivacyDialog = false }) { Text(s.cancelAction) }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Branded Header + Quick Dark/Light Liquid Glass toggle + Settings
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppBrandLogo(size = 44.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "AI Screen Translator",
                            style = MaterialTheme.typography.titleLarge,
                            color = lg.primaryText
                        )
                        Text(
                            text = s.appSubtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = lg.secondaryText
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        val next = if (lg.isDark) AppThemeMode.LIQUID_GLASS_LIGHT else AppThemeMode.LIQUID_GLASS_DARK
                        viewModel.setThemeMode(next)
                    }) {
                        Icon(
                            imageVector = if (lg.isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle Liquid Glass Dark/Light",
                            tint = accentColor
                        )
                    }
                    IconButton(onClick = onOpenSettingsTab) {
                        Icon(Icons.Rounded.Settings, contentDescription = s.navSettings, tint = accentColor)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val (aiLabel, aiColor) = when {
                    settings.aiConfig.demoModeEnabled -> s.demoModeLabel to StatusWarning
                    settings.fastFreeEngineEnabled -> "Hybrid AI Ready (เร็ว + AI ฟรี)" to StatusSuccess
                    hasApiKey || settings.aiConfig.useBackendProxy ->
                        "${s.aiReady}: ${settings.aiConfig.providerType.displayName}" to StatusSuccess
                    else -> s.aiKeyRequired to StatusError
                }
                StatusPill(label = aiLabel, color = aiColor, pulsing = false)

                if (settings.mcpEnabled && mcpServers.any { it.enabled }) {
                    StatusPill(
                        label = "${s.mcpActiveBadge} (${mcpServers.count { it.enabled }})",
                        color = OrbViolet,
                        pulsing = true
                    )
                }

                val (svcLabel, svcColor, pulse) = when (serviceStatus) {
                    ServiceStatus.ACTIVE_INSTANT -> Triple(s.statusInstantActive, LiquidBlue, true)
                    ServiceStatus.ACTIVE_LIVE -> Triple(s.statusLiveActive, LiveViolet, true)
                    ServiceStatus.PROTECTED_SCREEN -> Triple(s.statusProtected, StatusWarning, true)
                    ServiceStatus.ERROR -> Triple(s.statusError, StatusError, false)
                    else -> Triple(s.statusReady, lg.secondaryText, false)
                }
                StatusPill(label = svcLabel, color = svcColor, pulsing = pulse)
            }
        }

        if (!protectedNotice.isNullOrBlank()) {
            item {
                GlassCard(borderColor = StatusWarning, glowTint = StatusWarning.copy(alpha = 0.14f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = StatusWarning)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(protectedNotice ?: "", style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
                    }
                }
            }
        }

        if (!quotaWarning.isNullOrBlank()) {
            item {
                GlassCard(borderColor = StatusError, glowTint = StatusError.copy(alpha = 0.14f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = StatusError)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(quotaWarning ?: "", style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
                    }
                }
            }
        }

        if (!hasApiKey && !settings.aiConfig.useBackendProxy && !settings.aiConfig.demoModeEnabled && !settings.mcpEnabled) {
            item {
                GlassCard(borderColor = StatusWarning, glowTint = StatusWarning.copy(alpha = 0.10f)) {
                    Text(s.aiKeyRequired, style = MaterialTheme.typography.titleMedium, color = lg.primaryText)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenSettingsTab,
                            colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                        ) { Text(s.navSettings) }
                        OutlinedButton(
                            onClick = { viewModel.setDemoMode(true) },
                            border = BorderStroke(1.dp, StatusWarning)
                        ) { Text(s.demoModeLabel, color = lg.primaryText) }
                    }
                }
            }
        }

        // 2. Hero Liquid Glass Start/Stop Card
        item {
            GlassCard(
                borderColor = if (isServiceRunning) OrbSky else null,
                glowTint = (if (isServiceRunning) LiveViolet else LiquidBlue).copy(alpha = 0.08f)
            ) {
                Text(
                    text = if (isServiceRunning) s.heroTitleActive else s.heroTitleIdle,
                    style = MaterialTheme.typography.titleMedium,
                    color = lg.primaryText
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isServiceRunning) s.heroDescActive else s.heroDescIdle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = lg.secondaryText
                )
                Spacer(modifier = Modifier.height(14.dp))

                LiquidGlassActionButton(
                    text = if (isServiceRunning) s.stopTranslation else s.startTranslation,
                    icon = if (isServiceRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    accentColors = if (isServiceRunning) {
                        listOf(Color(0xFFDC2626), Color(0xFFFF4D5A))
                    } else {
                        listOf(LiquidBlue, OrbSky)
                    },
                    onClick = {
                        if (isServiceRunning) onStopCapture() else initiateStart(captureMode)
                    }
                )

                // New quick buttons (only while the translator is running):
                // translate the screen right now, or bring the floating button back if it is hidden / off-screen.
                if (isServiceRunning) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LiquidGlassPillButton(
                            text = "แปลหน้าจอทันที",
                            icon = Icons.Rounded.Translate,
                            accentColors = listOf(LiquidBlue, OrbSky),
                            onClick = onTranslateNow,
                            modifier = Modifier.weight(1f)
                        )
                        LiquidGlassPillButton(
                            text = "แสดงปุ่มลอย",
                            icon = Icons.Rounded.Layers,
                            accentColors = listOf(LiveViolet, OrbViolet),
                            onClick = onShowFloatingButton,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ModeCardButton(
                        modifier = Modifier.weight(1f),
                        title = s.instantModeTitle,
                        subtitle = s.instantModeDesc,
                        icon = Icons.Rounded.TouchApp,
                        selected = captureMode == CaptureMode.INSTANT,
                        accent = LiquidBlue,
                        onClick = {
                            if (isServiceRunning) onSwitchLiveMode(CaptureMode.INSTANT)
                            else initiateStart(CaptureMode.INSTANT)
                        }
                    )
                    ModeCardButton(
                        modifier = Modifier.weight(1f),
                        title = s.liveModeTitle,
                        subtitle = s.liveModeDesc,
                        icon = Icons.Rounded.Subtitles,
                        selected = captureMode == CaptureMode.LIVE,
                        accent = LiveViolet,
                        onClick = {
                            if (isServiceRunning) onSwitchLiveMode(CaptureMode.LIVE)
                            else initiateStart(CaptureMode.LIVE)
                        }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.fastFreeEngineEnabled,
                        onClick = { viewModel.setFastFreeEngineEnabled(true) },
                        label = { Text("Hybrid AI (เร็ว + AI ฟรี)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = StatusSuccess.copy(alpha = 0.28f),
                            selectedLabelColor = if (lg.isDark) Color.White else StatusSuccess
                        )
                    )
                    FilterChip(
                        selected = !settings.fastFreeEngineEnabled,
                        onClick = { viewModel.setFastFreeEngineEnabled(false) },
                        label = { Text("AI Natural (API Key)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = OrbViolet.copy(alpha = 0.28f),
                            selectedLabelColor = if (lg.isDark) Color.White else OrbViolet
                        )
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    com.aiscreentranslator.domain.model.OverlayDisplayStyle.entries.forEach { displayStyle ->
                        FilterChip(
                            selected = settings.overlayDisplayStyle == displayStyle,
                            onClick = { viewModel.setOverlayDisplayStyle(displayStyle) },
                            label = { Text(displayStyle.thaiLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                            )
                        )
                    }
                }
            }
        }

        // 2B. Gemini-Style Circle-to-Ask & Screen Answer Mode Card!
        item {
            GlassCard(
                borderColor = OrbViolet,
                glowTint = LiveViolet.copy(alpha = 0.12f)
            ) {
                SectionHeader(
                    title = "โหมดวงหาคำตอบ AI (แบบ Gemini)",
                    icon = Icons.Rounded.AutoAwesome,
                    subtitle = "ใช้นิ้ววงกลมหรือขีดเส้นใต้รอบโจทย์ ข้อสอบ ภาพ หรือข้อความบนทุกแอปเพื่อให้ AI หาคำตอบหรือแปลทันที"
                )
                Spacer(modifier = Modifier.height(12.dp))
                LiquidGlassActionButton(
                    text = "วงหาคำตอบบนหน้าจอ (แบบ Gemini)",
                    icon = Icons.Rounded.AutoAwesome,
                    accentColors = listOf(Color(0xFF4285F4), Color(0xFF8B5CF6)),
                    onClick = { initiateCircleAskAiOverlay() }
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { initiateAskAiOverlay() },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, OrbSky.copy(alpha = 0.72f))
                    ) {
                        Text(
                            text = "ถามทั้งจอ",
                            color = if (lg.isDark) Color(0xFFBAE6FD) else LiquidBlue,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenAskAiTab,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, OrbViolet.copy(alpha = 0.72f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QuestionAnswer,
                            contentDescription = null,
                            tint = if (lg.isDark) Color(0xFFC4B5FD) else LiveViolet,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "แชต AI",
                            color = if (lg.isDark) Color(0xFFE0E7FF) else LiveViolet,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 3. Permissions Checklist
        if (!hasOverlayPermission || !hasNotificationPermission) {
            item {
                GlassCard {
                    SectionHeader(title = s.permissionsTitle, icon = Icons.Rounded.Layers, subtitle = s.permissionsDesc)
                    Spacer(modifier = Modifier.height(8.dp))
                    if (!hasOverlayPermission) {
                        PermissionRow(s.overlayPermissionLabel, false, s.grantAction, onRequestOverlayPermission)
                    }
                    if (!hasNotificationPermission) {
                        PermissionRow(s.notifPermissionLabel, false, s.grantAction, onRequestNotificationPermission)
                    }
                }
            }
        }

        // 4. Configurable Source & Target Translation Languages + Swap + Smart Gaming Toggle
        item {
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        title = s.translationLanguagesTitle,
                        icon = Icons.Rounded.Translate,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.swapSourceAndTargetLanguages() }) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = s.swapLanguages, tint = accentColor, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(s.swapLanguages, color = accentColor)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(s.sourceLangLabel, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SourceLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = settings.sourceLanguage == lang,
                            onClick = { viewModel.setSourceLanguage(lang) },
                            label = { Text(lang.nativeLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(s.targetLangLabel, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TargetLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = settings.targetLanguage == lang,
                            onClick = { viewModel.setTargetLanguage(lang) },
                            label = { Text(lang.nativeLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OrbViolet.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else OrbViolet
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(GamingIndigo.copy(alpha = if (lg.isDark) 0.18f else 0.10f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.SportsEsports, contentDescription = null, tint = accentColor)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(s.gamingModeTitle, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                            Text(s.gamingModeDesc, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
                        }
                    }
                    LiquidGlassSwitch(
                        checked = settings.gamingModeEnabled,
                        onCheckedChange = { viewModel.setGamingMode(it) }
                    )
                }
            }
        }

        // 5. Latest Translation Preview
        item {
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(title = s.translationPreview, icon = Icons.Rounded.AutoFixHigh, modifier = Modifier.weight(1f))
                    if (contextCount > 0) {
                        TextButton(onClick = {
                            viewModel.clearContext()
                            Toast.makeText(context, s.contextClearedToast, Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp), tint = accentColor)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("${s.clearContext} ($contextCount)", color = accentColor, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                val preview = latestResult
                if (preview != null) {
                    Text(
                        text = preview.originalText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = lg.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = preview.translatedText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = lg.primaryText,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val mcpNote = if (preview.mcpToolsUsed.isNotEmpty()) " • MCP" else ""
                        Text(
                            text = "${preview.detectedLanguage.nativeLabel} → ${preview.targetLanguage.nativeLabel}$mcpNote • ${preview.latencyMs}ms",
                            style = MaterialTheme.typography.labelMedium,
                            color = accentColor
                        )
                        Row {
                            IconButton(onClick = { copyText(context, preview.translatedText, s.copiedToast) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = s.copyAction, tint = lg.secondaryText, modifier = Modifier.size(18.dp))
                            }
                            TextButton(onClick = onOpenTranslateTab) { Text(s.viewDetails, color = accentColor) }
                        }
                    }
                } else {
                    Text(s.noPreviewYet, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
                    TextButton(onClick = onOpenTranslateTab) { Text(s.openTranslateTab, color = accentColor) }
                }
            }
        }

        // 6. Recent History
        item {
            SectionHeader(title = s.recentHistory, icon = Icons.Rounded.History)
        }

        if (recentHistory.isEmpty()) {
            item {
                GlassCard { Text(s.noHistoryYet, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText) }
            }
        } else {
            items(recentHistory.take(4), key = { it.id }) { entry ->
                GlassCard(contentPadding = 12.dp) {
                    Text(
                        text = entry.originalText,
                        style = MaterialTheme.typography.labelMedium,
                        color = lg.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = entry.translatedText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = lg.primaryText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { copyText(context, entry.translatedText, s.copiedToast) }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = s.copyAction, tint = accentColor, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeCardButton(
    modifier: Modifier,
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val lg = LocalLiquidGlass.current
    val bg = when {
        selected -> accent.copy(alpha = if (lg.isDark) 0.28f else 0.18f)
        lg.isDark -> Color.White.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.45f)
    }
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = bg,
        border = BorderStroke(1.dp, if (selected) accent else Color.White.copy(alpha = if (lg.isDark) 0.25f else 0.75f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Icon(imageVector = icon, contentDescription = null, tint = if (selected) accent else lg.secondaryText)
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = title, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
            Text(text = subtitle, style = MaterialTheme.typography.labelMedium, color = lg.secondaryText)
        }
    }
}

@Composable
private fun PermissionRow(title: String, granted: Boolean, grantLabel: String, onGrant: () -> Unit) {
    val lg = LocalLiquidGlass.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = if (granted) StatusSuccess else StatusWarning,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
        }
        if (!granted) {
            TextButton(onClick = onGrant) { Text(grantLabel, color = if (lg.isDark) CyanGlow else LiquidBlue) }
        }
    }
}

private fun copyText(context: Context, text: String, toastMsg: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Translation", text))
    Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
}
