package com.englishcoach.app

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.englishcoach.app.ui.components.PrivacyFirstLaunchDialog
import com.englishcoach.app.ui.exam.ExamController
import com.englishcoach.app.ui.exam.ExamRoute
import com.englishcoach.app.ui.review.MistakeDeckController
import com.englishcoach.app.ui.review.MistakeDeckRoute
import com.englishcoach.app.ui.roleplay.RoleplayController
import com.englishcoach.app.ui.roleplay.RoleplayRoute
import com.englishcoach.app.ui.settings.SettingsController
import com.englishcoach.app.ui.settings.SettingsRoute
import com.englishcoach.app.ui.theme.EnglishCoachTheme
import kotlinx.coroutines.launch

private enum class MainTab(val labelZh: String) {
    ROLEPLAY("角色對話"),
    EXAM("檢定考場"),
    REVIEW("錯題閃卡"),
    SETTINGS("設定與金鑰")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as EnglishCoachApplication
        val container = app.container

        val roleplayController = RoleplayController(container)
        val examController = ExamController(container)
        val reviewController = MistakeDeckController(container)
        val settingsController = SettingsController(container)

        setContent {
            val prefs by container.preferences.stateFlow.collectAsState(initial = com.englishcoach.app.core.security.AppPreferencesState())
            val examUi by examController.ui.collectAsState()
            val scope = rememberCoroutineScope()
            var currentTab by remember { mutableStateOf(MainTab.ROLEPLAY) }
            var previousTab by remember { mutableStateOf(MainTab.ROLEPLAY) }

            LaunchedEffect(currentTab) {
                if (previousTab == MainTab.REVIEW && currentTab != MainTab.REVIEW) {
                    reviewController.flushPendingDeleteOnLeave()
                }
                previousTab = currentTab
                when (currentTab) {
                    MainTab.ROLEPLAY -> roleplayController.refreshPersonas()
                    MainTab.REVIEW -> reviewController.refreshDeck()
                    else -> Unit
                }
            }

            // Keep screen ON strictly during live exam session
            DisposableEffect(examUi.isExamInProgress) {
                if (examUi.isExamInProgress) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            val micLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { _ -> }

            val exportLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/json")
            ) { uri ->
                if (uri != null) settingsController.exportBackupToUri(uri)
            }

            val importLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) settingsController.stageImportFromUri(uri)
            }

            EnglishCoachTheme(themeMode = prefs.themeMode, fontScaleTier = prefs.fontScaleTier) {
                if (!prefs.privacyDisclosureAccepted) {
                    PrivacyFirstLaunchDialog(
                        onAccept = {
                            scope.launch { container.preferences.setPrivacyAccepted(true) }
                        }
                    )
                }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val isWide = maxWidth >= 600.dp
                    if (isWide) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            NavigationRail(modifier = Modifier.statusBarsPadding()) {
                                MainTab.entries.forEach { tab ->
                                    NavigationRailItem(
                                        selected = currentTab == tab,
                                        onClick = { currentTab = tab },
                                        icon = { TabIcon(tab) },
                                        label = { Text(tab.labelZh) }
                                    )
                                }
                            }
                            TabBody(
                                currentTab = currentTab,
                                roleplayController = roleplayController,
                                examController = examController,
                                reviewController = reviewController,
                                settingsController = settingsController,
                                onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                onExport = { exportLauncher.launch("lingoforge_backup.json") },
                                onImport = { importLauncher.launch(arrayOf("application/json")) },
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    } else {
                        Scaffold(
                            bottomBar = {
                                NavigationBar {
                                    MainTab.entries.forEach { tab ->
                                        NavigationBarItem(
                                            selected = currentTab == tab,
                                            onClick = { currentTab = tab },
                                            icon = { TabIcon(tab) },
                                            label = { Text(tab.labelZh) }
                                        )
                                    }
                                }
                            }
                        ) { innerPadding ->
                            TabBody(
                                currentTab = currentTab,
                                roleplayController = roleplayController,
                                examController = examController,
                                reviewController = reviewController,
                                settingsController = settingsController,
                                onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                onExport = { exportLauncher.launch("lingoforge_backup.json") },
                                onImport = { importLauncher.launch(arrayOf("application/json")) },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = innerPadding.calculateBottomPadding())
                                    .consumeWindowInsets(
                                        PaddingValues(bottom = innerPadding.calculateBottomPadding())
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: MainTab) {
    val icon = when (tab) {
        MainTab.ROLEPLAY -> Icons.Default.Home
        MainTab.EXAM -> Icons.Default.Build
        MainTab.REVIEW -> Icons.Default.Check
        MainTab.SETTINGS -> Icons.Default.Settings
    }
    Icon(icon, contentDescription = tab.labelZh)
}

@Composable
private fun TabBody(
    currentTab: MainTab,
    roleplayController: RoleplayController,
    examController: ExamController,
    reviewController: MistakeDeckController,
    settingsController: SettingsController,
    onRequestMic: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (currentTab) {
        MainTab.ROLEPLAY -> RoleplayRoute(roleplayController, modifier)
        MainTab.EXAM -> ExamRoute(examController, onRequestMic, modifier)
        MainTab.REVIEW -> MistakeDeckRoute(reviewController, modifier)
        MainTab.SETTINGS -> SettingsRoute(settingsController, onExport, onImport, modifier)
    }
}
