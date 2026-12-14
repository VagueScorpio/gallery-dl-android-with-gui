package com.gallerydl.android.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Cookie
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.gallerydl.android.ui.GalleryDlViewModel
import com.gallerydl.android.util.Formatters

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: GalleryDlViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.settings.collectAsState()
    val credentials by viewModel.credentials.collectAsState()
    val cookieProfiles by viewModel.cookieProfiles.collectAsState()
    val configValidation by viewModel.configValidation.collectAsState()
    val engineInfo by viewModel.engineInfo.collectAsState()
    val archiveSize by viewModel.archiveSizeBytes.collectAsState()

    var rawConfigDraft by remember { mutableStateOf(settings.rawConfigJson) }
    var rateLimitDraft by remember { mutableStateOf(settings.rateLimit) }
    var retriesDraft by remember { mutableStateOf(settings.retries.toString()) }
    var userAgentDraft by remember { mutableStateOf(settings.userAgent) }
    var showAddCredentialDialog by remember { mutableStateOf(false) }
    var showPasteCookiesDialog by remember { mutableStateOf(false) }
    var isBatteryUnrestricted by remember {
        mutableStateOf(
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    LaunchedEffect(settings.rawConfigJson) {
        if (rawConfigDraft != settings.rawConfigJson) {
            rawConfigDraft = settings.rawConfigJson
        }
    }
    LaunchedEffect(settings.rateLimit) {
        if (rateLimitDraft != settings.rateLimit) {
            rateLimitDraft = settings.rateLimit
        }
    }
    LaunchedEffect(settings.retries) {
        val asText = settings.retries.toString()
        if (retriesDraft != asText) {
            retriesDraft = asText
        }
    }
    LaunchedEffect(settings.userAgent) {
        if (userAgentDraft != settings.userAgent) {
            userAgentDraft = settings.userAgent
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                isBatteryUnrestricted = pm.isIgnoringBatteryOptimizations(context.packageName)
                viewModel.refreshArchiveSize()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cookieFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importCookieFile(context, uri)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ---- 1. Cookies Manager ----
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Cookie, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Cookies Manager (Netscape cookies.txt)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "Import cookies.txt exported from your browser to access authenticated or age-gated galleries.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { cookieFilePicker.launch(arrayOf("text/plain", "*/*")) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import File")
                    }
                    FilledTonalButton(
                        onClick = { showPasteCookiesDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste Text")
                    }
                }

                if (cookieProfiles.isEmpty()) {
                    Text(
                        text = "No cookies imported yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    HorizontalDivider()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadioButton(
                            selected = cookieProfiles.none { it.isActive },
                            onClick = { viewModel.setActiveCookieProfile(null) },
                        )
                        Text(
                            text = "Disabled (do not send cookies)",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    cookieProfiles.forEach { profile ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RadioButton(
                                selected = profile.isActive,
                                onClick = { viewModel.setActiveCookieProfile(profile.id) },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "${profile.cookieCount} cookies · ${profile.domainCount} domains",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { viewModel.deleteCookieProfile(profile) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete cookie profile")
                            }
                        }
                    }
                }
            }
        }

        // ---- 2. Site Logins ----
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Site Logins",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    FilledTonalButton(onClick = { showAddCredentialDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }

                if (credentials.isEmpty()) {
                    Text(
                        text = "No site credentials saved. Add extractor username/password pairs (e.g. danbooru, deviantart, kemono).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    HorizontalDivider()
                    credentials.forEach { cred ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cred.site,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val passwordMask = if (cred.password.isEmpty()) "(no password)" else "••••••••"
                                Text(
                                    text = "${cred.username.ifBlank { "(no username)" }} · $passwordMask",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { viewModel.deleteCredential(cred.site) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove login")
                            }
                        }
                    }
                }
            }
        }

        // ---- 3. Raw gallery-dl.conf Editor ----
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "gallery-dl.conf Editor",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "Full gallery-dl JSON configuration (filename templates, extractor options, postprocessors, proxy, etc.).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = rawConfigDraft,
                    onValueChange = { rawConfigDraft = it },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    minLines = 8,
                    maxLines = 16,
                    modifier = Modifier.fillMaxWidth(),
                )

                val validation = configValidation
                if (validation != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (validation.valid) Icons.Default.CheckCircle else Icons.Default.Error,
                            contentDescription = null,
                            tint = if (validation.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (validation.valid) "Valid JSON configuration" else validation.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (validation.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { viewModel.saveRawConfig(rawConfigDraft) }) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Config")
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.validateAndFormatConfig(rawConfigDraft) { formatted ->
                                rawConfigDraft = formatted
                            }
                        },
                    ) {
                        Text("Validate & Format")
                    }
                    TextButton(onClick = { rawConfigDraft = viewModel.resetRawConfig() }) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }
        }

        // ---- 4. Storage, Network & Engine Info ----
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Storage & Network",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                SettingToggleRow(
                    title = "Export to Public Gallery / Downloads",
                    subtitle = "Copies files to Pictures/GalleryDL, Movies/GalleryDL, and Download/GalleryDL",
                    checked = settings.exportToPublicGallery,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(exportToPublicGallery = checked) }
                    },
                )

                SettingToggleRow(
                    title = "Duplicate Archive (SQLite)",
                    subtitle = "Skips previously downloaded items automatically (${Formatters.formatBytes(archiveSize)})",
                    checked = settings.useDuplicateArchive,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(useDuplicateArchive = checked) }
                    },
                )

                SettingToggleRow(
                    title = "Auto-Enqueue Shared Links",
                    subtitle = "Start downloading immediately when shared from another app",
                    checked = settings.autoEnqueueSharedUrls,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(autoEnqueueSharedUrls = checked) }
                    },
                )

                OutlinedButton(
                    onClick = { viewModel.clearDuplicateArchive() },
                ) {
                    Text("Clear Duplicate Archive")
                }

                HorizontalDivider()

                OutlinedTextField(
                    value = rateLimitDraft,
                    onValueChange = { rateLimitDraft = it },
                    label = { Text("Rate Limit (optional)") },
                    placeholder = { Text("e.g. 2M or 500K") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = retriesDraft,
                    onValueChange = { input ->
                        if (input.isEmpty() || input.all { it.isDigit() }) {
                            retriesDraft = input.take(2)
                        }
                    },
                    label = { Text("HTTP Retries (0–20)") },
                    placeholder = { Text("4") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = userAgentDraft,
                    onValueChange = { userAgentDraft = it },
                    label = { Text("Custom User-Agent (optional)") },
                    placeholder = { Text("Leave blank for gallery-dl default") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                val parsedRetries = retriesDraft.toIntOrNull()?.coerceIn(0, 20) ?: settings.retries
                val networkSettingsDirty = rateLimitDraft.trim() != settings.rateLimit ||
                    parsedRetries != settings.retries ||
                    userAgentDraft.trim() != settings.userAgent
                FilledTonalButton(
                    onClick = {
                        viewModel.updateSettings { s ->
                            s.copy(
                                rateLimit = rateLimitDraft.trim(),
                                retries = parsedRetries,
                                userAgent = userAgentDraft.trim(),
                            )
                        }
                        retriesDraft = parsedRetries.toString()
                        viewModel.showMessage("Saved network settings")
                    },
                    enabled = networkSettingsDirty,
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save Network Settings")
                }

                HorizontalDivider()

                Text(
                    text = "Background Downloads & Device",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (isBatteryUnrestricted) {
                        "Battery optimization: Unrestricted (recommended for large galleries)"
                    } else {
                        "Battery optimization: Restricted. On Samsung One UI, Xiaomi, or OnePlus, setting GalleryDL to Unrestricted prevents long downloads from pausing when the screen locks."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        }
                    },
                ) {
                    Text("Open Battery Optimization Settings")
                }

                HorizontalDivider()

                Text(
                    text = "Embedded Engine & Device",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "gallery-dl ${engineInfo.galleryDlVersion} · Python ${engineInfo.pythonVersion} · ${engineInfo.extractorCount} site extractors",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showAddCredentialDialog) {
        AddCredentialDialog(
            onDismiss = { showAddCredentialDialog = false },
            onSave = { site, user, pass ->
                viewModel.saveCredential(site, user, pass)
                showAddCredentialDialog = false
            },
        )
    }

    if (showPasteCookiesDialog) {
        PasteCookiesDialog(
            onDismiss = { showPasteCookiesDialog = false },
            onSave = { name, raw ->
                viewModel.importPastedCookies(name, raw)
                showPasteCookiesDialog = false
            },
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCredentialDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var site by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val suggestions = listOf("pixiv", "danbooru", "deviantart", "kemono", "reddit", "instagram")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Site Login") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    suggestions.forEach { preset ->
                        AssistChip(
                            onClick = { site = preset },
                            label = { Text(preset) },
                        )
                    }
                }
                OutlinedTextField(
                    value = site,
                    onValueChange = { site = it },
                    label = { Text("Site extractor name") },
                    placeholder = { Text("e.g. danbooru") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username / Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password / API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(site, username, password) },
                enabled = site.isNotBlank() && (username.isNotBlank() || password.isNotBlank()),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun PasteCookiesDialog(
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf("cookies.txt") }
    var rawText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste Netscape cookies.txt") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Profile name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = { Text("cookies.txt content") },
                    placeholder = { Text("# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t...") },
                    minLines = 5,
                    maxLines = 10,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, rawText) },
                enabled = rawText.isNotBlank(),
            ) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
