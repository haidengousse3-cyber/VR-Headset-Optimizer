package com.questoptimizer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.service.AutoOptimizerPhase
import com.questoptimizer.data.InstalledApp

private val Background = Color(0xFF0B111C)
private val Panel = Color(0xFF141E2D)
private val Rail = Color(0xFF101825)
private val Accent = Color(0xFF68E5D2)
private val Muted = Color(0xFFA3B4C8)
private val Border = Color(0xFF314052)
private val Error = Color(0xFFFFB4AB)

private val OptimizerColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF082B28),
    primaryContainer = Color(0xFF193F3D),
    onPrimaryContainer = Color(0xFFAEF5E7),
    secondary = Color(0xFF9DBDFF),
    secondaryContainer = Color(0xFF233655),
    onSecondaryContainer = Color(0xFFC8DCFF),
    background = Background,
    surface = Panel,
    surfaceVariant = Color(0xFF202C3D),
    onBackground = Color(0xFFF1F5FC),
    onSurface = Color(0xFFF1F5FC),
    onSurfaceVariant = Muted,
    outline = Border,
    error = Error,
    errorContainer = Color(0xFF4A2327),
    onErrorContainer = Color(0xFFFFDAD6),
)

private enum class Page(val title: String, val short: String, val symbol: String) {
    Dashboard("Dashboard", "Home", "⌂"),
    Library("Game library", "Library", "▦"),
    Connection("Connection", "ADB", "↔"),
    Editor("Game profile", "Profile", "≡"),
}

