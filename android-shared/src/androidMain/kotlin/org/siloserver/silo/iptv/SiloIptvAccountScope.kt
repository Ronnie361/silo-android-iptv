package org.siloserver.silo.iptv

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.ServerRegistry

/**
 * Stable identity of the signed-in Silo Server account that owns a set of
 * client-side IPTV credentials.
 *
 * Uses durable server/user identifiers (`verifiedServerId` + `serverUserId` /
 * normalized username) rather than ephemeral local UUIDs so signing out and
 * signing back into the same Silo account restores all IPTV providers.
 */
data class SiloAccountIdentity(
    val key: String = "",
    val displayLabel: String = "",
    val serverUrl: String = "",
) {
    val isSignedIn: Boolean get() = key.isNotEmpty()
}

class SiloIptvAccountScopeProvider(
    private val serverRegistry: ServerRegistry?,
    private val fixedIdentity: SiloAccountIdentity? = null,
) {
    val activeIdentity: Flow<SiloAccountIdentity> = when {
        fixedIdentity != null -> flowOf(fixedIdentity)
        serverRegistry == null -> flowOf(SiloAccountIdentity())
        else -> combine(
            serverRegistry.activeEntry,
            serverRegistry.activeAccount,
        ) { entry, account ->
            resolveIdentity(entry, account)
        }.distinctUntilChanged()
    }

    fun currentIdentity(): SiloAccountIdentity = when {
        fixedIdentity != null -> fixedIdentity
        serverRegistry == null -> SiloAccountIdentity()
        else -> resolveIdentity(serverRegistry.activeEntry.value, serverRegistry.activeAccount.value)
    }

    companion object {
        internal fun resolveIdentity(
            entry: ServerEntry?,
            account: AccountEntry?,
        ): SiloAccountIdentity {
            if (entry == null && account == null) return SiloAccountIdentity()
            val serverPart = entry?.verifiedServerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: normalizeServerOrigin(entry?.url)
                ?: entry?.id?.trim()?.takeIf { it.isNotEmpty() }
                ?: account?.serverId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return SiloAccountIdentity()

            val userPart = account?.serverUserId?.trim()?.takeIf { it.isNotEmpty() }
                ?: account?.username?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                ?: account?.localAccountId?.trim()?.takeIf { it.isNotEmpty() }

            val key = if (userPart != null) {
                "silo:$serverPart|user:$userPart"
            } else {
                "silo:$serverPart"
            }

            val serverLabel = entry?.userOverrideName?.trim()?.takeIf { it.isNotEmpty() }
                ?: entry?.fetchedName?.trim()?.takeIf { it.isNotEmpty() }
                ?: entry?.url?.removePrefix("https://")?.removePrefix("http://")?.trimEnd('/')
            val userLabel = account?.username?.trim()?.takeIf { it.isNotEmpty() }
            val display = listOfNotNull(userLabel, serverLabel).joinToString(" @ ")
            val cleanServerUrl = entry?.url?.trim()?.trimEnd('/').orEmpty()
            return SiloAccountIdentity(key = key, displayLabel = display, serverUrl = cleanServerUrl)
        }

        private fun normalizeServerOrigin(rawUrl: String?): String? {
            val clean = rawUrl?.trim()?.trimEnd('/')?.lowercase()
            return clean?.takeIf { it.isNotEmpty() }
        }
    }
}
