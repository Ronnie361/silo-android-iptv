package org.siloserver.silo.android.iptv

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.iptv.sync.IptvLanSyncClient
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel

/**
 * Dialog on Phone to push the active Silo account's IPTV providers (AES-256-GCM encrypted
 * with the TV's 6-digit PIN) directly to an Android TV on the same Wi-Fi network.
 */
@Composable
internal fun PhoneSendToTvDialog(
    viewModel: IptvGuideViewModel,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tvUrl by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Send Live TV to Android TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "On your Android TV, open Live TV Settings → Accounts → Receive from Phone, then enter the LAN address and 6-digit PIN shown on TV.",
                    fontSize = 13.sp,
                )
                OutlinedTextField(
                    value = tvUrl,
                    onValueChange = { tvUrl = it },
                    label = { Text("TV LAN Address") },
                    placeholder = { Text("http://192.168.1.50:48291/...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { raw -> if (raw.length <= 6 && raw.all(Char::isDigit)) pin = raw },
                    label = { Text("6-Digit TV PIN") },
                    placeholder = { Text("123456") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!error.isNullOrBlank()) {
                    Text(error!!, color = IptvDesignTokens.DestructiveRed, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && tvUrl.isNotBlank() && pin.length == 6,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val plainJson = viewModel.repository.exportBackupJson(includePasswords = true)
                        val res = IptvLanSyncClient.pushEncryptedBackupToTv(tvUrl, pin, plainJson)
                        busy = false
                        if (res.isSuccess) {
                            val count = res.getOrDefault(0)
                            viewModel.showBanner("Sent $count provider${if (count == 1) "" else "s"} to Android TV")
                            onDismiss()
                        } else {
                            error = res.exceptionOrNull()?.message ?: "Could not reach TV on Wi-Fi"
                        }
                    }
                },
            ) { Text(if (busy) "Sending…" else "Send Encrypted") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Dialog on Phone to export an AES-256-GCM encrypted `.silo-iptv` backup file via Android SAF.
 */
@Composable
internal fun PhoneExportBackupDialog(
    viewModel: IptvGuideViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        error = null
        scope.launch {
            val encrypted = viewModel.repository.exportEncryptedBackup(passphrase)
            if (encrypted.isFailure) {
                busy = false
                error = encrypted.exceptionOrNull()?.message ?: "Encryption failed"
                return@launch
            }
            val writeRes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(encrypted.getOrThrow().toByteArray(Charsets.UTF_8))
                    } ?: error("Could not open file for writing")
                }
            }
            busy = false
            if (writeRes.isSuccess) {
                viewModel.showBanner("Encrypted Live TV backup saved")
                onDismiss()
            } else {
                error = writeRes.exceptionOrNull()?.message ?: "Failed to save backup"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Export Encrypted Backup") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Saves your IPTV providers, passwords, favourites, and hidden/locked categories into an AES-256-GCM encrypted file (.silo-iptv).",
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase or PIN (min 4 chars)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(error!!, color = IptvDesignTokens.DestructiveRed, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && passphrase.trim().length >= 4,
                onClick = { createDocLauncher.launch("silo-iptv-backup.silo-iptv") },
            ) { Text(if (busy) "Saving…" else "Choose File…") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Dialog on Phone to restore an AES-256-GCM encrypted `.silo-iptv` backup file via Android SAF.
 */
@Composable
internal fun PhoneImportBackupDialog(
    viewModel: IptvGuideViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pickedContent by remember { mutableStateOf<String?>(null) }
    var pickedLabel by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val textRes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Could not read selected file")
                }
            }
            if (textRes.isSuccess) {
                pickedContent = textRes.getOrThrow()
                pickedLabel = uri.lastPathSegment?.substringAfterLast('/') ?: "Backup selected"
                error = null
            } else {
                error = textRes.exceptionOrNull()?.message ?: "Failed to read file"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Import Encrypted Backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Select a .silo-iptv backup file and enter its passphrase or TV PIN to restore providers into your current Silo account.",
                    fontSize = 13.sp,
                )
                TextButton(
                    enabled = !busy,
                    onClick = { openDocLauncher.launch(arrayOf("*/*")) },
                ) {
                    Text(if (pickedLabel != null) "Selected: $pickedLabel (Tap to change)" else "Choose .silo-iptv Backup File…")
                }
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase or TV PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!error.isNullOrBlank()) {
                    Text(error!!, color = IptvDesignTokens.DestructiveRed, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && pickedContent != null && passphrase.trim().isNotEmpty(),
                onClick = {
                    val raw = pickedContent ?: return@TextButton
                    busy = true
                    error = null
                    scope.launch {
                        val res = viewModel.repository.importEncryptedBackup(raw, passphrase, syncAfterImport = true)
                        busy = false
                        if (res.isSuccess) {
                            val count = res.getOrDefault(0)
                            viewModel.showBanner("Restored $count provider${if (count == 1) "" else "s"}")
                            onDismiss()
                        } else {
                            error = res.exceptionOrNull()?.message ?: "Failed to decrypt or import backup"
                        }
                    }
                },
            ) { Text(if (busy) "Restoring…" else "Restore") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
