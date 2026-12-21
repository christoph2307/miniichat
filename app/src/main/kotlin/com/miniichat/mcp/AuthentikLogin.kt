package com.miniichat.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

/**
 * Logs in to an Authentik proxy in front of a server with username and password, without a web page
 * and without any setting on the Authentik side: the app walks the same way a browser does.
 *
 *  1. The server redirects to Authentik's outpost (`/outpost.goauthentik.io/start`) and on to the
 *     authorize page, which sends the unknown visitor to the login flow (`/if/flow/<slug>/`).
 *  2. That flow is answered through Authentik's flow executor API (`/api/v3/flows/executor/<slug>/`),
 *     stage by stage: identification, password, one-time code, login, consent. Authentik's own LDAP
 *     outpost logs users in the same way.
 *  3. The flow sends back to the authorize page, which hands a code to the outpost's callback on the
 *     server; the outpost answers with its session cookie (`authentik_proxy_…`).
 *
 * Where the login ends says little: a proxy set up for a whole domain may end on Authentik's own home
 * page instead of the server. So the test is always a request to the server itself: once it gets past
 * the proxy, the login worked.
 *
 * That cookie is what a browser holds; it is returned and then sent with every request. Pure Kotlin
 * with OkHttp, so it runs in JVM tests.
 */
object AuthentikLogin {
    /** The login did not work; [message] says at which step and why. */
    open class Failed(message: String) : Exception(message)

    /** Authentik asks for a one-time code (2FA): ask the user and log in again with it. */
    class NeedsCode : Failed("Authentik asks for a one-time code (2FA).")

    private const val MAX_HOPS = 30
    private const val MAX_STAGES = 12
    private val FLOW_PAGE = Regex("^(.*)/if/flow/([^/]+)/?$") // Authentik may live under a path
    private val JSON = "application/json".toMediaType()

    /** Cookies (`authentik_proxy_…`) that make [serverUrl] let requests through. */
    suspend fun login(base: OkHttpClient, serverUrl: String, user: String, password: String, code: String? = null): List<Cookie> =
        withContext(Dispatchers.IO) {
            val jar = MemoryJar()
            val http = base.newBuilder().cookieJar(jar).followRedirects(false).followSslRedirects(false).build()
            val server = serverUrl.toHttpUrl()
            // the server's start page: every path behind the proxy leads to the same login,
            // and the start page comes back as a page, not as an API error
            val start: HttpUrl = server.newBuilder().encodedPath("/").query(null).build()
            var current = start
            var sawLogin = false
            var restarted = false
            val loginHosts = mutableSetOf<String>()
            repeat(MAX_HOPS) {
                FLOW_PAGE.find(current.encodedPath)?.let { m ->
                    sawLogin = true
                    loginHosts += current.host
                    val to = runFlow(http, jar, current, m.groupValues[1], m.groupValues[2], current.encodedQuery.orEmpty(), user, password, code)
                    current = current.resolve(to) ?: throw Failed("Authentik sent an unusable address after the login: $to")
                    return@repeat
                }
                val req = Request.Builder().url(current).header("Accept", "text/html,application/json").get().build()
                val next: HttpUrl = http.newCall(req).execute().use { r ->
                    val loc = r.header("Location")
                    if (r.code in 300..399 && loc != null) return@use current.resolve(loc)
                        ?: throw Failed("Bad redirect from ${current.host}${current.encodedPath}: $loc")
                    // the end of the way, wherever that is: does the server let us through now?
                    val got = jar.proxyCookies(server)
                    if (got.isNotEmpty() && passes(http, server)) return@withContext got
                    // logged in to Authentik but sent elsewhere (its home page): go to the server once more,
                    // Authentik knows the user now and hands out the session without asking
                    if (sawLogin && r.isSuccessful && !restarted) { restarted = true; return@use start }
                    val at = "${current.host}${current.encodedPath}"
                    throw Failed(when {
                        !r.isSuccessful -> "HTTP ${r.code} from $at" +
                            (r.body?.string()?.trim()?.take(200)?.takeIf { it.isNotEmpty() }?.let { ": $it" } ?: "")
                        current.host.equals(server.host, true) ->
                            if (sawLogin) "The login went through, but ${server.host} still asks for it."
                            else "No Authentik login in front of ${server.host}: the server answered by itself (HTTP ${r.code})."
                        jar.proxyCookies(current).isNotEmpty() && current.host !in loginHosts ->
                            "The login worked for ${current.host}, but this connection uses ${server.host}. " +
                                "Change the address of the connection to ${current.host}."
                        else -> "The login ended at $at, and ${server.host} still asks for it."
                    })
                }
                if (GatewayLogin.isLoginPath(next.encodedPath) || !next.host.equals(server.host, true)) sawLogin = true
                current = next
            }
            throw Failed("Too many redirects while logging in to ${server.host}.")
        }

