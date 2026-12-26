package com.miniichat.mcp

import com.miniichat.util.tr
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

enum class McpKind { OUTLINE, KANEO, OTHER }

enum class McpAuthType { NONE, BEARER, HEADER, OAUTH }

/** Which chats may use the server's tools. */
enum class ChatScope { OFF, PROJECTS, ALL }

/**
 * One MCP server. Company servers are often only reachable on the company Wi-Fi, so nothing runs in the
 * background by default: syncing is started by hand ([autoSync] is off unless switched on).
 */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val kind: McpKind = McpKind.OTHER,
    /** The MCP endpoint, e.g. https://outline.example.com/mcp or https://kaneo.example.com/api/mcp */
    val url: String,
    val auth: McpAuthType = McpAuthType.BEARER,
    /** Outline / Kaneo: use their REST API with an API key instead of MCP; [url] is then the API origin. */
    val useApi: Boolean = false,
    /** Bearer token / API key, or the header value for [McpAuthType.HEADER]. */
    val token: String = "",
    val headerName: String = "",
    val enabled: Boolean = true,
    val chatScope: ChatScope = ChatScope.OFF,
    /** Also sync when the app opens and the server answers (off: only "Sync now"). */
    val autoSync: Boolean = false,
    // OAuth (filled by the sign-in)
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val oauthTokenEndpoint: String = "",
    val oauthResource: String = "",
    val oauthAccessToken: String = "",
    val oauthRefreshToken: String = "",
    val oauthExpiresAt: Long = 0L,
    // Outline
    val outlineCollection: String = "MiniiChat",
    // Kaneo
    val kaneoWorkspaceId: String = "",
    val kaneoWorkspaceName: String = "",
    // status
    val lastSync: Long = 0L,
    val lastStatus: String = "",
    val lastReachable: Long = 0L,
    /** Tools the user allowed to run without asking ("always allow"). */
    val trustedTools: List<String> = emptyList(),
    /** Cached tool list (names + descriptions + schema JSON), refreshed on test / when reachable. */
    val toolCache: String = ""
) {
    /**
     * Talk to the REST API. Kaneo's MCP address accepts only its browser sign-in and answers an API key with
     * "Missing or invalid token", so a key always goes to the API, whatever was chosen.
     */
    val api: Boolean get() = when (kind) {
        McpKind.OTHER -> false
        McpKind.KANEO -> useApi || (token.isNotBlank() && (auth == McpAuthType.BEARER || auth == McpAuthType.HEADER))
        McpKind.OUTLINE -> useApi
    }

    val signedIn: Boolean get() = when (auth) {
        McpAuthType.NONE -> true
        McpAuthType.BEARER, McpAuthType.HEADER -> token.isNotBlank()
        McpAuthType.OAUTH -> oauthAccessToken.isNotBlank()
    }

    /** Sync targets (Outline / Kaneo); "other" servers are only used as chat tools. */
    val syncs: Boolean get() = kind != McpKind.OTHER

    /** Prefix for tool names in chat requests ("kaneo__create_task"). */
    val toolPrefix: String get() = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "mcp" }.take(20)

    companion object {
        /** Default MCP path when the user only enters the server address. */
        fun endpointFor(kind: McpKind, base: String, api: Boolean = false): String {
            if (api && kind != McpKind.OTHER) return RestToolCaller.apiBase(base)
            val b = base.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
            return when (kind) {
                McpKind.OUTLINE -> if (b.endsWith("/mcp")) b else "$b/mcp"
                McpKind.KANEO -> when {
                    b.endsWith("/api/mcp") -> b
                    b.endsWith("/api") -> "$b/mcp"
                    else -> "$b/api/mcp"
                }
                McpKind.OTHER -> b
            }
        }
    }
}

/** A connected client for one server: adds auth headers and refreshes OAuth tokens when they expire. */
class McpConnection(
    initial: McpServerConfig,
    private val http: McpHttp,
    /** Persists refreshed tokens. */
    private val onConfigChanged: suspend (McpServerConfig) -> Unit = {},
    /** The stored settings: another connection to the same server may have refreshed the tokens. */
    private val stored: () -> McpServerConfig? = { null },
    /** Shared by all connections to this server: a refresh token usually works only once. */
    private val refreshLock: Mutex = Mutex(),
    private val now: () -> Long = System::currentTimeMillis
) {
    var config: McpServerConfig = initial
        private set

    val client = McpClient(config.url, http, authHeaders = { headers() })

    /** What the sync engines call: the MCP tools, or the same calls answered over the REST API. */
    val rest: RestToolCaller? get() = if (config.api)
        RestToolCaller(config.kind, config.url, http) { headers() } else null
    val caller: com.miniichat.mcp.sync.ToolCaller get() =
        rest ?: com.miniichat.mcp.sync.ToolCaller { n, a -> client.callOk(n, a) }

    private suspend fun headers(): Map<String, String> {
        val c = config
        return when (c.auth) {
            McpAuthType.NONE -> emptyMap()
            McpAuthType.BEARER -> if (c.token.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${c.token.trim()}")
            McpAuthType.HEADER -> if (c.headerName.isBlank()) emptyMap() else mapOf(c.headerName.trim() to c.token.trim())
            McpAuthType.OAUTH -> {
                if (c.oauthAccessToken.isBlank()) throw McpAuthRequired(null, tr("Not signed in", "Nicht angemeldet"))
                if (expired(c)) refreshLock.withLock { refreshLocked() }
                mapOf("Authorization" to "Bearer ${config.oauthAccessToken}")
            }
        }
    }

    private fun expired(c: McpServerConfig) = c.oauthExpiresAt in 1 until now() + 60_000

    private suspend fun refreshLocked() {
        stored()?.let { config = config.withTokensOf(it) }
        val c = config
        if (!expired(c)) return
        if (c.oauthRefreshToken.isBlank() || c.oauthTokenEndpoint.isBlank()) throw McpAuthRequired(null, tr("Sign-in expired", "Anmeldung abgelaufen"))
        // not cancellable: once the server has answered, the old refresh token is worthless
        withContext(NonCancellable) {
            val t = McpOAuth.refresh(http, c.oauthTokenEndpoint, c.oauthClientId, c.oauthRefreshToken,
                c.oauthResource.ifBlank { c.url }, c.oauthClientSecret, now())
            config = c.copy(oauthAccessToken = t.accessToken, oauthRefreshToken = t.refreshToken ?: c.oauthRefreshToken,
                oauthExpiresAt = t.expiresAt)
            onConfigChanged(config)
        }
    }
}

internal fun McpServerConfig.withTokensOf(o: McpServerConfig) =
    copy(oauthAccessToken = o.oauthAccessToken, oauthRefreshToken = o.oauthRefreshToken, oauthExpiresAt = o.oauthExpiresAt)
