package org.siloserver.silo.iptv.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.siloserver.silo.common.BuildConfig
import org.siloserver.silo.iptv.IptvBackupCrypto
import org.siloserver.silo.iptv.IptvEncryptedBackupEnvelope
import org.siloserver.silo.iptv.SiloAccountIdentity
import org.siloserver.silo.iptv.SiloIptvAccountScopeProvider
import org.siloserver.silo.iptv.repository.IptvRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class IptvCloudSyncStatus {
    IDLE,
    SYNCING,
    SYNCED,
    NOT_CONFIGURED,
    ERROR,
}

data class IptvCloudSyncUiState(
    val status: IptvCloudSyncStatus = IptvCloudSyncStatus.IDLE,
    val endpointUrl: String = "",
    val revision: Long = 0L,
    val lastSyncedAtMs: Long? = null,
    val message: String? = null,
)

@Serializable
private data class CloudVaultGetResponse(
    val ok: Boolean = false,
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val envelope: String? = null,
    val error: String? = null,
)

@Serializable
private data class CloudVaultPutRequest(
    val updatedAtMs: Long,
    val envelope: String,
)

@Serializable
private data class CloudVaultPutResponse(
    val ok: Boolean = false,
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val error: String? = null,
)

/**
 * Self-hosted Silo IPTV Cloud Sync client.
 *
 * Authenticates using the active Silo account's existing Bearer token (verified
 * by the self-hosted companion against Silo's `/api/v2/account/me`) and
 * encrypts all IPTV providers, passwords, and favourites on-device using
 * AES-256-GCM before uploading.
 *
 * By default auto-discovers `<activeSiloServer>/api/iptv-sync/vault`, or uses
 * `IptvSettings.cloudSyncCustomUrl` when configured. If no companion server is
 * deployed, fails silently into [IptvCloudSyncStatus.NOT_CONFIGURED] so local
 * usage is unaffected.
 */