    /** Does a request to [server] get past the proxy? Any answer of the server itself counts, also "no API key". */
    private fun passes(http: OkHttpClient, server: HttpUrl): Boolean =
        http.newCall(Request.Builder().url(server).header("Accept", "application/json").get().build()).execute().use { r ->
            val to = r.header("Location")?.takeIf { r.code in 300..399 }?.let { server.resolve(it) }
            if (to != null) !GatewayLogin.isLoginRedirect(server.host, to.host, to.encodedPath)
            else !(r.code == 401 && GatewayLogin.isRejection(r.body?.string().orEmpty()))
        }

    /** Answers one Authentik flow; returns where the flow sends the browser next. */
    private fun runFlow(http: OkHttpClient, jar: MemoryJar, page: HttpUrl, prefix: String, slug: String, query: String,
                        user: String, password: String, code: String?): String {
        val origin = page.newBuilder().encodedPath("/").query(null).build().toString().trimEnd('/')
        val api = "$origin$prefix/api/v3/flows/executor/${enc(slug)}/?query=${enc(query)}"
        // the flow page itself hands out the CSRF cookie the API wants once the user is known (consent)
        runCatching { http.newCall(Request.Builder().url(page).header("Accept", "text/html").get().build()).execute().close() }
        var challenge = call(http, jar, api, origin, page, null)
        repeat(MAX_STAGES) {
            val component = challenge.s("component")
            errors(challenge)?.let { throw Failed(it) }
            val body: JsonObject = when (component) {
                "xak-flow-redirect" -> return challenge.s("to").ifEmpty { "/" }
                "ak-stage-access-denied" -> throw Failed("Authentik refused the login: " +
                    challenge.s("error_message").ifEmpty { "access denied" })
                "ak-stage-identification" -> buildJsonObject {
                    put("component", component); put("uid_field", user); put("password", password)
                }
                "ak-stage-password" -> buildJsonObject { put("component", component); put("password", password) }
                "ak-stage-user-login" -> buildJsonObject { put("component", component); put("remember_me", true) }
                "ak-stage-consent" -> buildJsonObject { put("component", component); put("token", challenge.s("token")) }
                "ak-stage-authenticator-validate" -> {
                    if (code.isNullOrBlank()) throw NeedsCode()
                    val device = (challenge["device_challenges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        .firstOrNull { it.s("device_class") in setOf("totp", "static", "email", "sms") }
                        ?: throw Failed("Authentik only offers 2FA the app cannot answer (security key or push): use the login window.")
                    buildJsonObject {
                        put("component", component); put("code", code.trim()); put("selected_challenge", device)
                    }
                }
                else -> throw Failed("Authentik asks for a step the app cannot answer ($component): use the login window.")
            }
            challenge = call(http, jar, api, origin, page, body)
        }
        throw Failed("The Authentik login has more steps than expected.")
    }

    /** GET or POST to the flow executor; follows its redirect back to itself. */
    private fun call(http: OkHttpClient, jar: MemoryJar, api: String, origin: String, page: HttpUrl, body: JsonObject?): JsonObject {
        var url = api.toHttpUrl()
        var payload = body
        repeat(4) {
            val b = Request.Builder().url(url).header("Accept", "application/json")
                .header("Referer", page.toString()).header("Origin", origin)
            // Django's CSRF check for the API: the token from Authentik's CSRF cookie, sent back as a header
            jar.value(url, "authentik_csrf")?.let { b.header("X-authentik-CSRF", it) }
            if (payload != null) b.post(payload.toString().toRequestBody(JSON)) else b.get()
            http.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val loc = r.header("Location")
                if (r.code in 300..399 && loc != null) {
                    url = url.resolve(loc) ?: throw Failed("Bad redirect from the Authentik API: $loc")
                    payload = null
                    return@repeat
                }
                val parsed = runCatching { McpJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
                if (!r.isSuccessful && parsed?.containsKey("component") != true)
                    throw Failed("The Authentik API answered HTTP ${r.code}: " + text.replace(Regex("\\s+"), " ").take(200))
                return parsed ?: throw Failed("The Authentik API gave no readable answer (HTTP ${r.code}).")
            }
        }
        throw Failed("The Authentik API kept redirecting.")
    }

    /** Wrong password and the like: the messages Authentik shows under the fields. */
    private fun errors(challenge: JsonObject): String? {
        val errs = challenge["response_errors"] as? JsonObject ?: return null
        return errs.values.flatMap { (it as? JsonArray).orEmpty() }
            .mapNotNull { (it as? JsonObject)?.s("string")?.takeIf { s -> s.isNotBlank() } }
            .firstOrNull()?.let { "Authentik: $it" }
    }

    private fun JsonObject.s(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Cookies by host, like a browser keeps them for the length of the login. */
    private class MemoryJar : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { c -> this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path } }
            this.cookies += cookies.filter { it.expiresAt > System.currentTimeMillis() }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        fun value(url: HttpUrl, name: String): String? = loadForRequest(url).firstOrNull { it.name == name }?.value
        fun proxyCookies(url: HttpUrl): List<Cookie> = loadForRequest(url).filter { it.name.startsWith("authentik_proxy_") }
    }
}
