package org.siloserver.silo.iptv.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.siloserver.silo.iptv.IptvBackupCrypto
import org.siloserver.silo.iptv.IptvEncryptedBackupEnvelope
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

@Serializable
data class LanQuickAccountRequest(
    val pin: String,
    val type: String, // "XTREAM" or "M3U"
    val name: String = "",
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val epgUrl: String = "",
)

@Serializable
data class LanSyncResponse(
    val ok: Boolean,
    val importedCount: Int = 0,
    val message: String = "",
)

sealed interface IptvLanSyncEvent {
    data class Ready(val url: String, val pin: String) : IptvLanSyncEvent
    data class ReceivedEncryptedBackup(val envelopeJson: String, val passphrase: String) : IptvLanSyncEvent
    data class ReceivedQuickAccount(val request: LanQuickAccountRequest) : IptvLanSyncEvent
    data object BackupDownloaded : IptvLanSyncEvent
    data class Error(val message: String) : IptvLanSyncEvent
}

/**
 * Ephemeral local-network HTTP server for 1-tap Phone ↔ Android TV IPTV credential transfer
 * (modeled on `silo-apple`'s `LiveTVPhoneLink`).
 *
 * - Runs ONLY while the user has the Sync / Backup screen open.
 * - Uses a random URL token + 6-digit pairing PIN.
 * - Supports both:
 *   1. Direct Silo Phone → TV AES-256-GCM encrypted sync (`POST /<token>/sync`)
 *   2. Phone browser QR scan (`GET /<token>`): enter Xtream/M3U on your phone keyboard OR
 *      upload/download an encrypted `.silo-iptv` backup file!
 */
