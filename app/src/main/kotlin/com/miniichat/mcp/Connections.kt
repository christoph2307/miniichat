package com.miniichat.mcp

import com.miniichat.util.tr
import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * MCP servers of the app (Outline, Kaneo, others): stored encrypted, tested, signed in (OAuth),
 * and offered to the chat as tools. Syncing itself is driven by the ViewModel (it owns the data).
 */
class Connections(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ser = ListSerializer(McpServerConfig.serializer())
    private val transport = OkHttpTransport(
        gatewayCookies = { url ->
            runCatching { GatewayLogin.sessionCookies(android.webkit.CookieManager.getInstance().getCookie(url)) }.getOrNull()
        },
        configure = { ClientCert.apply(it, context) }
    )
    val http: McpHttp = transport

    // ── Authentik login with username and password (no web page, nothing to set up in Authentik) ──

    private val _authentikUser = MutableStateFlow<String?>(null)
    /** Username of the saved Authentik login, or null. */
    val authentikUser: StateFlow<String?> = _authentikUser.asStateFlow()

    /** The saved Authentik login (username to password), or null. */
    fun savedAuthentik(): Pair<String, String>? {
        val u = prefs.getString("authentik_user", null)?.takeIf { it.isNotBlank() } ?: return null
        val p = prefs.getString("authentik_password", null)?.takeIf { it.isNotBlank() } ?: return null
        return u to p
    }

    private fun webCookies(url: String): String? =
        runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()

    /**
     * Gets past the login in front of [url] and keeps its session where every request finds it. With an empty
     * [user] only without a password (moved address, session of the web window). A login that worked is kept
     * (encrypted), so an expired session renews itself.
     */
    suspend fun authentikLogin(url: String, user: String, password: String, code: String? = null) {
        val r = AuthentikLogin.login(transport.client, url, user.trim(), password, code, ::webCookies)
        withContext(Dispatchers.Main) {
            val cm = android.webkit.CookieManager.getInstance()
            r.cookies.forEach { cm.setCookie(r.origin, it.toString()) }
            cm.flush()
        }
        moveTo(url, r.origin)
        if (user.isNotBlank()) {
            prefs.edit().putString("authentik_user", user.trim()).putString("authentik_password", password).apply()
            _authentikUser.value = user.trim()
        }
        transport.reset()
    }

    /** The web window shows [page]: does the server let the app through now? Null when it does, else why not. */
    suspend fun webLoginDone(url: String, page: String): String? {
        val p = withContext(Dispatchers.IO) {
            AuthentikLogin.probe(transport.client, url.toHttpUrl(), page.toHttpUrlOrNull()) { GatewayLogin.sessionCookies(webCookies(it.toString())) }
        }
        val origin = p.origin ?: return p.why
        moveTo(url, origin)
        withContext(Dispatchers.Main) { android.webkit.CookieManager.getInstance().flush() }
        transport.reset()
        return null
    }

    /** The server answers at another address of the same company: use that one from now on. */
    private suspend fun moveTo(url: String, origin: String) {
        val from = url.toHttpUrl(); val to = origin.toHttpUrl()
        if (from.host == to.host && from.port == to.port && from.scheme == to.scheme) return
        if (!GatewayLogin.sameDomain(from.host, to.host))
            throw AuthentikLogin.Failed(tr("The server is at ${to.host}, not at ${from.host}. Change the address of the connection.", "Der Server ist unter ${to.host} erreichbar, nicht unter ${from.host}. Ändere die Adresse der Verbindung."))
        lock.withLock {
            persist(_servers.value.map { s ->
                val u = s.url.toHttpUrlOrNull()
                if (u == null || u.host != from.host || u.port != from.port) s
                else s.copy(url = u.newBuilder().scheme(to.scheme).host(to.host).port(to.port).build().toString()
                    .let { if (s.url.endsWith("/")) it else it.trimEnd('/') })
            })
        }
    }

    fun forgetAuthentik() {
        prefs.edit().remove("authentik_user").remove("authentik_password").apply()
        _authentikUser.value = null
        android.webkit.CookieManager.getInstance().apply { removeAllCookies(null); flush() }
        transport.reset()
    }

    /** The company's client certificate (alias in the Android certificate store), or null for none. */
    private val _clientCert = MutableStateFlow(ClientCert.alias(context))
    val clientCert: StateFlow<String?> = _clientCert.asStateFlow()
    fun setClientCert(alias: String?) {
        ClientCert.setAlias(context, alias)
        _clientCert.value = alias
        transport.reset()
    }
    private val lock = Mutex()

    private val prefs: SharedPreferences by lazy {
        runCatching {
            EncryptedSharedPreferences.create(
                "mcp_servers_secure", MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC), context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse { context.getSharedPreferences("mcp_servers_fallback", Context.MODE_PRIVATE) }
    }

    private val _servers = MutableStateFlow<List<McpServerConfig>>(emptyList())
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        _authentikUser.value = savedAuthentik()?.first
        _servers.value = runCatching { json.decodeFromString(ser, prefs.getString("servers", null) ?: "[]") }.getOrElse { emptyList() }
    }

    fun server(id: String) = _servers.value.firstOrNull { it.id == id }

    suspend fun save(s: McpServerConfig) = lock.withLock {
        val list = _servers.value.toMutableList()
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list += s
        persist(list)
    }

    suspend fun update(id: String, f: (McpServerConfig) -> McpServerConfig) = lock.withLock {
        persist(_servers.value.map { if (it.id == id) f(it) else it })
    }

    suspend fun delete(id: String) = lock.withLock {
        persist(_servers.value.filter { it.id != id })
        java.io.File(context.filesDir, "mcp/$id.json").delete()
    }

    private suspend fun persist(list: List<McpServerConfig>) = withContext(Dispatchers.IO) {
        prefs.edit().putString("servers", json.encodeToString(ser, list)).apply()
        _servers.value = list
    }

    fun connection(s: McpServerConfig) = McpConnection(s, http,
        onConfigChanged = { c -> update(c.id) { it.withTokensOf(c) } },
        stored = { server(s.id) },
        refreshLock = refreshLocks.getOrPut(s.id) { Mutex() })

    private val refreshLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    fun stateFile(id: String) = java.io.File(context.filesDir, "mcp/$id.json")

    /** Connect, list the tools and remember them. Returns a one-line status. */
    suspend fun test(id: String): Result<List<McpTool>> {
        val s = server(id) ?: return Result.failure(IllegalStateException(tr("unknown server", "unbekannter Server")))
        return runCatching {
            connection(s).rest?.let { api ->
                val info = api.check()
                update(id) { it.copy(lastReachable = System.currentTimeMillis(), lastStatus = "API · $info") }
                return@runCatching emptyList()
            }
            val tools = connection(s).client.listTools()
            update(id) { it.copy(toolCache = encodeTools(tools), lastReachable = System.currentTimeMillis()) }
            tools
        }
    }

    // ── OAuth ──

    private var pending: Pair<String, McpOAuth.Pending>? = null

    /** Discovery + registration; returns the browser URL. */
    suspend fun beginSignIn(id: String): String {
        val s = server(id) ?: error(tr("unknown server", "unbekannter Server"))
        // an unauthenticated request tells where the OAuth metadata lives (WWW-Authenticate)
        val www = runCatching {
            http.request("POST", s.url, mapOf("Accept" to "application/json, text/event-stream"),
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"${McpClient.PROTOCOL_VERSION}","capabilities":{},"clientInfo":{"name":"MiniiChat","version":"1"}}}""",
                "application/json").header("WWW-Authenticate")
        }.getOrElse { if (it is McpGatewayLogin) throw it else null }
        val p = try { McpOAuth.begin(http, s.url, www, s.oauthClientId, s.oauthClientSecret) }
            catch (e: McpProtocolError) { if (s.oauthClientId.isNotBlank()) McpOAuth.begin(http, s.url, www, null) else throw e }
        pending = id to p
        prefs.edit().putString("pending", json.encodeToString(PendingStore.serializer(), PendingStore(id, p.state, p.verifier, p.clientId,
            p.clientSecret.orEmpty(), p.tokenEndpoint, p.resource))).apply()
        update(id) { it.copy(oauthClientId = p.clientId, oauthClientSecret = p.clientSecret.orEmpty(),
            oauthTokenEndpoint = p.tokenEndpoint, oauthResource = p.resource) }
        return p.url
    }

    @kotlinx.serialization.Serializable
    private data class PendingStore(val serverId: String, val state: String, val verifier: String, val clientId: String,
                                    val clientSecret: String, val tokenEndpoint: String, val resource: String)

    /** The browser came back to miniichat://oauth/callback?code=…&state=… */
    suspend fun completeSignIn(code: String?, state: String?, error: String?): McpServerConfig {
        val (id, p) = pending ?: runCatching {
            val st = json.decodeFromString(PendingStore.serializer(), prefs.getString("pending", null)!!)
            st.serverId to McpOAuth.Pending("", st.state, st.verifier, st.clientId, st.clientSecret.ifBlank { null }, st.tokenEndpoint, st.resource)
        }.getOrNull() ?: error(tr("No sign-in in progress", "Keine Anmeldung im Gange"))
        if (error != null) throw McpAuthRequired(null, tr("Sign-in cancelled: $error", "Anmeldung abgebrochen: $error"))
        if (state != p.state || code.isNullOrBlank()) throw McpAuthRequired(null, tr("Sign-in answer does not match", "Die Antwort der Anmeldung passt nicht"))
        val t = McpOAuth.exchange(http, p, code)
        pending = null; prefs.edit().remove("pending").apply()
        update(id) { it.copy(auth = McpAuthType.OAUTH, oauthAccessToken = t.accessToken, oauthRefreshToken = t.refreshToken.orEmpty(),
            oauthExpiresAt = t.expiresAt) }
        return server(id)!!
    }

    // ── Kaneo helpers ──

    suspend fun kaneoWorkspaces(id: String): List<Pair<String, String>> {
        val s = server(id) ?: return emptyList()
        val r = connection(s).caller.call("list_workspaces", JsonObject(emptyMap()))
        return r.jsonValues().flatMap { com.miniichat.mcp.sync.KaneoSync.objects(it) }.mapNotNull { o ->
            val wid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            wid to (o["name"]?.jsonPrimitive?.contentOrNull ?: wid)
        }
    }

    // ── which project belongs to which section ──

    private fun outline(s: McpServerConfig) = com.miniichat.mcp.sync.OutlineSync(connection(s).caller,
        com.miniichat.mcp.sync.FileSyncState(stateFile(s.id)), s.outlineCollection.ifBlank { "MiniiChat" })

    /** The Kaneo projects of the workspace, or the Outline collections. */
    suspend fun sections(id: String): List<com.miniichat.mcp.sync.RemoteSection> {
        val s = server(id) ?: return emptyList()
        return when (s.kind) {
            McpKind.KANEO -> com.miniichat.mcp.sync.KaneoSync(connection(s).caller, com.miniichat.mcp.sync.MemorySyncState(), s.kaneoWorkspaceId)
                .listProjects().map { com.miniichat.mcp.sync.RemoteSection(it.first, it.second) }
            McpKind.OUTLINE -> outline(s).listCollections()
            McpKind.OTHER -> emptyList()
        }
    }

    suspend fun outlinePages(id: String, collectionId: String): List<com.miniichat.mcp.sync.RemoteSection> =
        server(id)?.let { outline(it).listPages(collectionId) }.orEmpty()

    // ── chat tools ──

    data class ChatTool(val server: McpServerConfig, val tool: McpTool, val fnName: String)

    /** Tools offered to the model in this chat (from the cache; refreshed when empty and the server answers quickly). */
    suspend fun chatTools(projectChat: Boolean): List<ChatTool> {
        val out = mutableListOf<ChatTool>()
        for (s in _servers.value) {
            if (!s.enabled || !s.signedIn || s.api) continue
            if (s.chatScope == ChatScope.OFF || (s.chatScope == ChatScope.PROJECTS && !projectChat)) continue
            var tools = decodeTools(s.toolCache)
            if (tools.isEmpty()) {
                // wait at most 6 s; a slower answer still fills the cache for the next message
                val answer = background.async { test(s.id).getOrNull() }
                tools = withTimeoutOrNull(6_000) { answer.await() }.orEmpty()
            }
            tools.forEach { t -> out += ChatTool(s, t, (s.toolPrefix + "__" + t.name).replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)) }
        }
        return out
    }

    fun encodeTools(tools: List<McpTool>): String = buildJsonArray {
        tools.forEach { t -> add(buildJsonObject {
            put("name", t.name); put("description", t.description.take(1500)); t.title?.let { put("title", it) }
            put("inputSchema", t.inputSchema); put("readOnly", t.readOnly); put("destructive", t.destructive)
        }) }
    }.toString()

    fun decodeTools(s: String): List<McpTool> = runCatching {
        McpJson.parseToJsonElement(s) as kotlinx.serialization.json.JsonArray
    }.getOrNull().orEmpty().mapNotNull { e ->
        val o = e.jsonObject
        McpTool(
            name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
            title = o["title"]?.jsonPrimitive?.contentOrNull,
            description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            inputSchema = (o["inputSchema"] as? JsonObject) ?: JsonObject(emptyMap()),
            readOnly = o["readOnly"]?.jsonPrimitive?.contentOrNull == "true",
            destructive = o["destructive"]?.jsonPrimitive?.contentOrNull == "true"
        )
    }
}
