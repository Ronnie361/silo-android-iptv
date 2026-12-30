package org.siloserver.silo.iptv

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.diagnostics.DiagnosticsBundleBuilder
import org.siloserver.silo.common.diagnostics.DiagnosticsRedactionTokenProvider
import org.siloserver.silo.common.diagnostics.PendingReportStore
import java.io.File

data class ExportedDiagnosticReport(
    val reportId: String,
    val textFileName: String,
    val textContent: String,
    val archiveFileName: String,
    val archiveBytes: ByteArray,
    val stackTrace: String?,
)

/**
 * Local export helper for Silo's redacted crash & diagnostic bundles so users
 * can download/inspect logs locally (or transfer from Android TV via Wi-Fi QR)
 * instead of only uploading them to a Silo server.
 *
 * Always runs through Silo's [DiagnosticsBundleBuilder] and
 * [DiagnosticsRedactionTokenProvider] first so tokens and secrets stay redacted.
 */
object DiagnosticsLocalExporter {
    suspend fun exportReport(
        reportId: String,
        pendingReportStore: PendingReportStore,
        bundleBuilder: DiagnosticsBundleBuilder,
        redactionTokenProvider: DiagnosticsRedactionTokenProvider,
    ): Result<ExportedDiagnosticReport> = withContext(Dispatchers.IO) {
        runCatching {
            val report = pendingReportStore.load(reportId)
                ?: throw IllegalStateException("Diagnostic report is no longer available on device.")
            val tokens = runCatching { redactionTokenProvider.tokens(report.binding.destinationKind) }
                .getOrDefault(emptyList())
            val bundle = bundleBuilder.build(report, tokens)
            val entries = bundle.sanitizedEntries
            val shortId = reportId.take(8).ifBlank { "report" }

            fun entryText(name: String): String? =
                entries[name]?.toString(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }

            val stack = entryText("crash/stack.txt")
            val summary = entryText("crash/summary.json")
            val device = entryText("device.json")
            val breadcrumbs = entryText("breadcrumbs.jsonl")
                ?.lines()
                ?.takeLast(100)
                ?.joinToString("\n")
            val logs = entryText("logs.jsonl")
                ?.lines()
                ?.takeLast(250)
                ?.joinToString("\n")

            val readable = buildString {
                appendLine("=== Silo Crash & Diagnostic Report ===")
                appendLine("Report ID: $reportId")
                appendLine("Type: ${report.manifest.report.type.name}")
                appendLine("Captured At: ${report.manifest.report.capturedAt}")
                appendLine("App: ${report.manifest.report.appVersion} (${report.manifest.report.appBuild}) · Android ${report.manifest.report.osVersion}")
                appendLine("Entries: ${report.manifest.archive.entries.joinToString(", ")}")
                appendLine()
                if (summary != null) {
                    appendLine("--- crash/summary.json ---")
                    appendLine(summary)
                    appendLine()
                }
                if (stack != null) {
                    appendLine("--- crash/stack.txt ---")
                    appendLine(stack)
                    appendLine()
                }
                if (device != null) {
                    appendLine("--- device.json ---")
                    appendLine(device)
                    appendLine()
                }
                if (!breadcrumbs.isNullOrBlank()) {
                    appendLine("--- breadcrumbs.jsonl (last 100) ---")
                    appendLine(breadcrumbs)
                    appendLine()
                }
                if (!logs.isNullOrBlank()) {
                    appendLine("--- logs.jsonl (last 250) ---")
                    appendLine(logs)
                    appendLine()
                }
            }

            ExportedDiagnosticReport(
                reportId = reportId,
                textFileName = "silo-crash-$shortId.txt",
                textContent = readable,
                archiveFileName = "silo-diagnostics-$shortId.tar.gz",
                archiveBytes = bundle.bytes,
                stackTrace = stack,
            )
        }
    }

    /**
     * Saves bytes directly into the device's Downloads folder without requiring
     * legacy storage permissions (uses MediaStore.Downloads on API 29+ and
     * app-scoped external Downloads on API 24–28).
     */
    suspend fun saveToDeviceDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create file in Downloads")
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                } ?: throw IllegalStateException("Could not open Downloads output stream")
                "Downloads/$fileName"
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                dir.mkdirs()
                val outFile = File(dir, fileName)
                outFile.writeBytes(bytes)
                outFile.absolutePath
            }
        }
    }
}
