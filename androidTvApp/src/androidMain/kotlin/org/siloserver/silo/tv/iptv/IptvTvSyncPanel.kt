package org.siloserver.silo.tv.iptv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.iptv.sync.IptvLanSyncServer
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.tv.ui.screens.auth.QrCodePanel

internal enum class TvLanSyncMode {
    RECEIVE_FROM_PHONE,
    BACKUP_TO_PHONE,
}

/**
 * 10-foot Android TV Wi-Fi Sync & Encrypted Backup card (modeled on `silo-apple` Phone Link).
 *
 * - [TvLanSyncMode.RECEIVE_FROM_PHONE]: displays a QR code + 6-digit PIN so the user can
 *   either tap "Send to TV" in the Silo Phone app OR scan the QR code with their phone camera
 *   to type Xtream/M3U logins or upload an encrypted `.silo-iptv` backup file.
 * - [TvLanSyncMode.BACKUP_TO_PHONE]: encrypts the active Silo account's IPTV providers with
 *   AES-256-GCM using the displayed 6-digit PIN and serves a one-time LAN download QR code.
 */
@Composable
internal fun IptvTvLanSyncCard(
    mode: TvLanSyncMode,
    siloAccountLabel: String,
    viewModel: IptvGuideViewModel,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val closeFocusRequester = remember { FocusRequester() }

    var syncUrl by remember { mutableStateOf<String?>(null) }
    var pairingPin by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Starting local Wi-Fi link…") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var completed by remember { mutableStateOf(false) }

    BackHandler(onBack = onDone)

    LaunchedEffect(Unit) {
        repeat(4) {
            withFrameNanos { }
            if (runCatching { closeFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    var activeServer by remember { mutableStateOf<IptvLanSyncServer?>(null) }

    LaunchedEffect(mode) {
        val repo = viewModel.repository
        val server = if (mode == TvLanSyncMode.RECEIVE_FROM_PHONE) {
            IptvLanSyncServer(
                mode = IptvLanSyncServer.Mode.Receive,
                onEncryptedBackupReceived = { envelope, passphrase ->
                    withContext(Dispatchers.Main) {
                        errorText = null
                        statusText = "Decrypting & syncing channels…"
                    }
                    val res = repo.importEncryptedBackup(envelope, passphrase, syncAfterImport = true)
                    withContext(Dispatchers.Main) {
                        if (res.isSuccess) {
                            val count = res.getOrDefault(0)
                            completed = true
                            statusText = "Synced $count provider${if (count == 1) "" else "s"} to this Silo account!"
                            viewModel.showBanner(statusText)
                        } else {
                            errorText = res.exceptionOrNull()?.message ?: "Could not import backup"
                            statusText = "Waiting for phone on Wi-Fi…"
                        }
                    }
                    res
                },
                onQuickAccountReceived = { req ->
                    withContext(Dispatchers.Main) {
                        errorText = null
                        statusText = "Connecting to ${req.name.ifBlank { req.serverUrl }}…"
                    }
                    val res = if (req.type == "M3U") {
                        repo.addM3uAccount(req.name, req.serverUrl, req.epgUrl.takeIf { it.isNotBlank() })
                            .map { it.name }
                    } else {
                        repo.addXtreamAccount(
                            name = req.name,
                            serverUrl = req.serverUrl,
                            username = req.username,
                            password = req.password,
                            customEpgUrl = req.epgUrl.takeIf { it.isNotBlank() },
                        ).map { it.name }
                    }
                    withContext(Dispatchers.Main) {
                        if (res.isSuccess) {
                            completed = true
                            statusText = "Added ${res.getOrDefault("provider")} to this Silo account!"
                            viewModel.showBanner(statusText)
                        } else {
                            errorText = res.exceptionOrNull()?.message ?: "Could not connect to provider"
                            statusText = "Waiting for phone on Wi-Fi…"
                        }
                    }
                    res
                },
            )
        } else {
            // Prepare temporary server first so we can encrypt the backup with its 6-digit PIN
            val dummy = IptvLanSyncServer(mode = IptvLanSyncServer.Mode.Receive)
            val exportPin = dummy.pin
            val encryptedRes = repo.exportEncryptedBackup(exportPin)
            if (encryptedRes.isFailure) {
                errorText = encryptedRes.exceptionOrNull()?.message ?: "Could not create encrypted backup."
                return@LaunchedEffect
            }
            val safeName = "silo-iptv-backup.silo-iptv"
            IptvLanSyncServer(
                mode = IptvLanSyncServer.Mode.SendBackup(
                    encryptedEnvelopeJson = encryptedRes.getOrThrow(),
                    fileName = safeName,
                ),
                onBackupDownloaded = {
                    scope.launch(Dispatchers.Main) {
                        completed = true
                        statusText = "Encrypted backup downloaded to your phone! Keep PIN $exportPin to restore it."
                    }
                },
            ).also {
                // Keep the displayed PIN matching the exact encryption passphrase used
                pairingPin = exportPin
            }
        }

        val started = withContext(Dispatchers.IO) { server.start() }
        if (started.isSuccess) {
            activeServer = server
            syncUrl = started.getOrThrow()
            if (mode == TvLanSyncMode.RECEIVE_FROM_PHONE) {
                pairingPin = server.pin
                statusText = "Scan the QR code on your phone, or use Live TV Settings → Send to TV in the Silo Phone app."
            } else {
                statusText = "Scan the QR code on your phone to download your AES-256 encrypted backup. Save the PIN below to restore it."
            }
        } else {
            errorText = started.exceptionOrNull()?.message ?: "Could not start local Wi-Fi link."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeServer?.stop()
            activeServer = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(18.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Wifi, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Text(
                text = if (mode == TvLanSyncMode.RECEIVE_FROM_PHONE) {
                    "Receive IPTV Credentials from Phone (Wi-Fi)"
                } else {
                    "Export Encrypted Backup to Phone (Wi-Fi)"
                },
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (siloAccountLabel.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = "Silo account: $siloAccountLabel",
                color = IptvDesignTokens.TextTertiary,
                fontSize = 10.sp,
            )
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val url = syncUrl
            if (url != null) {
                QrCodePanel(content = url, size = 168.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(168.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Preparing…", color = IptvDesignTokens.TextTertiary, fontSize = 11.sp)
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pairingPin.isNotEmpty()) {
                    Text(
                        text = if (mode == TvLanSyncMode.RECEIVE_FROM_PHONE) "PAIRING PIN" else "BACKUP DECRYPTION PIN",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                    )
                    Text(
                        text = pairingPin.chunked(3).joinToString(" "),
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 3.sp,
                    )
                }
                if (url != null) {
                    Text(
                        text = "LAN ADDRESS",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                    )
                    Text(
                        text = url,
                        color = IptvDesignTokens.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (completed) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = IptvDesignTokens.ActiveBadgeGreen, modifier = Modifier.size(15.dp))
                    } else if (errorText != null) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = IptvDesignTokens.DestructiveRed, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        text = errorText ?: statusText,
                        color = when {
                            errorText != null -> IptvDesignTokens.DestructiveRed
                            completed -> IptvDesignTokens.ActiveBadgeGreen
                            else -> IptvDesignTokens.TextSecondary
                        },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
                IptvTvPillButton(
                    label = if (completed) "Done" else "Close",
                    emphasized = true,
                    focusRequester = closeFocusRequester,
                    onClick = onDone,
                )
            }
        }
    }
}