class IptvLanSyncServer(
    private val mode: Mode,
    private val onEncryptedBackupReceived: suspend (envelopeJson: String, passphrase: String) -> Result<Int> = { _, _ -> Result.failure(IllegalStateException("Not in receive mode")) },
    private val onQuickAccountReceived: suspend (LanQuickAccountRequest) -> Result<String> = { Result.failure(IllegalStateException("Not in receive mode")) },
    private val onBackupDownloaded: () -> Unit = {},
) {
    sealed interface Mode {
        data object Receive : Mode
        data class SendBackup(
            val encryptedEnvelopeJson: String,
            val fileName: String = "silo-iptv-backup.silo-iptv",
            val pageHeading: String = "Download Encrypted Live TV Backup",
            val pageDescription: String = "Your IPTV providers, passwords, and favourites are encrypted with AES-256-GCM using the 6-digit PIN shown on your TV.",
            val contentType: String = "application/octet-stream",
        ) : Mode
    }

    private val random = SecureRandom()
    private val token: String = ByteArray(12).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    val pin: String = "%06d".format(random.nextInt(1_000_000))

    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun start(hostOverride: String? = null): Result<String> = runCatching {
        val lanIp = hostOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: findLocalIpv4Address()
            ?: throw IllegalStateException("No local Wi-Fi or Ethernet address found. Connect both devices to the same network.")
        val ss = ServerSocket(0)
        serverSocket = ss
        val url = "http://$lanIp:${ss.localPort}/$token"
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        acceptJob = s.launch {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch { handleClient(client) }
            }
        }
        url
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val requestLine = readLineCrLf(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLineCrLf(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
            val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
            val bodyText = String(bodyBytes, Charsets.UTF_8)

            when {
                method == "GET" && (rawPath == "/$token" || rawPath == "/$token/") -> {
                    val html = when (mode) {
                        is Mode.Receive -> buildReceiveHtml(token)
                        is Mode.SendBackup -> buildSendHtml(token, mode.fileName, mode.pageHeading, mode.pageDescription)
                    }
                    writeResponse(output, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                }

                method == "GET" && rawPath == "/$token/download" && mode is Mode.SendBackup -> {
                    val bytes = mode.encryptedEnvelopeJson.toByteArray(Charsets.UTF_8)
                    writeResponse(
                        output = output,
                        status = 200,
                        contentType = mode.contentType,
                        body = bytes,
                        extraHeaders = mapOf("Content-Disposition" to "attachment; filename=\"${mode.fileName}\""),
                    )
                    onBackupDownloaded()
                }

                // Direct Phone App -> TV AES-256-GCM encrypted sync (keyed with this session's 6-digit PIN)
                method == "POST" && rawPath == "/$token/sync" && mode is Mode.Receive -> {
                    val res = onEncryptedBackupReceived(bodyText, pin)
                    val resp = if (res.isSuccess) {
                        LanSyncResponse(ok = true, importedCount = res.getOrDefault(0), message = "Synced to TV!")
                    } else {
                        LanSyncResponse(ok = false, message = res.exceptionOrNull()?.message ?: "Sync failed")
                    }
                    writeResponse(
                        output,
                        if (resp.ok) 200 else 400,
                        "application/json; charset=utf-8",
                        json.encodeToString(resp).toByteArray(Charsets.UTF_8),
                    )
                }

                // Phone browser upload of an encrypted backup file (.silo-iptv) with its passphrase + TV PIN
                method == "POST" && rawPath == "/$token/upload-backup" && mode is Mode.Receive -> {
                    val form = parseUrlEncodedForm(bodyText)
                    val submittedPin = form["pin"].orEmpty().trim()
                    val passphrase = form["passphrase"].orEmpty().trim()
                    val payload = form["payload"].orEmpty().trim()
                    if (submittedPin != pin) {
                        val resp = LanSyncResponse(ok = false, message = "Incorrect 6-digit TV PIN.")
                        writeResponse(output, 403, "application/json; charset=utf-8", json.encodeToString(resp).toByteArray(Charsets.UTF_8))
                        return
                    }
                    val res = onEncryptedBackupReceived(payload, passphrase)
                    val resp = if (res.isSuccess) {
                        LanSyncResponse(ok = true, importedCount = res.getOrDefault(0), message = "Restored ${res.getOrDefault(0)} provider(s) to TV!")
                    } else {
                        LanSyncResponse(ok = false, message = res.exceptionOrNull()?.message ?: "Restore failed")
                    }
                    writeResponse(output, if (resp.ok) 200 else 400, "application/json; charset=utf-8", json.encodeToString(resp).toByteArray(Charsets.UTF_8))
                }

                // Phone browser quick credential entry (Xtream or M3U) verified with TV 6-digit PIN
                method == "POST" && rawPath == "/$token/add-account" && mode is Mode.Receive -> {
                    val form = parseUrlEncodedForm(bodyText)
                    val req = LanQuickAccountRequest(
                        pin = form["pin"].orEmpty().trim(),
                        type = form["type"].orEmpty().trim().uppercase(),
                        name = form["name"].orEmpty().trim(),
                        serverUrl = form["serverUrl"].orEmpty().trim(),
                        username = form["username"].orEmpty().trim(),
                        password = form["password"].orEmpty(),
                        epgUrl = form["epgUrl"].orEmpty().trim(),
                    )
                    if (req.pin != pin) {
                        val resp = LanSyncResponse(ok = false, message = "Incorrect 6-digit TV PIN.")
                        writeResponse(output, 403, "application/json; charset=utf-8", json.encodeToString(resp).toByteArray(Charsets.UTF_8))
                        return
                    }
                    val res = onQuickAccountReceived(req)
                    val resp = if (res.isSuccess) {
                        LanSyncResponse(ok = true, importedCount = 1, message = "Added ${res.getOrDefault("provider")} on TV!")
                    } else {
                        LanSyncResponse(ok = false, message = res.exceptionOrNull()?.message ?: "Could not add provider")
                    }
                    writeResponse(output, if (resp.ok) 200 else 400, "application/json; charset=utf-8", json.encodeToString(resp).toByteArray(Charsets.UTF_8))
                }

                else -> {
                    writeResponse(output, 404, "text/plain; charset=utf-8", "Not found".toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    private fun readLineCrLf(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        var count = 0
        while (count < 8192) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else String(out.toByteArray(), Charsets.UTF_8)
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            out.write(b)
            prev = b
            count++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Cache-Control: no-store\r\n")
        extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    private fun parseUrlEncodedForm(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault(pair.substring(0, eq))
            val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault(pair.substring(eq + 1))
            map[k] = v
        }
        return map
    }

    private fun buildSendHtml(tok: String, fileName: String, heading: String, description: String): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8"/>
          <meta name="viewport" content="width=device-width,initial-scale=1"/>
          <title>$heading</title>
          <style>
            body{font-family:-apple-system,system-ui,sans-serif;background:#090d12;color:#f5f7fa;margin:0;padding:24px;display:flex;justify-content:center}
            .card{max-width:420px;width:100%;background:#121922;border:1px solid rgba(255,255,255,.12);border-radius:16px;padding:24px}
            h1{font-size:20px;margin:0 0 8px}
            p{font-size:14px;color:#9fb0c2;line-height:1.45;margin:0 0 20px}
            a.btn{display:block;text-align:center;background:#fff;color:#090d12;text-decoration:none;font-weight:700;padding:14px;border-radius:999px}
          </style>
        </head>
        <body>
          <div class="card">
            <h1>$heading</h1>
            <p>$description</p>
            <a class="btn" href="/$tok/download" download="$fileName">Download $fileName</a>
          </div>
        </body>
        </html>
    """.trimIndent()

    private fun buildReceiveHtml(tok: String): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8"/>
          <meta name="viewport" content="width=device-width,initial-scale=1"/>
          <title>Send Live TV to Android TV</title>
          <style>
            body{font-family:-apple-system,system-ui,sans-serif;background:#090d12;color:#f5f7fa;margin:0;padding:18px;display:flex;justify-content:center}
            .card{max-width:460px;width:100%;background:#121922;border:1px solid rgba(255,255,255,.12);border-radius:16px;padding:20px}
            h1{font-size:20px;margin:0 0 6px}
            p{font-size:13px;color:#9fb0c2;margin:0 0 16px}
            .tabs{display:flex;gap:8px;margin-bottom:14px}
            .tab{flex:1;padding:10px;border-radius:10px;border:1px solid rgba(255,255,255,.14);background:#1a2330;color:#fff;font-weight:600;cursor:pointer}
            .tab.active{background:#fff;color:#090d12}
            label{display:block;font-size:12px;color:#9fb0c2;margin:10px 0 4px}
            input,select{width:100%;box-sizing:border-box;padding:11px 12px;border-radius:10px;border:1px solid rgba(255,255,255,.16);background:#0c1118;color:#fff;font-size:14px}
            button.submit{width:100%;margin-top:16px;padding:13px;border-radius:999px;border:0;background:#fff;color:#090d12;font-weight:700;font-size:15px;cursor:pointer}
            .msg{margin-top:12px;font-size:13px;font-weight:600}
            .ok{color:#4ade80}.err{color:#f87171}
            .hidden{display:none}
          </style>
        </head>
        <body>
          <div class="card">
            <h1>Send Live TV to Android TV</h1>
            <p>Enter the 6-digit PIN shown on your TV, then either send your provider login or restore an encrypted backup file.</p>
            <label>6-Digit TV PIN</label>
            <input id="pin" type="tel" maxlength="6" placeholder="123456" autocomplete="off"/>
            <div class="tabs" style="margin-top:14px">
              <button class="tab active" id="tCred" onclick="showTab('cred')">Provider Login</button>
              <button class="tab" id="tFile" onclick="showTab('file')">Restore Backup File</button>
            </div>
            <div id="paneCred">
              <label>Provider Type</label>
              <select id="type" onchange="toggleType()">
                <option value="XTREAM">Xtream Codes</option>
                <option value="M3U">M3U / M3U8 Playlist</option>
              </select>
              <label>Provider Name (optional)</label>
              <input id="name" placeholder="My IPTV"/>
              <label id="urlLabel">Server URL (http://host:port)</label>
              <input id="serverUrl" type="url" placeholder="http://line.provider.tv:8080"/>
              <div id="xtreamFields">
                <label>Username</label>
                <input id="username" autocomplete="off"/>
                <label>Password</label>
                <input id="password" type="password" autocomplete="off"/>
              </div>
              <label>Custom XMLTV EPG URL (optional)</label>
              <input id="epgUrl" type="url" placeholder="Optional"/>
              <button class="submit" onclick="sendCred()">Send to TV</button>
            </div>
            <div id="paneFile" class="hidden">
              <label>Encrypted Backup File (.silo-iptv)</label>
              <input id="backupFile" type="file" accept=".silo-iptv,.json,application/json,application/octet-stream"/>
              <label>Backup Passphrase / PIN</label>
              <input id="passphrase" type="password" placeholder="Passphrase used when exporting"/>
              <button class="submit" onclick="sendBackup()">Restore Backup to TV</button>
            </div>
            <div id="status" class="msg"></div>
          </div>
          <script>
            function showTab(w){
              document.getElementById('paneCred').classList.toggle('hidden', w!=='cred');
              document.getElementById('paneFile').classList.toggle('hidden', w!=='file');
              document.getElementById('tCred').classList.toggle('active', w==='cred');
              document.getElementById('tFile').classList.toggle('active', w==='file');
            }
            function toggleType(){
              const isX = document.getElementById('type').value==='XTREAM';
              document.getElementById('xtreamFields').classList.toggle('hidden', !isX);
              document.getElementById('urlLabel').textContent = isX ? 'Server URL (http://host:port)' : 'M3U / M3U8 Playlist URL';
            }
            function setStatus(ok, text){
              const el = document.getElementById('status');
              el.className = 'msg ' + (ok ? 'ok' : 'err');
              el.textContent = text;
            }
            async function sendCred(){
              setStatus(true, 'Connecting & syncing on TV…');
              const body = new URLSearchParams({
                pin: document.getElementById('pin').value.trim(),
                type: document.getElementById('type').value,
                name: document.getElementById('name').value.trim(),
                serverUrl: document.getElementById('serverUrl').value.trim(),
                username: document.getElementById('username').value.trim(),
                password: document.getElementById('password').value,
                epgUrl: document.getElementById('epgUrl').value.trim()
              });
              try {
                const r = await fetch('/$tok/add-account', {method:'POST', body});
                const j = await r.json();
                setStatus(j.ok, j.message || (j.ok ? 'Sent!' : 'Failed'));
              } catch(e){ setStatus(false, 'Network error: ' + e); }
            }
            async function sendBackup(){
              const f = document.getElementById('backupFile').files[0];
              if (!f){ setStatus(false, 'Choose a backup file first.'); return; }
              setStatus(true, 'Uploading encrypted backup…');
              const payload = await f.text();
              const body = new URLSearchParams({
                pin: document.getElementById('pin').value.trim(),
                passphrase: document.getElementById('passphrase').value.trim(),
                payload
              });
              try {
                const r = await fetch('/$tok/upload-backup', {method:'POST', body});
                const j = await r.json();
                setStatus(j.ok, j.message || (j.ok ? 'Restored!' : 'Failed'));
              } catch(e){ setStatus(false, 'Network error: ' + e); }
            }
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024 // 4 MiB max backup payload

        fun findLocalIpv4Address(): String? {
            val candidates = mutableListOf<Pair<Int, String>>()
            val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        val priority = when {
                            nif.name.startsWith("wlan") || nif.name.startsWith("eth") -> 0
                            addr.isSiteLocalAddress -> 1
                            else -> 2
                        }
                        candidates.add(priority to host)
                    }
                }
            }
            return candidates.minByOrNull { it.first }?.second
        }
    }
}

/**
 * Client helper used by the Phone app to push an AES-256-GCM encrypted IPTV
 * backup directly to an Android TV running [IptvLanSyncServer] on the same Wi-Fi.
 */
object IptvLanSyncClient {
    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun pushEncryptedBackupToTv(
        tvAddressOrUrl: String,
        pin: String,
        plainBackupJson: String,
        iterations: Int = IptvEncryptedBackupEnvelope.DEFAULT_ITERATIONS,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPin = pin.trim()
            require(cleanPin.length == 6 && cleanPin.all(Char::isDigit)) { "Enter the 6-digit PIN shown on your TV." }
            var baseUrl = tvAddressOrUrl.trim().trimEnd('/')
            require(baseUrl.isNotEmpty()) { "Enter the sync address shown on your TV." }
            if (!baseUrl.startsWith("http://", ignoreCase = true) && !baseUrl.startsWith("https://", ignoreCase = true)) {
                baseUrl = "http://$baseUrl"
            }
            val endpoint = if (baseUrl.endsWith("/sync")) baseUrl else "$baseUrl/sync"
            val encrypted = IptvBackupCrypto.encrypt(plainBackupJson, cleanPin, iterations = iterations)

            val request = Request.Builder()
                .url(endpoint)
                .post(encrypted.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<LanSyncResponse>(body) }.getOrNull()
                if (!resp.isSuccessful || parsed?.ok != true) {
                    throw IllegalStateException(parsed?.message?.takeIf { it.isNotBlank() } ?: "TV rejected sync (HTTP ${resp.code})")
                }
                parsed.importedCount
            }
        }
    }
}