@Composable
fun QuestOptimizerApp(state: OptimizerUiState, actions: OptimizerActions) {
    var page by rememberSaveable { mutableStateOf(Page.Dashboard.name) }
    var editorPackage by rememberSaveable { mutableStateOf("") }
    var editorName by rememberSaveable { mutableStateOf("") }
    val activePage = Page.valueOf(page)
    val navPage = if (activePage == Page.Editor) Page.Library else activePage
    BackHandler(enabled = activePage != Page.Dashboard) {
        page = if (activePage == Page.Editor) Page.Library.name else Page.Dashboard.name
    }
    val openEditor: (String, String) -> Unit = { packageName, appName ->
        editorPackage = packageName
        editorName = appName
        page = Page.Editor.name
    }

    MaterialTheme(colorScheme = OptimizerColors) {
        Surface(color = Background, modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 720.dp
                Row(Modifier.fillMaxSize()) {
                    if (wide) {
                        SideNavigation(navPage, state, onSelect = { page = it.name })
                    }
                    Column(Modifier.weight(1f).fillMaxSize()) {
                        TopHeader(activePage, state, wide, onBack = { page = Page.Library.name })
                        if (state.busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Panel)
                        }
                        val banner = state.error ?: state.message
                        if (banner != null) {
                            StatusBanner(banner, state.error != null, actions::clearMessage)
                        }
                        if (state.demoMode) {
                            Surface(color = Color(0xFF243246), modifier = Modifier.fillMaxWidth()) {
                                Text("Demo mode · Changes are simulated", Modifier.padding(horizontal = 18.dp, vertical = 7.dp), color = Muted, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            val contentModifier = Modifier.widthIn(max = 1120.dp).fillMaxWidth().fillMaxSize()
                            when (activePage) {
                                Page.Dashboard -> DashboardPage(state, actions, wide, contentModifier, onOpenLibrary = { page = Page.Library.name }, onConnect = { page = Page.Connection.name }, openEditor = openEditor)
                                Page.Library -> LibraryPage(state, actions, contentModifier, openEditor)
                                Page.Connection -> ConnectionPage(state, actions, contentModifier, wide)
                                Page.Editor -> key(editorPackage) {
                                    ProfileEditor(state, actions, contentModifier, editorPackage, editorName) { page = Page.Library.name }
                                }
                            }
                        }
                        if (!wide) {
                            BottomNavigation(navPage) { page = it.name }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SideNavigation(selected: Page, state: OptimizerUiState, onSelect: (Page) -> Unit) {
    Surface(color = Rail, modifier = Modifier.width(216.dp).fillMaxHeight()) {
        Column(Modifier.fillMaxSize().padding(14.dp)) {
            Row(Modifier.padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Accent), contentAlignment = Alignment.Center) {
                    Text("Q", color = Background, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("QUEST", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("OPTIMIZER", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(26.dp))
            listOf(Page.Dashboard, Page.Library, Page.Connection).forEach { page ->
                val isSelected = page == selected
                Surface(
                    onClick = { onSelect(page) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) Color(0xFF1D403D) else Rail,
                    contentColor = if (isSelected) Accent else Muted,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { NavSymbol(page) }
                        Text(page.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            HorizontalDivider(color = Border)
            Column(Modifier.padding(top = 16.dp, bottom = 5.dp)) {
                Text(modelName(state.deviceModel), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(7.dp))
                ConnectionStatus(state)
            }
        }
    }
}

@Composable
private fun BottomNavigation(selected: Page, onSelect: (Page) -> Unit) {
    NavigationBar(containerColor = Rail) {
        listOf(Page.Dashboard, Page.Library, Page.Connection).forEach { page ->
            NavigationBarItem(selected = page == selected, onClick = { onSelect(page) }, icon = { NavSymbol(page) }, label = { Text(page.short) })
        }
    }
}

@Composable
private fun NavSymbol(page: Page) = Text(page.symbol, fontSize = 25.sp, fontWeight = FontWeight.Bold)

@Composable
private fun TopHeader(page: Page, state: OptimizerUiState, wide: Boolean, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = if (wide) 26.dp else 16.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (page == Page.Editor) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text("‹  Library") }
        }
        Column(Modifier.weight(1f)) {
            Text(page.title, style = if (wide) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (wide && page != Page.Editor) {
                Text(when (page) { Page.Dashboard -> "Headset overview"; Page.Library -> "Manage your apps and performance profiles"; else -> "Local wireless debugging" }, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        if (wide && page != Page.Editor) ConnectionStatus(state)
    }
    HorizontalDivider(color = Border.copy(alpha = .55f))
}

@Composable
private fun ConnectionStatus(state: OptimizerUiState) {
    val color = when { state.connectionChecking -> Muted; state.connected -> Accent; else -> Error }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(when { state.connectionChecking -> "Checking ADB"; state.connected -> "ADB connected"; else -> "ADB offline" }, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun StatusBanner(text: String, error: Boolean, dismiss: () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), color = if (error) MaterialTheme.colorScheme.errorContainer else Color(0xFF163B37)) {
        Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, modifier = Modifier.weight(1f).padding(vertical = 9.dp), color = if (error) MaterialTheme.colorScheme.onErrorContainer else Accent, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss", color = if (error) Error else Accent) }
        }
    }
}

@Composable
private fun DashboardPage(
    state: OptimizerUiState,
    actions: OptimizerActions,
    wide: Boolean,
    modifier: Modifier,
    onOpenLibrary: () -> Unit,
    onConnect: () -> Unit,
    openEditor: (String, String) -> Unit,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(if (wide) 26.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Brush.linearGradient(listOf(Color(0xFF203C49), Color(0xFF172437), Color(0xFF142032)))).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Text("YOUR HEADSET", style = MaterialTheme.typography.labelLarge, color = Accent)
            Text(modelName(state.deviceModel), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            ConnectionStatus(state)
            Text(
                when {
                    state.deviceModel == QuestModel.UNKNOWN -> "Headset optimization is available on Quest 2, Quest 3 and Quest 3S."
                    state.connected -> "Ready to manage profiles and monitor compatible games."
                    else -> "Connect wireless debugging to enable performance optimization."
                },
                color = Muted,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!state.connected) {
                Button(onClick = onConnect, modifier = Modifier.heightIn(min = 48.dp)) { Text("Set up connection") }
            } else {
                OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open game library") }
            }
        }

        if (wide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("Installed apps", state.apps.size.toString(), Modifier.weight(1f))
                StatCard("Saved profiles", state.profiles.size.toString(), Modifier.weight(1f))
                StatCard("Refresh rates", "72 / 90 / 120", Modifier.weight(1f))
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("Installed apps", state.apps.size.toString(), Modifier.weight(1f))
                StatCard("Saved profiles", state.profiles.size.toString(), Modifier.weight(1f))
            }
        }

        PanelCard {
            SectionTitle("Automatic optimization")
            val automation = state.automation
            StatusLabel(automation.phase.displayName(), if (automation.isRunning) Accent else Muted)
            if (automation.foregroundPackage != null) {
                val label = state.apps.firstOrNull { it.packageName == automation.foregroundPackage }?.appName ?: automation.foregroundPackage
                Text("Current app · $label", style = MaterialTheme.typography.bodyMedium)
            }
            automation.appliedProfile?.let { Text("Applied · ${it.appName}", style = MaterialTheme.typography.bodyMedium, color = Accent) }
            automation.error?.let { Text(it, color = Error, style = MaterialTheme.typography.bodyMedium) }
            if (automation.restorationPending && (!automation.isRunning ||
                    automation.phase == AutoOptimizerPhase.ERROR || automation.phase == AutoOptimizerPhase.DISCONNECTED)
            ) {
                Text("Restoration pending. Restore device settings before changing profiles.", color = Error, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Monitor the foreground app, apply its saved profile when compatible, and restore defaults when it exits.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (automation.isRunning || automation.restorationPending) {
                OutlinedButton(onClick = actions::stopAutomatic, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Stop and restore") }
            } else {
                Button(onClick = actions::startAutomatic, enabled = canOptimize(state), modifier = Modifier.heightIn(min = 48.dp)) { Text("Start monitoring") }
            }
        }

        PanelCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Saved profiles", Modifier.weight(1f))
                TextButton(onClick = onOpenLibrary, modifier = Modifier.heightIn(min = 48.dp)) { Text("Library") }
            }
            if (state.profiles.isEmpty()) {
                Text("Create a profile from your game library to use automatic optimization.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.heightIn(min = 48.dp)) { Text("Browse installed apps") }
            } else {
                state.profiles.take(5).forEach { profile ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AppIcon(state.apps.firstOrNull { it.packageName == profile.packageName }, profile.appName)
                        Column(Modifier.weight(1f)) {
                            Text(profile.appName, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(profileSummary(profile), color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { openEditor(profile.packageName, profile.appName) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Edit") }
                    }
                }
            }
        }
        PanelCard {
            SectionTitle("Restore device defaults")
            Text("Remove overrides saved by the optimizer and restore the device's previous settings.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = actions::reset, enabled = state.connected && !state.busy && !state.automation.isRunning, modifier = Modifier.heightIn(min = 48.dp)) { Text("Restore defaults") }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(15.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, color = Accent, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(label, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryPage(state: OptimizerUiState, actions: OptimizerActions, modifier: Modifier, openEditor: (String, String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    val savedByPackage = state.profiles.associateBy { it.packageName }
    val installedByPackage = state.apps.associateBy { it.packageName }
    val entries = (state.apps.map { LibraryEntry(it.packageName, it.appName, it, savedByPackage[it.packageName]) } +
        state.profiles.filter { it.packageName !in installedByPackage }.map { LibraryEntry(it.packageName, it.appName, null, it) })
        .filter { entry ->
            val matches = entry.appName.contains(search, true) || entry.packageName.contains(search, true)
            matches && when (filter) { "VR games" -> entry.app?.isVrApp == true; "Saved profiles" -> entry.profile != null; else -> true }
        }
        .sortedBy { it.appName.lowercase() }

    Column(modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.weight(1f), label = { Text("Search apps or packages") }, singleLine = true)
            OutlinedButton(onClick = actions::refresh, enabled = !state.appsLoading && !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Refresh") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "VR games", "Saved profiles").forEach { option ->
                FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        Text(if (state.appsLoading) "Scanning installed applications…" else "${entries.size} ${if (entries.size == 1) "app" else "apps"}", color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (state.appsLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
        if (entries.isEmpty() && !state.appsLoading) {
            PanelCard {
                SectionTitle(if (search.isBlank()) "No apps found" else "No matching apps")
                Text(if (search.isBlank()) "Installed launchable apps will appear here. Refresh the scan to check again." else "Try another search or change the filter.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(entries, key = { it.packageName }) { entry ->
                PanelCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AppIcon(entry.app, entry.appName)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(entry.appName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.packageName, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.profile?.let(::profileSummary) ?: if (entry.app?.isVrApp == true) "VR app · No profile" else "No profile", color = if (entry.profile != null) Accent else Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = { openEditor(entry.packageName, entry.appName) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (entry.profile == null) "Create profile" else "Edit profile")
                        }
                        if (entry.app != null) {
                            if (entry.profile != null) {
                                Button(onClick = { actions.launchOptimized(entry.profile) }, enabled = canOptimize(state), modifier = Modifier.heightIn(min = 48.dp)) { Text("Launch optimized") }
                            }
                            TextButton(onClick = { actions.launchApp(entry.packageName) }, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Launch app") }
                        } else {
                            Text("App not installed", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 12.dp))
                        }
                    }
                }
            }
        }
    }
}

private data class LibraryEntry(val packageName: String, val appName: String, val app: InstalledApp?, val profile: GameProfile?)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileEditor(state: OptimizerUiState, actions: OptimizerActions, modifier: Modifier, packageName: String, appName: String, onBack: () -> Unit) {
    val saved = state.profiles.firstOrNull { it.packageName == packageName }
    val newerHeadset = state.deviceModel == QuestModel.QUEST_3 || state.deviceModel == QuestModel.QUEST_3S
    val maxDimension = if (newerHeadset) 3072 else 2560
    var width by rememberSaveable(packageName) { mutableStateOf((saved?.width ?: if (newerHeadset) 1680 else 1440).toString()) }
    var height by rememberSaveable(packageName) { mutableStateOf((saved?.height ?: if (newerHeadset) 1760 else 1584).toString()) }
    var refreshRate by rememberSaveable(packageName) { mutableStateOf(saved?.refreshRate ?: 72) }
    var cpuLevel by rememberSaveable(packageName) { mutableStateOf(saved?.cpuLevel ?: 2) }
    var gpuLevel by rememberSaveable(packageName) { mutableStateOf(saved?.gpuLevel ?: 2) }
    var foveationLevel by rememberSaveable(packageName) { mutableStateOf(saved?.foveationLevel ?: 2) }
    var confirmDelete by remember { mutableStateOf(false) }
    val validWidth = width.toIntOrNull()?.takeIf { it in 1024..maxDimension }
    val validHeight = height.toIntOrNull()?.takeIf { it in 1024..maxDimension }
    val profile = if (validWidth != null && validHeight != null) GameProfile(packageName, appName, validWidth, validHeight, refreshRate, cpuLevel, gpuLevel, foveationLevel) else null
    val installed = state.apps.firstOrNull { it.packageName == packageName }

    Column(modifier.verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            AppIcon(installed, appName)
            Column(Modifier.weight(1f)) {
                Text(appName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(packageName, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        PanelCard {
            SectionTitle("Render resolution")
            Text("Per-eye texture dimensions · 1024–$maxDimension pixels", color = Muted, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = width, onValueChange = { if (it.all(Char::isDigit) && it.length <= 4) width = it }, modifier = Modifier.weight(1f), label = { Text("Width") }, isError = validWidth == null, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(value = height, onValueChange = { if (it.all(Char::isDigit) && it.length <= 4) height = it }, modifier = Modifier.weight(1f), label = { Text("Height") }, isError = validHeight == null, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            if (profile == null) Text("Enter values within the headset's supported range.", color = Error, style = MaterialTheme.typography.bodySmall)
            Text("Choose a modest resolution increase and monitor performance in each game.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        PanelCard {
            SectionTitle("Refresh rate")
            Options(listOf(72, 90, 120), refreshRate, { "$it Hz" }) { refreshRate = it }
            Text("The game must support the requested refresh rate.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        PanelCard {
            SectionTitle("Performance and foveation")
            Text("CPU level", fontWeight = FontWeight.Medium)
            Options((0..5).toList(), cpuLevel) { cpuLevel = it }
            Text("GPU level", fontWeight = FontWeight.Medium)
            Options((0..5).toList(), gpuLevel) { gpuLevel = it }
            Text("CPU and GPU levels are checked against live readings. Horizon OS manages the clocks.", color = Muted, style = MaterialTheme.typography.bodySmall)
            HorizontalDivider(color = Border)
            Text("Fixed foveation level", fontWeight = FontWeight.Medium)
            Options((0..4).toList(), foveationLevel) { foveationLevel = it }
            Text("Higher foveation can trade peripheral detail for GPU performance.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        PanelCard {
            Text("Launch optimized starts automatic monitoring and launches the app. Overrides apply after the game and runtime settings are verified.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { profile?.let(actions::saveProfile) }, enabled = profile != null && !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save profile") }
                OutlinedButton(onClick = { profile?.let(actions::launchOptimized) }, enabled = profile != null && canOptimize(state) && installed != null, modifier = Modifier.heightIn(min = 48.dp)) { Text("Launch optimized") }
                if (saved != null) TextButton(onClick = { confirmDelete = true }, enabled = !state.busy, colors = ButtonDefaults.textButtonColors(contentColor = Error), modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete") }
            }
            if (state.deviceModel == QuestModel.UNKNOWN) Text("Profiles can be saved here. Launch optimization requires a supported Quest headset.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete profile?") }, text = { Text("Remove the saved settings for $appName?") }, confirmButton = {
            TextButton(onClick = { confirmDelete = false; actions.deleteProfile(packageName); onBack() }) { Text("Delete", color = Error) }
        }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(values: List<Int>, selected: Int, label: (Int) -> String = { it.toString() }, onSelected: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        values.forEach { value -> FilterChip(selected = selected == value, onClick = { onSelected(value) }, label = { Text(label(value)) }, modifier = Modifier.heightIn(min = 48.dp)) }
    }
}

@Composable
private fun ConnectionPage(state: OptimizerUiState, actions: OptimizerActions, modifier: Modifier, wide: Boolean) {
    var pairingPort by rememberSaveable { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var connectPort by rememberSaveable { mutableStateOf("") }
    val validPairingPort = pairingPort.toIntOrNull()?.takeIf { it in 1..65535 }
    val validConnectPort = connectPort.toIntOrNull()?.takeIf { it in 1..65535 }
    Column(modifier.verticalScroll(rememberScrollState()).padding(if (wide) 26.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(17.dp)) {
        PanelCard {
            SectionTitle("Wireless ADB")
            ConnectionStatus(state)
            Text("Open Developer options in the headset's settings. Enable Wireless debugging, then choose Pair device with pairing code.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = actions::openWirelessSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open headset settings") }
        }
        PanelCard {
            SectionTitle("Pair this headset")
            Text("Enter the port from the pairing window and the six-digit code shown on the headset.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(value = pairingPort, onValueChange = { if (it.all(Char::isDigit) && it.length <= 5) pairingPort = it }, label = { Text("Pairing port") }, modifier = Modifier.fillMaxWidth(), singleLine = true, isError = pairingPort.isNotBlank() && validPairingPort == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(value = pairingCode, onValueChange = { if (it.all(Char::isDigit) && it.length <= 6) pairingCode = it }, label = { Text("Six-digit pairing code") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), visualTransformation = PasswordVisualTransformation())
            Button(onClick = { validPairingPort?.let { port -> actions.pair(port, pairingCode); pairingCode = "" } }, enabled = !state.busy && validPairingPort != null && pairingCode.length == 6, modifier = Modifier.heightIn(min = 48.dp)) { Text("Pair headset") }
        }
        PanelCard {
            SectionTitle("Connect manually")
            Text("If automatic connection fails after pairing, use the connection port from the main Wireless debugging screen. This port differs from the pairing port.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(value = connectPort, onValueChange = { if (it.all(Char::isDigit) && it.length <= 5) connectPort = it }, label = { Text("Connection port") }, modifier = Modifier.fillMaxWidth(), singleLine = true, isError = connectPort.isNotBlank() && validConnectPort == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedButton(onClick = { validConnectPort?.let(actions::connect) }, enabled = validConnectPort != null && !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Connect") }
            TextButton(onClick = actions::refreshConnection, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check connection") }
        }
    }
}

@Composable
private fun PanelCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) { content() }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun StatusLabel(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = .12f)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = color, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun AppIcon(app: InstalledApp?, name: String) {
    val bitmap = app?.icon
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(13.dp)).background(Color(0xFF263B52)), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text(name.take(1).uppercase().ifBlank { "?" }, color = Accent, fontSize = 25.sp, fontWeight = FontWeight.Bold)
    }
}

private fun canOptimize(state: OptimizerUiState): Boolean = state.connected && !state.busy && state.deviceModel != QuestModel.UNKNOWN

private fun profileSummary(profile: GameProfile): String = "${profile.width} × ${profile.height} · ${profile.refreshRate} Hz"

private fun modelName(model: QuestModel) = when (model) {
    QuestModel.QUEST_2 -> "Meta Quest 2"
    QuestModel.QUEST_3 -> "Meta Quest 3"
    QuestModel.QUEST_3S -> "Meta Quest 3S"
    QuestModel.UNKNOWN -> "Unknown headset"
}

private fun AutoOptimizerPhase.displayName() = when (this) {
    AutoOptimizerPhase.STOPPED -> "Monitoring off"
    AutoOptimizerPhase.WATCHING -> "Watching for games"
    AutoOptimizerPhase.APPLYING -> "Applying profile"
    AutoOptimizerPhase.APPLIED -> "Profile applied"
    AutoOptimizerPhase.DISCONNECTED -> "ADB disconnected"
    AutoOptimizerPhase.RESTORING -> "Restoring settings"
    AutoOptimizerPhase.ERROR -> "Needs attention"
}
