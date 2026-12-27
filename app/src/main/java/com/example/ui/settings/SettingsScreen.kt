package com.example.ui.settings

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.doc.ControlScreens
import com.example.ui.common.RegistryGroup
import com.example.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit, onOpenSelfTest: () -> Unit = {}) {
    val context = LocalContext.current
    // The self-test is a developer tool: visible in debug builds only (WP1.6c).
    val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("These settings apply to all projects.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))

            // made from the settings registry (V3, C4): the same list the JSON and the AI use
            for (group in ControlScreens.MOTION + ControlScreens.APP) {
                SectionHeader(group)
                RegistryGroup(vm, group)
                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            }

            if (isDebuggable) {
                SectionHeader("Diagnostics")
                OutlinedButton(onClick = onOpenSelfTest, modifier = Modifier.fillMaxWidth()) {
                    Text("GLES self-test")
                }
            }

            Spacer(Modifier.height(32.dp))
            Text("RigScript v1.0 — Offline AI Animator",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f))
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary)
}
