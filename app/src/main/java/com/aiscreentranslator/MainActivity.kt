package com.aiscreentranslator

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.service.PermissionHelper
import com.aiscreentranslator.service.ScreenTranslatorForegroundService
import com.aiscreentranslator.ui.dashboard.DashboardScreen
import com.aiscreentranslator.ui.history.HistoryScreen
import com.aiscreentranslator.ui.i18n.LocalAppStrings
import com.aiscreentranslator.ui.i18n.ProvideAppStrings
import com.aiscreentranslator.ui.settings.SettingsScreen
import com.aiscreentranslator.ui.theme.AiScreenTranslatorTheme
import com.aiscreentranslator.ui.theme.CyanGlow
import com.aiscreentranslator.ui.theme.LiquidBlue
import com.aiscreentranslator.ui.theme.LiquidMetaballNavBar
import com.aiscreentranslator.ui.theme.LocalLiquidGlass
import com.aiscreentranslator.ui.theme.PremiumDarkBackdrop
import com.aiscreentranslator.ui.translate.TranslationScreen
import com.aiscreentranslator.ui.viewmodel.TranslatorViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: TranslatorViewModel by viewModels()

    private var pendingStartMode: CaptureMode = CaptureMode.INSTANT
    private var pendingOpenAskAi: Boolean = false
    private var pendingOpenCircleAi: Boolean = false
    private var hasOverlayPermState by mutableStateOf(false)
    private var hasNotifPermState by mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermState = granted || PermissionHelper.hasNotificationPermission(this)
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val openAsk = pendingOpenAskAi
        val openCircle = pendingOpenCircleAi
        pendingOpenAskAi = false
        pendingOpenCircleAi = false
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenTranslatorForegroundService.startWithProjection(
                context = this,
                resultCode = result.resultCode,
                projectionData = data,
                mode = pendingStartMode,
                openAskAiImmediately = openAsk,
                openCircleAiImmediately = openCircle
            )
            val label = when {
                openCircle -> "วงกลมรอบสิ่งที่อยากให้ AI หาคำตอบได้เลย"
                openAsk -> "โหมดถาม AI พร้อมใช้งาน"
                pendingStartMode == CaptureMode.LIVE -> "AI Screen Translator (Live)"
                else -> "AI Screen Translator (Instant)"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            // Move app to background cleanly so live capture / Circle AI targets the user's real screen, never our own Dashboard!
            moveTaskToBack(true)
        } else {
            Toast.makeText(
                this,
                "ไม่ได้รับสิทธิ์การจับภาพหน้าจอ",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()

        setContent {
            val settings by viewModel.settings.collectAsState()
            ProvideAppStrings(appLanguage = settings.appLanguage) {
                AiScreenTranslatorTheme(
                    themeMode = settings.themeMode,
                    glassFrost = settings.glassFrost
                ) {
                    MainAppShell(
                        viewModel = viewModel,
                        hasOverlayPermission = hasOverlayPermState,
                        hasNotificationPermission = hasNotifPermState,
                        onRequestOverlayPermission = {
                            startActivity(PermissionHelper.createOverlayPermissionIntent(this))
                        },
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onStartCapture = { mode ->
                            pendingOpenAskAi = false
                            pendingOpenCircleAi = false
                            startCaptureFlow(mode)
                        },
                        onStartAskAiOverlay = { startAskAiOverlayFlow() },
                        onStartCircleAskAiOverlay = { startCircleAskAiOverlayFlow() },
                        onStopCapture = { ScreenTranslatorForegroundService.stop(this) },
                        onSwitchLiveMode = { mode -> ScreenTranslatorForegroundService.switchMode(this, mode) },
                        onTranslateNow = {
                            // Translate the user's real screen, never our own Dashboard: hide the app first.
                            ScreenTranslatorForegroundService.translateNow(this)
                            moveTaskToBack(true)
                        },
                        onShowFloatingButton = {
                            ScreenTranslatorForegroundService.showFloatingButton(this)
                            Toast.makeText(this, "แสดงปุ่มลอยบนหน้าจอแล้ว", Toast.LENGTH_SHORT).show()
                            moveTaskToBack(true)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as AiScreenTranslatorApp).container.runtimeState.setOwnAppForeground(true)
        refreshPermissions()
    }

    override fun onPause() {
        (application as AiScreenTranslatorApp).container.runtimeState.setOwnAppForeground(false)
        super.onPause()
    }

    private fun refreshPermissions() {
        hasOverlayPermState = PermissionHelper.canDrawOverlays(this)
        hasNotifPermState = PermissionHelper.hasNotificationPermission(this)
    }

    private fun startAskAiOverlayFlow() {
        val status = viewModel.serviceStatus.value
        val running = status == com.aiscreentranslator.domain.model.ServiceStatus.ACTIVE_INSTANT ||
            status == com.aiscreentranslator.domain.model.ServiceStatus.ACTIVE_LIVE ||
            status == com.aiscreentranslator.domain.model.ServiceStatus.PROTECTED_SCREEN
        if (running) {
            ScreenTranslatorForegroundService.triggerAskAi(this)
            moveTaskToBack(true)
        } else {
            pendingOpenCircleAi = false
            pendingOpenAskAi = true
            startCaptureFlow(CaptureMode.INSTANT)
        }
    }

    private fun startCircleAskAiOverlayFlow() {
        val status = viewModel.serviceStatus.value
        val running = status == com.aiscreentranslator.domain.model.ServiceStatus.ACTIVE_INSTANT ||
            status == com.aiscreentranslator.domain.model.ServiceStatus.ACTIVE_LIVE ||
            status == com.aiscreentranslator.domain.model.ServiceStatus.PROTECTED_SCREEN
        if (running) {
            ScreenTranslatorForegroundService.triggerCircleAskAi(this)
            moveTaskToBack(true)
        } else {
            pendingOpenAskAi = false
            pendingOpenCircleAi = true
            startCaptureFlow(CaptureMode.INSTANT)
        }
    }

    private fun startCaptureFlow(mode: CaptureMode) {
        refreshPermissions()
        if (!hasOverlayPermState) {
            pendingOpenAskAi = false
            pendingOpenCircleAi = false
            Toast.makeText(this, "ต้องอนุญาตสิทธิ์แสดงทับแอปอื่นก่อนใช้งาน", Toast.LENGTH_LONG).show()
            startActivity(PermissionHelper.createOverlayPermissionIntent(this))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPermState) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        pendingStartMode = mode
        mediaProjectionLauncher.launch(PermissionHelper.createScreenCaptureIntent(this))
    }
}

private data class NavTab(val label: String, val icon: ImageVector)

@Composable
private fun MainAppShell(
    viewModel: TranslatorViewModel,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartCapture: (CaptureMode) -> Unit,
    onStartAskAiOverlay: () -> Unit,
    onStartCircleAskAiOverlay: () -> Unit,
    onStopCapture: () -> Unit,
    onSwitchLiveMode: (CaptureMode) -> Unit,
    onTranslateNow: () -> Unit,
    onShowFloatingButton: () -> Unit
) {
    val s = LocalAppStrings.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var translateTabAskAiMode by rememberSaveable { mutableStateOf(false) }
    val tabs = listOf(
        NavTab(s.navDashboard, Icons.Rounded.Dashboard),
        NavTab(s.navTranslate, Icons.Rounded.Translate),
        NavTab(s.navHistory, Icons.Rounded.History),
        NavTab(s.navSettings, Icons.Rounded.Settings)
    )

    PremiumDarkBackdrop {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                // Floating iOS-27 Liquid Glass Bottom Navigation Bar with Metaball (smin) Sliding Droplet!
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    LiquidMetaballNavBar(
                        selectedIndex = selectedTab,
                        tabs = tabs.map { it.label to it.icon },
                        onSelectTab = { selectedTab = it }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (selectedTab) {
                    0 -> DashboardScreen(
                        viewModel = viewModel,
                        hasOverlayPermission = hasOverlayPermission,
                        hasNotificationPermission = hasNotificationPermission,
                        onRequestOverlayPermission = onRequestOverlayPermission,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onStartCapture = onStartCapture,
                        onStartAskAiOverlay = onStartAskAiOverlay,
                        onStartCircleAskAiOverlay = onStartCircleAskAiOverlay,
                        onStopCapture = onStopCapture,
                        onSwitchLiveMode = onSwitchLiveMode,
                        onOpenTranslateTab = {
                            translateTabAskAiMode = false
                            selectedTab = 1
                        },
                        onOpenAskAiTab = {
                            translateTabAskAiMode = true
                            selectedTab = 1
                        },
                        onOpenSettingsTab = { selectedTab = 3 },
                        onTranslateNow = onTranslateNow,
                        onShowFloatingButton = onShowFloatingButton
                    )

                    1 -> TranslationScreen(
                        viewModel = viewModel,
                        initialAskAiMode = translateTabAskAiMode,
                        onAskAiModeChanged = { translateTabAskAiMode = it },
                        onOpenSettingsTab = { selectedTab = 3 }
                    )

                    2 -> HistoryScreen(viewModel = viewModel)

                    3 -> SettingsScreen(viewModel = viewModel)
                }
            }
        }
    }
}
