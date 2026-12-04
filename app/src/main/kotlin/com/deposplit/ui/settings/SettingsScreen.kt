package com.deposplit.ui.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.deposplit.DeposplitApp
import com.deposplit.R
import com.deposplit.background.RequestNotifier
import com.deposplit.value_objects.SecretLimits

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onNavigateBack: () -> Unit, onNavigateToPaywall: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as DeposplitApp
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { SettingsViewModel(app.relaySettings, app.catalogManagement, app.shareManagement, app.contactManagement, app.purchases) }
        }
    )
    var showRegenerateConfirmation by remember { mutableStateOf(false) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Re-read on resume, because the way to change it is to leave for system settings and
    // come back — a line that still said "turned off" afterwards would be the screen calling
    // the user's own action a no-op.
    var notificationsEnabled by remember { mutableStateOf(RequestNotifier.canNotify(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsEnabled = RequestNotifier.canNotify(context)
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) writeCatalogExport(context, uri, viewModel.exportCatalogBytes())
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readCatalogImport(context, uri)?.let { viewModel.importCatalogBytes(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_relay_description))
            Spacer(Modifier.height(12.dp))
            if (uiState.isPremium) {
                OutlinedTextField(
                    value = uiState.relayBaseUrl,
                    onValueChange = viewModel::onRelayBaseUrlChange,
                    label = { Text(stringResource(R.string.settings_relay_label)) },
                    isError = uiState.relayBaseUrlError != null,
                    supportingText = uiState.relayBaseUrlError?.let { resId -> { Text(stringResource(resId)) } },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Uri,
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Row {
                    Button(onClick = { if (viewModel.save()) onNavigateBack() }) {
                        Text(stringResource(R.string.action_save))
                    }
                    Spacer(Modifier.height(0.dp))
                    OutlinedButton(onClick = viewModel::resetToDefault, modifier = Modifier.padding(start = 8.dp)) {
                        Text(stringResource(R.string.settings_relay_reset))
                    }
                }
            } else {
                // Read-only rather than hidden: which relay this device uses is worth knowing even
                // when changing it is not on offer.
                Text(uiState.relayBaseUrl, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.settings_relay_premium_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.paywall_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            if (uiState.isPremium) {
                Text(stringResource(R.string.paywall_active))
            } else {
                Text(stringResource(R.string.settings_premium_inactive, SecretLimits.FREE_TIER_MAX_ACTIVE_SECRETS))
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onNavigateToPaywall) {
                    Text(stringResource(R.string.settings_premium_button))
                }
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.settings_catalog_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_catalog_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row {
                OutlinedButton(onClick = { exportLauncher.launch("deposplit-catalog.json") }) {
                    Text(stringResource(R.string.settings_catalog_export))
                }
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json")) }, modifier = Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.settings_catalog_import))
                }
            }
            if (uiState.catalogMessage != null) {
                Spacer(Modifier.height(8.dp))
                val text = uiState.catalogMessageArg?.let { stringResource(uiState.catalogMessage!!, it) } ?: stringResource(uiState.catalogMessage!!)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            // Nothing to toggle here: the platform owns this switch, and since Android 16 it
            // offers it per app. What the app owes the user is the consequence, because the
            // redundancy lost by excluding Deposplit is other people's, not theirs.
            Text(stringResource(R.string.settings_backup_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_backup_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.settings_backup_exclusion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            // No switch of our own, for the same reason the backup section has none: the platform
            // owns this one. What is owed here is the consequence of turning it off, and a way
            // back for somebody who dismissed the prompt and has no other route to it.
            Text(stringResource(R.string.settings_notifications_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_notifications_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(
                    if (notificationsEnabled) R.string.settings_notifications_enabled
                    else R.string.settings_notifications_disabled
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!notificationsEnabled) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { context.startActivity(appNotificationSettings(context)) }) {
                    Text(stringResource(R.string.settings_notifications_open))
                }
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.settings_identity_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_regenerate_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { showRegenerateConfirmation = true },
                enabled = !uiState.isRegeneratingIdentity,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                if (uiState.isRegeneratingIdentity) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.settings_regenerate_button))
                }
            }
            uiState.regenerateResult?.let { result ->
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.settings_regenerate_result, result.notifiedContacts, result.totalContacts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!result.drainSucceeded) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.settings_regenerate_drain_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            uiState.regenerateError?.let { errorRes ->
                Spacer(Modifier.height(8.dp))
                Text(stringResource(errorRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            // Each label is the title of the page it opens, in either language, so the app and
            // the site name it alike. The browser asks for the phone's language.
            Text(stringResource(R.string.settings_about_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            val uriHandler = LocalUriHandler.current
            for ((label, url) in listOf(
                R.string.settings_about_support to Website.SUPPORT,
                R.string.settings_about_privacy_policy to Website.PRIVACY_POLICY,
                R.string.settings_about_terms_of_service to Website.TERMS_OF_SERVICE,
                R.string.settings_about_imprint to Website.IMPRINT,
            )) {
                // openUri throws when nothing can show a web page, and a tap in Settings must not
                // be what crashes the app.
                TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                    Text(stringResource(label))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showRegenerateConfirmation) {
        AlertDialog(
            onDismissRequest = { showRegenerateConfirmation = false },
            title = { Text(stringResource(R.string.settings_regenerate_confirm_title)) },
            text = { Text(stringResource(R.string.settings_regenerate_confirm_body, uiState.contactCount)) },
            confirmButton = {
                TextButton(onClick = {
                    showRegenerateConfirmation = false
                    viewModel.regenerateIdentity()
                }) {
                    Text(stringResource(R.string.settings_regenerate_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRegenerateConfirmation = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun writeCatalogExport(context: Context, uri: android.net.Uri, bytes: ByteArray) {
    runCatching {
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
    }
}

private fun readCatalogImport(context: Context, uri: android.net.Uri): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

// Lands on this app's own notification page rather than the whole system list, so somebody who
// dismissed the prompt is one tap from the switch instead of hunting for it.
private fun appNotificationSettings(context: Context): Intent =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
