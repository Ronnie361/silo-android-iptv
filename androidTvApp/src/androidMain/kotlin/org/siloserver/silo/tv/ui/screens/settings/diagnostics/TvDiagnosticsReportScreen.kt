package org.siloserver.silo.tv.ui.screens.settings.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
// IPTV-HOOK: local crash diagnostic download & Wi-Fi QR transfer on TV
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.diagnostics.DiagnosticsBundleBuilder
import org.siloserver.silo.common.diagnostics.DiagnosticsRedactionTokenProvider
import org.siloserver.silo.common.diagnostics.PendingReportStore
import org.siloserver.silo.iptv.DiagnosticsLocalExporter
import org.siloserver.silo.iptv.ExportedDiagnosticReport
import org.siloserver.silo.iptv.sync.IptvLanSyncServer
import org.siloserver.silo.tv.ui.screens.auth.QrCodePanel
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.diagnostics.DiagnosticsAvailabilityUi
import org.siloserver.silo.common.diagnostics.DiagnosticsDestinationKind
import org.siloserver.silo.common.diagnostics.DiagnosticsUploadDecision
import org.siloserver.silo.common.diagnostics.diagnosticsReportStateLabel
import org.siloserver.silo.common.diagnostics.diagnosticsSizeLabel
import org.siloserver.silo.common.diagnostics.diagnosticsUploadNotice
import org.siloserver.silo.common.diagnostics.diagnosticsUploadStatusLabel
import org.siloserver.silo.common.R as CommonR

