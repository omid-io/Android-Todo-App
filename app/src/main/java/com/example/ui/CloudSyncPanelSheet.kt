package com.example.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.util.CfExistingSetup
import com.example.util.CloudflareAutoProvisioner
import com.example.util.JalaliCalendar
import com.example.util.SyncShareCodec
import kotlinx.coroutines.launch

private const val DEPLOY_TO_CF_URL =
    "https://deploy.workers.cloudflare.com/?url=https://github.com/omid-io/Android-Todo-App/tree/main/cloudflare-sync"

private const val CF_PREFILLED_TOKEN_URL =
    "https://dash.cloudflare.com/profile/api-tokens" +
        "?permissionGroupKeys=%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C%7B%22key%22%3A%22d1%22%2C%22type%22%3A%22edit%22%7D%2C%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D" +
        "&accountId=*&zoneId=all&name=MyTasks+Cloud+Sync"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudSyncPanelSheet(
    viewModel: TodoViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDarkTheme by viewModel.isDarkTheme.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()
    val serverUrl by viewModel.cloudServerUrl.collectAsState()
    val apiToken by viewModel.cloudApiToken.collectAsState()
    val webPin by viewModel.cloudWebPin.collectAsState()
    val webPinDirty by viewModel.cloudWebPinDirty.collectAsState()
    val isSyncing by viewModel.isSyncingCloud.collectAsState()
    val lastSyncAt by viewModel.lastCloudSyncAt.collectAsState()
    val isAutoSync by viewModel.isCloudAutoSyncEnabled.collectAsState()
    val serverInfo by viewModel.cloudServerInfo.collectAsState()
    val lastError by viewModel.cloudLastError.collectAsState()
    val pendingIncoming by viewModel.pendingIncomingSyncPayload.collectAsState()
    val pendingOAuth by viewModel.pendingCfOAuthCode.collectAsState()

    val isConfigured = serverUrl.isNotBlank() && apiToken.isNotBlank()
    val categories by viewModel.categories.collectAsState()
    val allTasks by viewModel.tasks.collectAsState()
    val allSubtasks by viewModel.subtasks.collectAsState()

    var setupTab by remember { mutableIntStateOf(0) } // 0 = Join with code, 1 = Setup on phone
    var showManualFields by remember { mutableStateOf(false) }
    var shareCodeInput by remember { mutableStateOf("") }
    var manualUrlInput by remember(serverUrl) { mutableStateOf(serverUrl) }
    var manualTokenInput by remember(apiToken) { mutableStateOf(apiToken) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showDisconnectDialog by remember { mutableStateOf(false) }
    var showEditConfig by remember { mutableStateOf(false) }
    var isEditingWebPin by remember { mutableStateOf(false) }
    var webPinInput by remember { mutableStateOf("") }

    // Auto-provisioner state
    var cfTokenInput by remember { mutableStateOf("") }
    var activeCfToken by remember { mutableStateOf("") }
    var isProvisioning by remember { mutableStateOf(false) }
    var provisionError by remember { mutableStateOf<String?>(null) }
    var existingSetupDialog by remember { mutableStateOf<CfExistingSetup?>(null) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val effectiveLang = if (appLanguage == "system") {
        java.util.Locale.getDefault().language
    } else {
        appLanguage
    }
    val textPrimary = if (isDarkTheme) Color.White else Color(0xFF0F172A)
    val textMuted = if (isDarkTheme) Color.White.copy(alpha = 0.6f) else Color.Black.copy(alpha = 0.55f)
    val statusGreen = Color(0xFF10B981)
    val statusRed = Color(0xFFEF4444)
    val statusAmber = Color(0xFFF59E0B)

    // Load live server info when opening connected panel
    LaunchedEffect(isConfigured) {
        if (isConfigured) {
            viewModel.refreshCloudServerInfo()
        }
    }

    // Consume incoming mytasks://sync?d=... deep link (sync is already triggered by MainActivity)
    LaunchedEffect(pendingIncoming) {
        pendingIncoming?.let { payload ->
            manualUrlInput = payload.serverUrl
            manualTokenInput = payload.apiToken
            shareCodeInput = SyncShareCodec.encode(payload.serverUrl, payload.apiToken)
            showEditConfig = false
            setupTab = 0
            viewModel.setIncomingSyncPayload(null)
        }
    }

    // Consume incoming mytasks://cf-oauth callback when OAuth client is configured
    LaunchedEffect(pendingOAuth) {
        val oauthPair = pendingOAuth ?: return@LaunchedEffect
        val clientId = BuildConfig.CLOUDFLARE_OAUTH_CLIENT_ID
        viewModel.setPendingCfOAuthCode(null, null)
        if (clientId.isBlank()) return@LaunchedEffect

        isProvisioning = true
        provisionError = null
        val tokenRes = CloudflareAutoProvisioner.exchangeOAuthCode(
            context = context,
            clientId = clientId,
            code = oauthPair.first,
            returnedState = oauthPair.second
        )
        if (tokenRes.isFailure) {
            isProvisioning = false
            provisionError = tokenRes.exceptionOrNull()?.message
            return@LaunchedEffect
        }
        val cfToken = tokenRes.getOrThrow()
        activeCfToken = cfToken
        val discoverRes = CloudflareAutoProvisioner.discoverExistingSetup(cfToken)
        if (discoverRes.isFailure) {
            isProvisioning = false
            provisionError = discoverRes.exceptionOrNull()?.message
            return@LaunchedEffect
        }
        val found = discoverRes.getOrThrow()
        if (found.workerExists || found.databaseId != null) {
            isProvisioning = false
            existingSetupDialog = found
        } else {
            val provRes = CloudflareAutoProvisioner.provisionOrUpdate(context, cfToken, found)
            isProvisioning = false
            if (provRes.isSuccess) {
                val info = provRes.getOrThrow()
                viewModel.applyProvisionedCloudSync(info.serverUrl, info.apiToken)
                showEditConfig = false
            } else {
                provisionError = provRes.exceptionOrNull()?.message
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = if (isDarkTheme) Color(0xFF0F172A) else Color(0xFFF8FAFC)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cloud_panel_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = textPrimary
                    )
                    Text(
                        text = stringResource(R.string.cloud_sync_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = textMuted
                    )
                }
                val dotColor = when {
                    isSyncing -> statusAmber
                    isConfigured && lastError == null -> statusGreen
                    isConfigured && lastError != null -> statusRed
                    else -> Color.Gray
                }
                val badgeText = when {
                    isSyncing -> stringResource(R.string.cloud_status_syncing)
                    isConfigured && lastError == null -> stringResource(R.string.cloud_status_connected)
                    isConfigured && lastError != null -> stringResource(R.string.cloud_status_error)
                    else -> stringResource(R.string.cloud_status_disconnected)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(dotColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = badgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = dotColor
                    )
                }
            }

            if (isConfigured && !showEditConfig) {
                // === CONNECTED DASHBOARD ===
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassCard(shape = RoundedCornerShape(18.dp), isDarkTheme = isDarkTheme)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.cloud_sync_url_label),
                                    fontSize = 11.sp,
                                    color = textMuted
                                )
                                Text(
                                    text = serverUrl,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = {
                                copyToClipboard(context, "Server URL", serverUrl)
                                Toast.makeText(context, context.getString(R.string.cloud_copied), Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.06f)
                        )

                        // Last sync timestamp
                        val lastSyncLabel = if (lastSyncAt > 0L) {
                            if (effectiveLang == "fa") {
                                JalaliCalendar.formatShamsiDateShort(lastSyncAt)
                            } else {
                                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                                    .format(java.util.Date(lastSyncAt))
                            }
                        } else {
                            stringResource(R.string.cloud_never_synced)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(stringResource(R.string.cloud_last_sync_label), fontSize = 12.sp, color = textMuted)
                            Text(lastSyncLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = textPrimary)
                        }

                        // Stats row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatChip(
                                label = stringResource(R.string.cloud_stat_categories),
                                value = "${categories.size}" + (serverInfo?.let { " / ${it.categoriesCount}" } ?: ""),
                                isDarkTheme = isDarkTheme,
                                modifier = Modifier.weight(1f)
                            )
                            StatChip(
                                label = stringResource(R.string.cloud_stat_tasks),
                                value = "${allTasks.size}" + (serverInfo?.let { " / ${it.tasksCount}" } ?: ""),
                                isDarkTheme = isDarkTheme,
                                modifier = Modifier.weight(1f)
                            )
                            StatChip(
                                label = stringResource(R.string.cloud_stat_subtasks),
                                value = "${allSubtasks.size}" + (serverInfo?.let { " / ${it.subtasksCount}" } ?: ""),
                                isDarkTheme = isDarkTheme,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (!lastError.isNullOrBlank()) {
                            Text(
                                text = lastError!!,
                                fontSize = 11.sp,
                                color = statusRed
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.syncWithCloud(serverUrl, apiToken) },
                                enabled = !isSyncing,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.cloud_sync_now),
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    val langParam = if (effectiveLang == "fa") "fa" else "en"
                                    val webUrl = "$serverUrl/?lang=$langParam#token=${Uri.encode(apiToken)}"
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)))
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.cloud_open_web_ui),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Controls Card (Auto sync + Family Share + Telegram status)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassCard(shape = RoundedCornerShape(18.dp), isDarkTheme = isDarkTheme)
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        SettingsRow(
                            icon = Icons.Rounded.Schedule,
                            title = stringResource(R.string.cloud_auto_sync_toggle),
                            isDarkTheme = isDarkTheme,
                            action = {
                                Switch(
                                    checked = isAutoSync,
                                    onCheckedChange = { viewModel.setCloudAutoSyncEnabled(it) },
                                    modifier = Modifier.scale(0.85f)
                                )
                            }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
                        )
                        SettingsRow(
                            icon = Icons.Rounded.QrCode2,
                            title = stringResource(R.string.cloud_share_family_title),
                            subtitle = stringResource(R.string.cloud_share_family_desc),
                            isDarkTheme = isDarkTheme,
                            onClick = { showQrDialog = true }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
                        )
                        SettingsRow(
                            icon = Icons.Rounded.Link,
                            title = stringResource(R.string.cloud_copy_web_link_title),
                            subtitle = stringResource(R.string.cloud_copy_web_link_desc),
                            isDarkTheme = isDarkTheme,
                            onClick = {
                                val langParam = if (effectiveLang == "fa") "fa" else "en"
                                val webUrl = "$serverUrl/?lang=$langParam#token=${Uri.encode(apiToken)}"
                                copyToClipboard(context, "MyTasks Web Link", webUrl)
                                Toast.makeText(context, context.getString(R.string.cloud_web_link_copied), Toast.LENGTH_SHORT).show()
                            }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
                        )
                        // Inline Web Login PIN (no modal: PIN + Copy + Dice + Edit right here)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Pin,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.cloud_web_pin_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = when {
                                            webPin.isBlank() -> stringResource(R.string.cloud_web_pin_pending_gen)
                                            webPinDirty -> "$webPin · ${stringResource(R.string.cloud_web_pin_sync_needed)}"
                                            else -> webPin
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (webPin.isNotBlank()) FontWeight.Bold else FontWeight.Normal,
                                        color = if (webPin.isNotBlank()) MaterialTheme.colorScheme.primary else textMuted,
                                        letterSpacing = if (webPin.isNotBlank()) 1.5.sp else 0.sp,
                                        maxLines = 1
                                    )
                                }
                                if (!isEditingWebPin) {
                                    if (webPin.isNotBlank()) {
                                        IconButton(
                                            onClick = {
                                                copyToClipboard(context, "MyTasks Web PIN", webPin)
                                                Toast.makeText(context, context.getString(R.string.cloud_web_pin_copied), Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.ContentCopy,
                                                contentDescription = stringResource(R.string.cloud_copy_code),
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            val rnd = com.example.util.CloudSyncManager.generateWebPin()
                                            viewModel.setCloudWebPin(rnd)
                                        },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Casino,
                                            contentDescription = stringResource(R.string.cloud_web_pin_random),
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            webPinInput = webPin.ifBlank { com.example.util.CloudSyncManager.generateWebPin() }
                                            isEditingWebPin = true
                                        },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Edit,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = textMuted
                                        )
                                    }
                                }
                            }
                            if (isEditingWebPin) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = webPinInput,
                                        onValueChange = { webPinInput = it.take(32) },
                                        label = { Text(stringResource(R.string.cloud_web_pin_input_label), fontSize = 11.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = {
                                            webPinInput = com.example.util.CloudSyncManager.generateWebPin()
                                        }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Casino,
                                            contentDescription = stringResource(R.string.cloud_web_pin_random),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        enabled = webPinInput.trim().length >= 4,
                                        onClick = {
                                            viewModel.setCloudWebPin(webPinInput.trim())
                                            isEditingWebPin = false
                                        }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = stringResource(R.string.cloud_web_pin_save_sync),
                                            tint = if (webPinInput.trim().length >= 4) statusGreen else textMuted
                                        )
                                    }
                                    IconButton(onClick = { isEditingWebPin = false }) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.cancel),
                                            tint = textMuted
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
                        )
                        SettingsRow(
                            icon = Icons.Rounded.Send,
                            title = stringResource(R.string.cloud_telegram_status_title),
                            subtitle = if (serverInfo?.telegramEnabled == true) {
                                stringResource(R.string.cloud_telegram_enabled)
                            } else {
                                stringResource(R.string.cloud_telegram_optional)
                            },
                            isDarkTheme = isDarkTheme
                        )
                    }
                }

                // Change server / Disconnect
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            manualUrlInput = serverUrl
                            manualTokenInput = apiToken
                            showEditConfig = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.cloud_change_server))
                    }
                    OutlinedButton(
                        onClick = { showDisconnectDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = statusRed),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.cloud_disconnect))
                    }
                }
            } else {
                // === SETUP / JOIN MODE ===
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = setupTab == 0,
                        onClick = { setupTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                    ) {
                        Text(stringResource(R.string.cloud_tab_join), fontSize = 12.sp, maxLines = 1)
                    }
                    SegmentedButton(
                        selected = setupTab == 1,
                        onClick = { setupTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                    ) {
                        Text(stringResource(R.string.cloud_tab_setup), fontSize = 12.sp, maxLines = 1)
                    }
                }

                if (setupTab == 0) {
                    // Join with single share code
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassCard(shape = RoundedCornerShape(18.dp), isDarkTheme = isDarkTheme)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_join_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = textMuted
                            )
                            OutlinedTextField(
                                value = shareCodeInput,
                                onValueChange = { shareCodeInput = it },
                                label = { Text(stringResource(R.string.cloud_share_code_label), fontSize = 11.sp) },
                                placeholder = { Text("mytasks://sync?d=...", fontSize = 11.sp) },
                                maxLines = 3,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )

                            TextButton(
                                onClick = { showManualFields = !showManualFields },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.cloud_manual_toggle),
                                    fontSize = 12.sp
                                )
                            }

                            if (showManualFields) {
                                OutlinedTextField(
                                    value = manualUrlInput,
                                    onValueChange = { manualUrlInput = it },
                                    label = { Text(stringResource(R.string.cloud_sync_url_label), fontSize = 11.sp) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = manualTokenInput,
                                    onValueChange = { manualTokenInput = it },
                                    label = { Text(stringResource(R.string.cloud_sync_token_label), fontSize = 11.sp) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Button(
                                onClick = {
                                    val targetUrl: String
                                    val targetToken: String
                                    if (showManualFields) {
                                        targetUrl = manualUrlInput
                                        targetToken = manualTokenInput
                                    } else {
                                        val parsed = SyncShareCodec.decode(shareCodeInput)
                                        if (parsed == null) {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.cloud_invalid_share_code),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            return@Button
                                        }
                                        targetUrl = parsed.serverUrl
                                        targetToken = parsed.apiToken
                                    }
                                    if (targetUrl.isBlank() || targetToken.isBlank()) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.cloud_invalid_share_code),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        viewModel.syncWithCloud(targetUrl, targetToken) { ok ->
                                            if (ok) showEditConfig = false
                                        }
                                    }
                                },
                                enabled = !isSyncing,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                } else {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.cloud_test_and_connect), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                } else {
                    // Self-host setup directly on Android (Zero GitHub, dead-simple 2-step flow)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Optional OAuth PKCE button when CLIENT_ID is registered
                        if (BuildConfig.CLOUDFLARE_OAUTH_CLIENT_ID.isNotBlank()) {
                            Button(
                                onClick = {
                                    val authUrl = CloudflareAutoProvisioner.buildOAuthAuthorizationUrl(
                                        context,
                                        BuildConfig.CLOUDFLARE_OAUTH_CLIENT_ID
                                    )
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
                                },
                                enabled = !isProvisioning,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cloud_oauth_connect), fontWeight = FontWeight.Bold)
                            }
                        }

                        // Step 1: Pre-filled API Token URL (No GitHub, no manual permissions)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassCard(shape = RoundedCornerShape(18.dp), isDarkTheme = isDarkTheme)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "1",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.cloud_deploy_btn_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.cloud_deploy_btn_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = textMuted
                                )
                                OutlinedButton(
                                    onClick = {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CF_PREFILLED_TOKEN_URL)))
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.cloud_deploy_button), fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Step 2: 1-tap Paste + automatic provision & connect
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassCard(shape = RoundedCornerShape(18.dp), isDarkTheme = isDarkTheme)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "2",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.cloud_auto_token_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.cloud_auto_token_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = textMuted
                                )
                                OutlinedTextField(
                                    value = cfTokenInput,
                                    onValueChange = { cfTokenInput = it },
                                    label = { Text(stringResource(R.string.cloud_cf_token_label), fontSize = 11.sp) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    trailingIcon = {
                                        IconButton(onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val pasted = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                            if (pasted.isNotBlank()) {
                                                cfTokenInput = pasted
                                            } else {
                                                Toast.makeText(
                                                    context,
                                                    context.getString(R.string.cloud_clipboard_empty),
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }) {
                                            Icon(
                                                Icons.Rounded.ContentPaste,
                                                contentDescription = stringResource(R.string.cloud_paste_btn),
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (!provisionError.isNullOrBlank()) {
                                    Text(provisionError!!, fontSize = 11.sp, color = statusRed)
                                }
                                Button(
                                    onClick = {
                                        val tok = cfTokenInput.trim()
                                        if (tok.isBlank()) return@Button
                                        isProvisioning = true
                                        provisionError = null
                                        activeCfToken = tok
                                        scope.launch {
                                            val discoverRes = CloudflareAutoProvisioner.discoverExistingSetup(tok)
                                            if (discoverRes.isFailure) {
                                                isProvisioning = false
                                                provisionError = discoverRes.exceptionOrNull()?.message
                                                return@launch
                                            }
                                            val found = discoverRes.getOrThrow()
                                            if (found.workerExists || found.databaseId != null) {
                                                isProvisioning = false
                                                existingSetupDialog = found
                                            } else {
                                                val provRes = CloudflareAutoProvisioner.provisionOrUpdate(context, tok, found)
                                                isProvisioning = false
                                                if (provRes.isSuccess) {
                                                    val info = provRes.getOrThrow()
                                                    viewModel.applyProvisionedCloudSync(info.serverUrl, info.apiToken)
                                                    showEditConfig = false
                                                } else {
                                                    provisionError = provRes.exceptionOrNull()?.message
                                                }
                                            }
                                        }
                                    },
                                    enabled = !isProvisioning && cfTokenInput.isNotBlank(),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (isProvisioning) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = Color.White
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.cloud_auto_setting_up), fontWeight = FontWeight.Bold)
                                    } else {
                                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.cloud_auto_setup_btn), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        // Subtle advanced fallback for users who specifically want Git-based deploy
                        TextButton(
                            onClick = {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DEPLOY_TO_CF_URL)))
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_advanced_github_deploy),
                                fontSize = 11.sp,
                                color = textMuted
                            )
                        }
                    }
                }

                if (isConfigured && showEditConfig) {
                    TextButton(
                        onClick = { showEditConfig = false },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
    }

    // Existing Cloudflare setup detected dialog
    existingSetupDialog?.let { existing ->
        AlertDialog(
            onDismissRequest = { existingSetupDialog = null },
            title = { Text(stringResource(R.string.cloud_existing_title), fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    stringResource(
                        R.string.cloud_existing_desc,
                        existing.workerUrl ?: CloudflareAutoProvisioner.DEFAULT_WORKER_NAME
                    )
                )
            },
            confirmButton = {
                Button(onClick = {
                    existingSetupDialog = null
                    isProvisioning = true
                    provisionError = null
                    scope.launch {
                        val provRes = CloudflareAutoProvisioner.provisionOrUpdate(context, activeCfToken, existing)
                        isProvisioning = false
                        if (provRes.isSuccess) {
                            val info = provRes.getOrThrow()
                            viewModel.applyProvisionedCloudSync(info.serverUrl, info.apiToken)
                            showEditConfig = false
                        } else {
                            provisionError = provRes.exceptionOrNull()?.message
                        }
                    }
                }) {
                    Text(stringResource(R.string.cloud_existing_reset_token))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    existingSetupDialog = null
                    setupTab = 0
                    showManualFields = true
                    manualUrlInput = existing.workerUrl ?: ""
                }) {
                    Text(stringResource(R.string.cloud_existing_have_code))
                }
            }
        )
    }

    // Family Share Code & QR Dialog
    if (showQrDialog && isConfigured) {
        val shareCode = remember(serverUrl, apiToken) {
            SyncShareCodec.encode(serverUrl, apiToken)
        }
        val qrBitmap = remember(shareCode) {
            SyncShareCodec.generateQrBitmap(shareCode, 512)
        }
        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            title = { Text(stringResource(R.string.cloud_share_family_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .size(200.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .border(1.dp, Color.LightGray.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "QR Code",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.cloud_share_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = textMuted
                    )
                    OutlinedTextField(
                        value = shareCode,
                        onValueChange = {},
                        readOnly = true,
                        maxLines = 2,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, "MyTasks Sync Code", shareCode)
                                Toast.makeText(context, context.getString(R.string.cloud_copied), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.cloud_copy_code))
                        }
                        Button(
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, shareCode)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, null))
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.cloud_share_btn))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showQrDialog = false }) {
                    Text(stringResource(R.string.cloud_close))
                }
            }
        )
    }

    // Disconnect confirmation dialog
    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            title = { Text(stringResource(R.string.cloud_disconnect), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.cloud_disconnect_confirm)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = statusRed),
                    onClick = {
                        showDisconnectDialog = false
                        viewModel.disconnectCloudSync()
                    }
                ) {
                    Text(stringResource(R.string.cloud_disconnect))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun StatChip(
    label: String,
    value: String,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (isDarkTheme) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
        )
        Text(
            text = label,
            fontSize = 10.sp,
            color = if (isDarkTheme) Color.White.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.55f),
            maxLines = 1
        )
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
