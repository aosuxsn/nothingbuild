package com.aiscreentranslator.ui.history

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.ui.i18n.LocalAppStrings
import com.aiscreentranslator.ui.theme.CyanGlow
import com.aiscreentranslator.ui.theme.GlassCard
import com.aiscreentranslator.ui.theme.LiquidBlue
import com.aiscreentranslator.ui.theme.LocalLiquidGlass
import com.aiscreentranslator.ui.theme.SectionHeader
import com.aiscreentranslator.ui.theme.StatusError
import com.aiscreentranslator.ui.theme.StatusWarning
import com.aiscreentranslator.ui.viewmodel.TranslatorViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(viewModel: TranslatorViewModel) {
    val context = LocalContext.current
    val s = LocalAppStrings.current
    val lg = LocalLiquidGlass.current
    val accent = if (lg.isDark) CyanGlow else LiquidBlue

    val historyItems by viewModel.filteredHistory.collectAsState()
    val query by viewModel.historyQuery.collectAsState()
    val favoritesOnly by viewModel.favoritesOnly.collectAsState()

    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    val dateFormatter = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text(s.deleteAllTitle) },
            text = { Text(s.deleteAllConfirm) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllHistory()
                        showDeleteAllConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusError)
                ) { Text(s.deleteAllAction) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) { Text(s.cancelAction) }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(
                    title = s.historyHeader,
                    icon = Icons.Rounded.History,
                    subtitle = s.historySubtitle,
                    modifier = Modifier.weight(1f)
                )
                if (historyItems.isNotEmpty()) {
                    IconButton(onClick = { showDeleteAllConfirm = true }) {
                        Icon(Icons.Rounded.DeleteForever, contentDescription = s.deleteAllAction, tint = StatusError)
                    }
                }
            }
        }

        item {
            GlassCard(contentPadding = 12.dp) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { viewModel.setHistoryQuery(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = accent) },
                    placeholder = { Text(s.searchPlaceholder, color = lg.secondaryText) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = if (lg.isDark) 0.28f else 0.72f),
                        focusedTextColor = lg.primaryText,
                        unfocusedTextColor = lg.primaryText
                    )
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !favoritesOnly,
                        onClick = { viewModel.setFavoritesOnly(false) },
                        label = { Text(s.filterAll) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = LiquidBlue.copy(alpha = 0.28f),
                            selectedLabelColor = if (lg.isDark) Color.White else LiquidBlue
                        )
                    )
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { viewModel.setFavoritesOnly(true) },
                        leadingIcon = { Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp), tint = StatusWarning) },
                        label = { Text(s.filterFavorites) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = StatusWarning.copy(alpha = 0.22f),
                            selectedLabelColor = lg.primaryText
                        )
                    )
                }
            }
        }

        if (historyItems.isEmpty()) {
            item {
                GlassCard {
                    Text(text = s.noHistoryYet, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
                }
            }
        } else {
            items(historyItems, key = { it.id }) { item ->
                GlassCard(contentPadding = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val srcLabel = SourceLanguage.fromCode(item.sourceLanguage).nativeLabel
                        val tgtLabel = TargetLanguage.fromCode(item.targetLanguage).nativeLabel
                        val styleLabel = TranslationStyle.fromId(item.translationStyle).displayName
                        val timeText = dateFormatter.format(Date(item.timestampMs))
                        Text(
                            text = "$srcLabel → $tgtLabel • $styleLabel • $timeText",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent
                        )
                        Row {
                            IconButton(onClick = { viewModel.toggleFavorite(item) }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = if (item.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    contentDescription = "Favorite",
                                    tint = if (item.isFavorite) StatusWarning else lg.secondaryText,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Translation", item.translatedText))
                                    Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = s.copyAction, tint = lg.secondaryText, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { viewModel.deleteHistoryItem(item.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = StatusError, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(item.originalText, style = MaterialTheme.typography.bodyMedium, color = lg.secondaryText)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(item.translatedText, style = MaterialTheme.typography.bodyLarge, color = lg.primaryText)
                }
            }
        }
    }
}