class IptvCloudSyncClient(
    private val repository: IptvRepository,
    private val accountScopeProvider: SiloIptvAccountScopeProvider,
    private val accessTokenProvider: suspend () -> String?,
    private val okHttpClient: OkHttpClient = defaultCloudSyncHttpClient(),
    private val bakedDefaultUrl: String = BuildConfig.IPTV_CLOUD_SYNC_DEFAULT_URL,
    private val appKey: String = BuildConfig.IPTV_CLOUD_SYNC_APP_KEY,
    private val kdfIterations: Int = IptvEncryptedBackupEnvelope.DEFAULT_ITERATIONS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    val hasBakedDefaultUrl: Boolean
        get() = bakedDefaultUrl.isNotBlank()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val syncMutex = Mutex()
    private val lastSyncedRevisionBySiloKey = ConcurrentHashMap<String, Long>()

    private val _state = MutableStateFlow(IptvCloudSyncUiState())
    val state: StateFlow<IptvCloudSyncUiState> = _state.asStateFlow()

    /**
     * Pulls the remote encrypted vault for the active Silo account and merges
     * it locally when newer (or when local has no IPTV providers yet). If the
     * companion is reachable and has no vault yet (`vault_not_found`) while
     * this device already has IPTV providers, uploads them automatically.
     */
    suspend fun syncOnSignInOrLaunch(manual: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val settings = repository.settingsStore.current()
            if (!settings.cloudSyncEnabled && !manual) {
                return@withLock Result.success(0)
            }
            val identity = accountScopeProvider.currentIdentity()
            if (!identity.isSignedIn) {
                return@withLock Result.success(0)
            }
            val vaultUrl = resolveVaultUrl(identity.serverUrl, bakedDefaultUrl, settings.cloudSyncCustomUrl)
            if (vaultUrl == null) {
                _state.value = IptvCloudSyncUiState(
                    status = IptvCloudSyncStatus.NOT_CONFIGURED,
                    message = "Sign in to a Silo server or set a Cloud Sync URL",
                )
                return@withLock Result.success(0)
            }
            val token = accessTokenProvider()?.trim()?.takeIf { it.isNotEmpty() }
            if (token == null) {
                return@withLock Result.success(0)
            }

            val visibleEndpointUrl = if (hasBakedDefaultUrl && settings.cloudSyncCustomUrl.isBlank()) "" else vaultUrl
            _state.value = _state.value.copy(
                status = IptvCloudSyncStatus.SYNCING,
                endpointUrl = visibleEndpointUrl,
                message = "Syncing with cloud…",
            )

            try {
                val request = buildAuthorizedRequest(vaultUrl, token, identity.serverUrl)
                    .header("Accept", "application/json")
                    .get()
                    .build()

                okHttpClient.newCall(request).execute().use { resp ->
                    val code = resp.code
                    val body = resp.body?.string().orEmpty()
                    val parsed = runCatching { json.decodeFromString<CloudVaultGetResponse>(body) }.getOrNull()

                    when {
                        code == 200 && parsed?.ok == true && !parsed.envelope.isNullOrBlank() -> {
                            val localAccounts = repository.accounts.first()
                            val lastRev = lastSyncedRevisionBySiloKey[identity.key] ?: 0L
                            val shouldImport = localAccounts.isEmpty() || parsed.revision > lastRev
                            var importedCount = 0
                            if (shouldImport) {
                                val decrypted = IptvBackupCrypto.decrypt(
                                    parsed.envelope,
                                    deriveVaultPassphrase(identity),
                                ).getOrElse { err ->
                                    _state.value = IptvCloudSyncUiState(
                                        status = IptvCloudSyncStatus.ERROR,
                                        endpointUrl = visibleEndpointUrl,
                                        message = "Could not decrypt cloud vault: ${err.message}",
                                    )
                                    return@withLock Result.failure(err)
                                }
                                importedCount = repository.importBackupJson(
                                    decrypted,
                                    syncAfterImport = true,
                                ).getOrElse { err ->
                                    _state.value = IptvCloudSyncUiState(
                                        status = IptvCloudSyncStatus.ERROR,
                                        endpointUrl = visibleEndpointUrl,
                                        message = err.message ?: "Failed to restore cloud vault",
                                    )
                                    return@withLock Result.failure(err)
                                }
                            }
                            lastSyncedRevisionBySiloKey[identity.key] = parsed.revision
                            _state.value = IptvCloudSyncUiState(
                                status = IptvCloudSyncStatus.SYNCED,
                                endpointUrl = visibleEndpointUrl,
                                revision = parsed.revision,
                                lastSyncedAtMs = clockMs(),
                                message = if (importedCount > 0) {
                                    "Synced $importedCount provider(s) · rev ${parsed.revision}"
                                } else {
                                    "Up to date · rev ${parsed.revision}"
                                },
                            )
                            Result.success(importedCount)
                        }

                        code == 404 && parsed?.error == "vault_not_found" -> {
                            // Companion server IS online, just no vault stored yet for this user.
                            val localAccounts = repository.accounts.first()
                            if (localAccounts.isNotEmpty()) {
                                pushVaultLocked(identity, vaultUrl, visibleEndpointUrl, token)
                            } else {
                                _state.value = IptvCloudSyncUiState(
                                    status = IptvCloudSyncStatus.SYNCED,
                                    endpointUrl = visibleEndpointUrl,
                                    lastSyncedAtMs = clockMs(),
                                    message = "Connected · add an IPTV provider to sync",
                                )
                                Result.success(0)
                            }
                        }

                        code == 404 || code == 502 || code == 503 -> {
                            _state.value = IptvCloudSyncUiState(
                                status = IptvCloudSyncStatus.NOT_CONFIGURED,
                                endpointUrl = visibleEndpointUrl,
                                message = if (manual) "Cloud sync server unavailable (HTTP $code)" else "Cloud sync unavailable",
                            )
                            if (manual) {
                                Result.failure(IllegalStateException("Cloud sync server unavailable (HTTP $code)"))
                            } else {
                                Result.success(0)
                            }
                        }

                        else -> {
                            val msg = parsed?.error ?: "Cloud sync returned HTTP $code"
                            _state.value = IptvCloudSyncUiState(
                                status = IptvCloudSyncStatus.ERROR,
                                endpointUrl = visibleEndpointUrl,
                                message = msg,
                            )
                            Result.failure(IllegalStateException(msg))
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val safeMsg = "Cloud sync unreachable"
                _state.value = IptvCloudSyncUiState(
                    status = if (manual) IptvCloudSyncStatus.ERROR else IptvCloudSyncStatus.NOT_CONFIGURED,
                    endpointUrl = visibleEndpointUrl,
                    message = safeMsg,
                )
                if (manual) Result.failure(IllegalStateException(safeMsg)) else Result.success(0)
            }
        }
    }

    /**
     * Pushes the current Silo account's encrypted IPTV vault to the self-hosted
     * companion (or deletes the remote vault if the user removed their last
     * IPTV provider). Safe to invoke after any account/favourite/group edit.
     */
    suspend fun pushLocalChangesIfEnabled(manual: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val settings = repository.settingsStore.current()
            if (!settings.cloudSyncEnabled && !manual) return@withLock Result.success(0)
            val identity = accountScopeProvider.currentIdentity()
            if (!identity.isSignedIn) return@withLock Result.success(0)
            val vaultUrl = resolveVaultUrl(identity.serverUrl, bakedDefaultUrl, settings.cloudSyncCustomUrl)
                ?: return@withLock Result.success(0)
            val token = accessTokenProvider()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@withLock Result.success(0)
            val visibleEndpointUrl = if (hasBakedDefaultUrl && settings.cloudSyncCustomUrl.isBlank()) "" else vaultUrl
            pushVaultLocked(identity, vaultUrl, visibleEndpointUrl, token, manual = manual)
        }
    }

    private suspend fun pushVaultLocked(
        identity: SiloAccountIdentity,
        vaultUrl: String,
        visibleEndpointUrl: String,
        token: String,
        manual: Boolean = false,
    ): Result<Int> {
        val localAccounts = repository.accounts.first()
        _state.value = _state.value.copy(
            status = IptvCloudSyncStatus.SYNCING,
            endpointUrl = visibleEndpointUrl,
            message = "Uploading encrypted vault…",
        )
        return try {
            if (localAccounts.isEmpty()) {
                val delReq = buildAuthorizedRequest(vaultUrl, token, identity.serverUrl)
                    .delete()
                    .build()
                okHttpClient.newCall(delReq).execute().use { resp ->
                    if (resp.code in 200..299 || resp.code == 404) {
                        lastSyncedRevisionBySiloKey.remove(identity.key)
                        _state.value = IptvCloudSyncUiState(
                            status = IptvCloudSyncStatus.SYNCED,
                            endpointUrl = visibleEndpointUrl,
                            revision = 0L,
                            lastSyncedAtMs = clockMs(),
                            message = "Cloud vault cleared",
                        )
                        return Result.success(0)
                    }
                    val err = "Failed to clear cloud vault (HTTP ${resp.code})"
                    _state.value = IptvCloudSyncUiState(
                        status = if (manual) IptvCloudSyncStatus.ERROR else IptvCloudSyncStatus.NOT_CONFIGURED,
                        endpointUrl = visibleEndpointUrl,
                        message = err,
                    )
                    return if (manual) Result.failure(IllegalStateException(err)) else Result.success(0)
                }
            }

            val plainJson = repository.exportBackupJson(includePasswords = true)
            val envelope = IptvBackupCrypto.encrypt(
                plainJson = plainJson,
                passphrase = deriveVaultPassphrase(identity),
                iterations = kdfIterations,
            )
            val bodyJson = json.encodeToString(
                CloudVaultPutRequest(
                    updatedAtMs = clockMs(),
                    envelope = envelope,
                ),
            )
            val putReq = buildAuthorizedRequest(vaultUrl, token, identity.serverUrl)
                .put(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(putReq).execute().use { resp ->
                val code = resp.code
                val respBody = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<CloudVaultPutResponse>(respBody) }.getOrNull()
                if (code in 200..299 && parsed?.ok == true) {
                    lastSyncedRevisionBySiloKey[identity.key] = parsed.revision
                    _state.value = IptvCloudSyncUiState(
                        status = IptvCloudSyncStatus.SYNCED,
                        endpointUrl = visibleEndpointUrl,
                        revision = parsed.revision,
                        lastSyncedAtMs = clockMs(),
                        message = "Synced ${localAccounts.size} provider(s) · rev ${parsed.revision}",
                    )
                    Result.success(localAccounts.size)
                } else if (code == 404 || code == 502 || code == 503) {
                    _state.value = IptvCloudSyncUiState(
                        status = IptvCloudSyncStatus.NOT_CONFIGURED,
                        endpointUrl = visibleEndpointUrl,
                        message = "Cloud sync unavailable",
                    )
                    if (manual) Result.failure(IllegalStateException("Cloud sync server unavailable (HTTP $code)")) else Result.success(0)
                } else {
                    val err = parsed?.error ?: "Cloud upload failed (HTTP $code)"
                    _state.value = IptvCloudSyncUiState(
                        status = IptvCloudSyncStatus.ERROR,
                        endpointUrl = visibleEndpointUrl,
                        message = err,
                    )
                    Result.failure(IllegalStateException(err))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeMsg = "Cloud upload failed (network error)"
            _state.value = IptvCloudSyncUiState(
                status = if (manual) IptvCloudSyncStatus.ERROR else IptvCloudSyncStatus.NOT_CONFIGURED,
                endpointUrl = visibleEndpointUrl,
                message = safeMsg,
            )
            if (manual) Result.failure(IllegalStateException(safeMsg)) else Result.success(0)
        }
    }

    private fun buildAuthorizedRequest(
        vaultUrl: String,
        token: String,
        siloServerUrl: String,
    ): Request.Builder {
        val builder = Request.Builder()
            .url(vaultUrl)
            .header("Authorization", "Bearer $token")
        if (siloServerUrl.isNotBlank()) {
            builder.header("X-Silo-Server", siloServerUrl)
        }
        if (appKey.isNotBlank()) {
            builder.header("X-App-Key", appKey.trim())
        }
        return builder
    }

    companion object {
        internal fun deriveVaultPassphrase(identity: SiloAccountIdentity): String =
            "silo-iptv-cloud-v1|${identity.key}"

        internal fun resolveVaultUrl(
            siloServerUrl: String,
            bakedDefaultUrl: String = "",
            customUrl: String = "",
        ): String? {
            val raw = customUrl.trim().ifEmpty {
                bakedDefaultUrl.trim().ifEmpty {
                    val base = siloServerUrl.trim().trimEnd('/')
                    if (base.isEmpty()) "" else "$base/api/iptv-sync"
                }
            }.trimEnd('/')
            if (raw.isEmpty()) return null
            val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                raw
            } else {
                "https://$raw"
            }
            return if (withScheme.endsWith("/vault")) withScheme else "$withScheme/vault"
        }

        fun defaultCloudSyncHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
