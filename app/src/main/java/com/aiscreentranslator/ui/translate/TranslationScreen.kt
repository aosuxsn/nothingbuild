package com.aiscreentranslator.ui.translate

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.data.ai.AiScreenAssistantEngine
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.ui.i18n.LocalAppStrings
import com.aiscreentranslator.ui.theme.CyanGlow
import com.aiscreentranslator.ui.theme.GamingIndigo
import com.aiscreentranslator.ui.theme.GlassCard
import com.aiscreentranslator.ui.theme.LiquidBlue
import com.aiscreentranslator.ui.theme.LiquidGlassActionButton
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
fun TranslationScreen(
    viewModel: TranslatorViewModel,
    initialAskAiMode: Boolean = false,
    onAskAiModeChanged: (Boolean) -> Unit = {},
    onOpenSettingsTab: () -> Unit
) {
    val context = LocalContext.current
    val s = LocalAppStrings.current
    val lg = LocalLiquidGlass.current
    val accent = if (lg.isDark) CyanGlow else LiquidBlue

    val settings by viewModel.settings.collectAsState()
    val inputText by viewModel.manualInputText.collectAsState()
    val latestResult by viewModel.latestResult.collectAsState()
    val latestError by viewModel.latestError.collectAsState()
    val isBusy by viewModel.isBusy.collectAsState()
    val contextCount by viewModel.contextTurnCount.collectAsState()
    val glossary by viewModel.glossaryEntries.collectAsState()

    val askAiInput by viewModel.askAiInput.collectAsState()
    val askAiMessages by viewModel.askAiMessages.collectAsState()
    val askAiLoading by viewModel.askAiLoading.collectAsState()

    var askAiMode by remember(initialAskAiMode) { mutableStateOf(initialAskAiMode) }
    var showAlternatives by remember { mutableStateOf(true) }
    var showGlossaryDialog by remember { mutableStateOf(false) }

    if (showGlossaryDialog) {
        GamingGlossaryDialog(
            title = s.glossaryTitle,
            entries = glossary,
            onAdd = { src, tgt, cat, game -> viewModel.addGlossaryTerm(src, tgt, cat, game) },
            onDelete = { viewModel.deleteGlossaryTerm(it) },
            onDismiss = { showGlossaryDialog = false }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(
                    title = if (askAiMode) "ถาม AI • หาคำตอบ" else s.translateHeader,
                    icon = if (askAiMode) Icons.Rounded.AutoAwesome else Icons.Rounded.Translate,
                    subtitle = if (askAiMode) {
                        "ผู้ช่วยหาคำตอบแบบ Gemini • แก้โจทย์ อธิบาย สรุป หรือคุยต่อได้ทันที"
                    } else {
                        s.translateSubtitle
                    },
                    modifier = Modifier.weight(1f)
                )
                if (!askAiMode) {
                    IconButton(onClick = { showGlossaryDialog = true }) {
                        Icon(Icons.Rounded.Book, contentDescription = s.glossaryTitle, tint = accent)
                    }
                } else if (askAiMessages.isNotEmpty()) {
                    IconButton(onClick = { viewModel.clearInAppAskAi() }) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "ล้างแชต", tint = StatusWarning)
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !askAiMode,
                    onClick = {
                        askAiMode = false
                        onAskAiModeChanged(false)
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text("แปลภาษา") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = LiquidBlue.copy(alpha = 0.30f),
                        selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                    )
                )
                FilterChip(
                    selected = askAiMode,
                    onClick = {
                        askAiMode = true
                        onAskAiModeChanged(true)
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text("ถาม AI (หาคำตอบ)") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = LiveViolet.copy(alpha = 0.32f),
                        selectedLabelColor = if (lg.isDark) Color.White else LiveViolet
                    )
                )
            }
        }

        if (askAiMode) {
            // Gemini-Style Ask AI Assistant Mode
            item {
                GlassCard(
                    borderColor = OrbViolet,
                    glowTint = LiveViolet.copy(alpha = 0.10f),
                    contentPadding = 14.dp
                ) {
                    Text(
                        text = "คำสั่งด่วนแบบ Gemini (ใช้ได้ทันทีทั้ง Gemini API, OpenRouter หรือ AI ฟรีในตัว)",
                        style = MaterialTheme.typography.labelMedium,
                        color = lg.secondaryText
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AiScreenAssistantEngine.PRESETS.forEach { preset ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    val userContext = askAiInput.trim().ifEmpty { inputText.trim() }
                                    viewModel.submitInAppAskAi(
                                        question = preset.prompt,
                                        contextText = userContext,
                                        displayLabel = "${preset.icon} ${preset.shortLabel}"
                                    )
                                },
                                label = { Text("${preset.icon} ${preset.shortLabel}") },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = OrbViolet.copy(alpha = if (lg.isDark) 0.22f else 0.12f),
                                    labelColor = lg.primaryText
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = askAiInput,
                        onValueChange = { viewModel.setAskAiInput(it) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 6,
                        placeholder = {
                            Text(
                                "พิมพ์โจทย์ คณิต ข้อสอบ โค้ด หรือคำถามที่อยากให้ AI หาคำตอบ...",
                                color = lg.secondaryText
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OrbViolet,
                            unfocusedBorderColor = Color.White.copy(alpha = if (lg.isDark) 0.28f else 0.72f),
                            focusedTextColor = lg.primaryText,
                            unfocusedTextColor = lg.primaryText
                        )
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LiquidGlassActionButton(
                        text = if (askAiLoading) "AI กำลังคิดคำตอบ..." else "ส่งคำถามหาคำตอบ AI",
                        icon = Icons.Rounded.Send,
                        accentColors = listOf(Color(0xFF6366F1), OrbViolet),
                        onClick = {
                            if (!askAiLoading && askAiInput.isNotBlank()) {
                                viewModel.submitInAppAskAi()
                            }
                        }
                    )
                }
            }

            if (askAiMessages.isEmpty()) {
                item {
                    GlassCard(contentPadding = 16.dp) {
                        Text(
                            text = "ผู้ช่วยหาคำตอบ AI พร้อมใช้งานแล้ว",
                            style = MaterialTheme.typography.titleMedium,
                            color = accent
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "• พิมพ์โจทย์หรือคำถามด้านบนได้เลย หรือกดปุ่มลอย ถาม AI บนแอปอื่นเพื่อให้ AI อ่านภาพและข้อความบนหน้าจอแล้วตอบให้ทันที!\n" +
                                "• รองรับทั้ง Gemini Vision (ส่งภาพ+ข้อความ), OpenRouter/OpenAI และ AI ฟรีในตัวแบบไม่ต้องใส่ Key",
                            style = MaterialTheme.typography.bodyMedium,
                            color = lg.secondaryText
                        )
                    }
                }
            } else {
                items(askAiMessages, key = { it.id }) { msg ->
                    GlassCard(
                        borderColor = if (msg.isUser) OrbViolet else if (msg.isError) StatusError else accent,
                        glowTint = if (msg.isUser) LiveViolet.copy(alpha = 0.14f) else OrbSky.copy(alpha = 0.08f),
                        contentPadding = 14.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (msg.isUser) "คุณ" else msg.providerLabel.ifBlank { "AI Assistant" },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (msg.isUser) OrbViolet else if (msg.isError) StatusError else accent,
                                fontWeight = FontWeight.Bold
                            )
                            if (!msg.isUser) {
                                TextButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("AI Answer", msg.text))
                                    Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp), tint = accent)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(s.copyAction, color = accent)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = msg.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = lg.primaryText
                        )
                    }
                }
            }

            if (askAiLoading) {
                item {
                    GlassCard(borderColor = OrbViolet, contentPadding = 14.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = OrbViolet)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("กำลังวิเคราะห์และเรียบเรียงคำตอบ...", style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
                        }
                    }
                }
            }
        } else {
            // Source -> Target quick selector + Swap + Style + Context Memory
            item {
                GlassCard(contentPadding = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${settings.sourceLanguage.nativeLabel} → ${settings.targetLanguage.nativeLabel}",
                            style = MaterialTheme.typography.labelLarge,
                            color = accent
                        )
                        TextButton(onClick = { viewModel.swapSourceAndTargetLanguages() }) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = s.swapLanguages, tint = accent, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(s.swapLanguages, color = accent)
                        }
                    }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TargetLanguage.entries.forEach { target ->
                        FilterChip(
                            selected = settings.targetLanguage == target,
                            onClick = { viewModel.setTargetLanguage(target) },
                            label = { Text(target.nativeLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OrbViolet.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else OrbViolet
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(s.styleLabel, style = MaterialTheme.typography.labelLarge, color = lg.primaryText)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(
                            label = "Context: $contextCount",
                            color = if (contextCount > 0) accent else lg.secondaryText
                        )
                        if (contextCount > 0) {
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    viewModel.clearContext()
                                    Toast.makeText(context, s.contextClearedToast, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = s.clearContext, tint = StatusWarning, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TranslationStyle.entries.forEach { style ->
                        FilterChip(
                            selected = settings.translationStyle == style,
                            onClick = { viewModel.setTranslationStyle(style) },
                            label = { Text(style.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                                selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                            )
                        )
                    }
                }
            }
        }

        // Original Text Input Card
        item {
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(s.originalTextLabel, style = MaterialTheme.typography.titleMedium, color = lg.primaryText)
                    if (inputText.isNotEmpty()) {
                        TextButton(onClick = { viewModel.setManualInputText("") }) {
                            Text(s.clearText, color = lg.secondaryText)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { viewModel.setManualInputText(it) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 7,
                    placeholder = { Text(s.inputPlaceholder, color = lg.secondaryText) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = if (lg.isDark) 0.28f else 0.72f),
                        focusedTextColor = lg.primaryText,
                        unfocusedTextColor = lg.primaryText
                    )
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { viewModel.translateManualText(forceBypassCache = false) },
                        enabled = !isBusy && inputText.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(s.translatingAction)
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(s.translateAction)
                        }
                    }
                    OutlinedButton(
                        onClick = { viewModel.translateManualText(forceBypassCache = true) },
                        enabled = !isBusy && inputText.isNotBlank(),
                        border = BorderStroke(1.dp, accent)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = s.retranslateAction, tint = accent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(s.retranslateAction, color = accent)
                    }
                }
            }
        }

        // Error Card
        latestError?.let { error ->
            item {
                GlassCard(borderColor = StatusError, glowTint = StatusError.copy(alpha = 0.14f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = StatusError)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(s.statusError, style = MaterialTheme.typography.titleMedium, color = StatusError)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(error.userMessage, style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenSettingsTab,
                            colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                        ) { Text(s.navSettings) }
                        TextButton(onClick = { viewModel.clearLatestError() }) { Text("ล้าง", color = lg.secondaryText) }
                    }
                }
            }
        }

        // Translated Result Card
        latestResult?.let { result ->
            item {
                GlassCard(borderColor = accent, glowTint = LiquidBlue.copy(alpha = 0.08f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${s.translatedOutputLabel} (${result.targetLanguage.nativeLabel})",
                            style = MaterialTheme.typography.titleMedium,
                            color = accent
                        )
                        StatusPill(
                            label = if (result.isDemoResult) "DEMO" else result.detectedLanguage.nativeLabel,
                            color = if (result.isDemoResult) StatusWarning else StatusSuccess
                        )
                    }

                    if (result.mcpToolsUsed.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Hub, contentDescription = null, tint = OrbViolet, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "MCP: ${result.mcpToolsUsed.joinToString(", ")}",
                                style = MaterialTheme.typography.labelMedium,
                                color = OrbViolet
                            )
                        }
                    }

                    result.confidenceWarning?.let { warning ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("$warning", style = MaterialTheme.typography.bodyMedium, color = StatusWarning)
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = result.translatedText,
                        style = MaterialTheme.typography.titleMedium,
                        color = lg.primaryText,
                        fontWeight = FontWeight.Medium
                    )

                    result.toneNote?.let { note ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("$note", style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
                    }

                    if (result.preservedTerms.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Terms: ${result.preservedTerms.joinToString(", ")}",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Translation", result.translatedText))
                                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(s.copyAction)
                        }
                        OutlinedButton(
                            onClick = { viewModel.retranslateLatest() },
                            border = BorderStroke(1.dp, accent)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(s.retranslateAction, color = accent)
                        }
                        OutlinedButton(
                            onClick = { showAlternatives = !showAlternatives },
                            border = BorderStroke(1.dp, GamingIndigo)
                        ) {
                            Icon(
                                imageVector = if (showAlternatives) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = OrbViolet,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("${s.alternativesLabel} (${result.alternatives.size})", color = OrbViolet)
                        }
                    }

                    if (showAlternatives && result.alternatives.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (lg.isDark) Color.Black.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.55f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(s.alternativesLabel, style = MaterialTheme.typography.labelLarge, color = accent)
                            result.alternatives.forEachIndexed { idx, alt ->
                                Text("${idx + 1}. $alt", style = MaterialTheme.typography.bodyMedium, color = lg.primaryText)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "${result.providerName} • ${result.latencyMs}ms • Context: ${result.usedContextCount}" +
                            if (result.fromCache) " • Cache" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = lg.secondaryText
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun GamingGlossaryDialog(
    title: String,
    entries: List<com.aiscreentranslator.data.local.db.GlossaryEntity>,
    onAdd: (String, String, String, String) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var sourceTerm by remember { mutableStateOf("") }
    var targetTerm by remember { mutableStateOf("") }
    var gameTitle by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = sourceTerm,
                    onValueChange = { sourceTerm = it },
                    label = { Text("Source Term") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetTerm,
                    onValueChange = { targetTerm = it },
                    label = { Text("Target Translation") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = gameTitle,
                    onValueChange = { gameTitle = it },
                    label = { Text("Game Title (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (sourceTerm.isNotBlank() && targetTerm.isNotBlank()) {
                            onAdd(sourceTerm, targetTerm, "Custom", gameTitle)
                            sourceTerm = ""
                            targetTerm = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidBlue)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Term")
                }

                if (entries.isNotEmpty()) {
                    LazyColumn(modifier = Modifier.height(150.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(entries, key = { it.id }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LiquidBlue.copy(alpha = 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${item.sourceTerm} → ${item.targetTerm}", style = MaterialTheme.typography.bodyMedium)
                                    if (item.gameTitle.isNotBlank()) {
                                        Text(item.gameTitle, style = MaterialTheme.typography.labelMedium, color = LiquidBlue)
                                    }
                                }
                                IconButton(onClick = { onDelete(item.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = StatusError, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } }
    )
}