@Composable
fun TvDiagnosticsReportScreen(
    reportId: String,
    onBack: () -> Unit,
    viewModel: TvDiagnosticsViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val report = state.pending.firstOrNull { it.id == reportId }
    var confirmDelete by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var sentShortId by remember { mutableStateOf<String?>(null) }
    var sentState by remember { mutableStateOf("processing") }
    var uploadNotice by remember { mutableStateOf<DiagnosticsUploadDecision?>(null) }
    var uploadNoticeIsError by remember { mutableStateOf(true) }
    // IPTV-HOOK: local diagnostic export & Wi-Fi QR download state
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pendingReportStore: PendingReportStore = koinInject()
    val bundleBuilder: DiagnosticsBundleBuilder = koinInject()
    val redactionTokens: DiagnosticsRedactionTokenProvider = koinInject()
    var exportNotice by remember { mutableStateOf<String?>(null) }
    var exportNoticeIsError by remember { mutableStateOf(false) }
    var qrExportReport by remember { mutableStateOf<ExportedDiagnosticReport?>(null) }
    BackHandler(onBack = onBack)
    TvDiagnosticsPage(title = stringResource(CommonR.string.diagnostics_report_title)) {
        val shortId = sentShortId
        if (shortId != null) {
            // Successful sends delete the local report, so this renders before
            // the null-report fallback — otherwise success reads as data loss.
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(CommonR.string.diagnostics_report_sent), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                TvReportLine(stringResource(CommonR.string.diagnostics_report_referenceId), shortId)
                TvReportLine(
                    stringResource(CommonR.string.diagnostics_report_processingState),
                    diagnosticsReportStateLabel(sentState),
                )
                Text(
                    stringResource(CommonR.string.diagnostics_report_sentBody),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TvDiagnosticsAction(label = stringResource(CommonR.string.common_done), onClick = onBack)
            }
        } else if (report == null) {
            if (uploading) {
                Text(stringResource(CommonR.string.diagnostics_report_sending))
            } else {
                Text(stringResource(CommonR.string.diagnostics_report_gone))
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    Text(report.type.tvDisplayName(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                    Text(report.capturedAt, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    TvReportLine(
                        stringResource(CommonR.string.diagnostics_report_evidence),
                        diagnosticsSizeLabel(report.evidenceBytes),
                    )
                    TvReportLine(
                        stringResource(CommonR.string.diagnostics_row_destination),
                        if (report.destinationKind == DiagnosticsDestinationKind.HOSTED) {
                            stringResource(CommonR.string.diagnostics_destination_hosted)
                        } else {
                            report.destinationServerInstanceId
                        },
                    )
                    if (report.destinationKind == DiagnosticsDestinationKind.SELF_HOSTED) {
                        TvReportLine(
                            stringResource(CommonR.string.diagnostics_report_capturedProfile),
                            report.capturedProfileId ?: stringResource(CommonR.string.diagnostics_report_accountScoped),
                        )
                    }
                    TvReportLine(
                        stringResource(CommonR.string.diagnostics_report_expires),
                        tvFormatDate(report.expiresAtEpochMs),
                    )
                    TvReportLine(
                        stringResource(CommonR.string.diagnostics_report_uploadState),
                        diagnosticsUploadStatusLabel(report.uploadStatus),
                    )
                    report.uploadErrorCode?.let {
                        TvReportLine(stringResource(CommonR.string.diagnostics_report_lastError), it)
                    }
                }
                item {
                    TvDiagnosticsSection(stringResource(CommonR.string.diagnostics_report_archiveEntriesHeader)) {
                        report.archiveEntries.forEach { entry ->
                            Text(entry, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 3.dp))
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (uploading) {
                            Text(
                                stringResource(CommonR.string.diagnostics_report_sending),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        uploadNotice?.let { decision ->
                            Text(
                                diagnosticsUploadNotice(decision),
                                color = if (uploadNoticeIsError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvDiagnosticsAction(
                                label = stringResource(
                                    if (uploading) {
                                        CommonR.string.settings_diagnostics_sending
                                    } else {
                                        CommonR.string.diagnostics_consent_confirm
                                    },
                                ),
                                enabled = state.availability == DiagnosticsAvailabilityUi.AVAILABLE && !uploading,
                                onClick = {
                                    uploading = true
                                    uploadNotice = null
                                    viewModel.upload(report.id) { decision ->
                                        uploading = false
                                        when (decision) {
                                            is DiagnosticsUploadDecision.Uploaded -> {
                                                sentShortId = decision.shortId
                                                sentState = decision.state.wireValue
                                            }
                                            is DiagnosticsUploadDecision.HostedProcessing -> {
                                                uploadNoticeIsError = false
                                                uploadNotice = decision
                                            }
                                            else -> {
                                                uploadNoticeIsError = true
                                                uploadNotice = decision
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TvDiagnosticsAction(
                                label = stringResource(CommonR.string.diagnostics_erase_confirm),
                                enabled = !uploading,
                                onClick = { confirmDelete = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // IPTV-HOOK: Save crash log locally or download to Phone via Wi-Fi QR
                        exportNotice?.let { msg ->
                            Text(
                                text = msg,
                                color = if (exportNoticeIsError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvDiagnosticsAction(
                                label = "Download to Phone (QR)",
                                enabled = !uploading,
                                onClick = {
                                    scope.launch {
                                        DiagnosticsLocalExporter.exportReport(
                                            reportId = report.id,
                                            pendingReportStore = pendingReportStore,
                                            bundleBuilder = bundleBuilder,
                                            redactionTokenProvider = redactionTokens,
                                        ).onSuccess { exported ->
                                            exportNotice = null
                                            qrExportReport = exported
                                        }.onFailure { err ->
                                            exportNoticeIsError = true
                                            exportNotice = err.message ?: "Could not prepare diagnostic log"
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TvDiagnosticsAction(
                                label = "Save to TV Downloads",
                                enabled = !uploading,
                                onClick = {
                                    scope.launch {
                                        DiagnosticsLocalExporter.exportReport(
                                            reportId = report.id,
                                            pendingReportStore = pendingReportStore,
                                            bundleBuilder = bundleBuilder,
                                            redactionTokenProvider = redactionTokens,
                                        ).onSuccess { exported ->
                                            DiagnosticsLocalExporter.saveToDeviceDownloads(
                                                context = context,
                                                fileName = exported.textFileName,
                                                mimeType = "text/plain",
                                                bytes = exported.textContent.toByteArray(Charsets.UTF_8),
                                            ).onSuccess { savedPath ->
                                                exportNoticeIsError = false
                                                exportNotice = "Saved to $savedPath"
                                            }.onFailure { err ->
                                                exportNoticeIsError = true
                                                exportNotice = err.message ?: "Could not save file"
                                            }
                                        }.onFailure { err ->
                                            exportNoticeIsError = true
                                            exportNotice = err.message ?: "Could not prepare diagnostic log"
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirmDelete && report != null) {
        TvDiagnosticsConfirmation(
            title = stringResource(CommonR.string.diagnostics_report_deleteTitle),
            message = stringResource(
                if (report.destinationKind == DiagnosticsDestinationKind.HOSTED) {
                    CommonR.string.diagnostics_report_deleteHostedBody
                } else {
                    CommonR.string.diagnostics_report_deleteLocalBody
                },
            ),
            confirmLabel = stringResource(CommonR.string.diagnostics_erase_confirm),
            onConfirm = {
                confirmDelete = false
                viewModel.delete(report.id, onBack)
            },
            onDismiss = { confirmDelete = false },
        )
    }
    // IPTV-HOOK: Wi-Fi QR download dialog for TV crash logs
    qrExportReport?.let { exported ->
        TvDiagnosticQrDownloadDialog(
            exported = exported,
            onDismiss = { qrExportReport = null },
        )
    }
}

@Composable
private fun TvDiagnosticQrDownloadDialog(
    exported: ExportedDiagnosticReport,
    onDismiss: () -> Unit,
) {
    var serverUrl by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var downloaded by remember { mutableStateOf(false) }

    DisposableEffect(exported.reportId) {
        val lanServer = IptvLanSyncServer(
            mode = IptvLanSyncServer.Mode.SendBackup(
                encryptedEnvelopeJson = exported.textContent,
                fileName = exported.textFileName,
                pageHeading = "Download Silo Crash Log",
                pageDescription = "Redacted diagnostic report from your Android TV (${exported.textFileName}).",
                contentType = "text/plain; charset=utf-8",
            ),
            onBackupDownloaded = { downloaded = true },
        )
        lanServer.start()
            .onSuccess { serverUrl = it }
            .onFailure { errorMsg = it.message ?: "Could not start local Wi-Fi server" }
        onDispose { lanServer.stop() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .width(660.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF121820))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                    .padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (serverUrl != null) {
                    QrCodePanel(content = serverUrl!!, size = 190.dp)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Download Crash Log to Phone",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Scan this QR code with your phone on the same Wi-Fi to download ${exported.textFileName}.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    serverUrl?.let { url ->
                        Text(url, fontFamily = FontFamily.Monospace)
                    }
                    errorMsg?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error)
                    }
                    if (downloaded) {
                        Text("Downloaded to phone!", color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    TvDiagnosticsAction(label = "Close", onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun TvReportLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, modifier = Modifier.weight(1.8f))
    }
}
