package com.miniichat.mcp

import com.miniichat.util.tr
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
    class NeedsCode : Failed(tr("Authentik asks for a one-time code (2FA).", "Authentik fragt nach einem Einmalcode (2FA)."))

    private const val MAX_HOPS = 30
    private const val MAX_STAGES = 12
    private val FLOW_PAGE = Regex("^(.*)/if/flow/([^/]+)/?$") // Authentik may live under a path
    private val JSON = "application/json".toMediaType()

    /** The login flow was reached, but there is no username and password to answer it with. */
    class NeedsLogin : Failed(tr("The company login asks for username and password.", "Der Firmen-Login fragt nach Benutzername und Passwort."))

    /** [origin] lets requests through with [cookies]; it differs from the asked server when that one moved. */
    data class Result(val cookies: List<Cookie>, val origin: String)

    /** [origin] is where the server lets requests through, or null; [why] tells what was tried. */
    data class Probe(val origin: String?, val why: String)

    /**
     * Gets past the login in front of [blockedUrl] (the request that was sent to the login). With an empty
     * [user] only what works without a password is tried: a moved address, or a session in [known] cookies.
     */
    suspend fun login(base: OkHttpClient, blockedUrl: String, user: String, password: String, code: String? = null,
                      known: (String) -> String? = { null }): Result =
        withContext(Dispatchers.IO) {
            val jar = MemoryJar(known)
            val http = base.newBuilder().cookieJar(jar).followRedirects(false).followSslRedirects(false).build()
            val blocked = blockedUrl.toHttpUrl()
            // first the way the blocked request was sent, then the start page: a gateway may guard only one of them,
            // and after a login that ended elsewhere the second try gets the session without asking again
            val starts = ArrayDeque(listOf(blocked, origin(blocked)).distinct())
            var current = starts.removeFirst()
            var sawLogin = false
            val trail = mutableListOf<String>()
            val loginHosts = mutableSetOf<String>()
            repeat(MAX_HOPS) {
                FLOW_PAGE.find(current.encodedPath)?.let { m ->
                    sawLogin = true
                    loginHosts += current.host
                    if (user.isBlank()) throw NeedsLogin()
                    trail += tr("login at ${current.host}", "Anmeldung bei ${current.host}")
                    val to = runFlow(http, jar, current, m.groupValues[1], m.groupValues[2], current.encodedQuery.orEmpty(), user, password, code)
                    current = current.resolve(to) ?: throw Failed(tr("Authentik sent an unusable address after the login: $to", "Authentik schickte nach der Anmeldung eine unbrauchbare Adresse: $to"))
                    return@repeat
                }
                val req = Request.Builder().url(current).header("Accept", "text/html,application/json").get().build()
                val next: HttpUrl = http.newCall(req).execute().use { r ->
                    trail += "${r.code} ${current.host}${current.encodedPath}"
                    val loc = r.header("Location")
                    if (r.code in 300..399 && loc != null) return@use current.resolve(loc)
                        ?: throw Failed(tr("Bad redirect from ${current.host}${current.encodedPath}: $loc", "Fehlerhafte Umleitung von ${current.host}${current.encodedPath}: $loc"))
                    // the end of the way, wherever that is: does the server let us through now?
                    val page = current.takeIf { it.host !in loginHosts }
                    val probe = if (sawLogin) probe(base, blocked, page) { jar.header(it) } else Probe(null, "")
                    probe.origin?.let { o -> return@withContext Result(jar.setFor(o.toHttpUrl()), o) }
                    starts.removeFirstOrNull()?.let { return@use it }
                    throw Failed((if (sawLogin) tr("The login ended, but the server still turns the app away. ${probe.why}", "Die Anmeldung ist fertig, aber der Server weist die App weiter ab. ${probe.why}")
                        else tr("No company login in front of ${blocked.host}: the server answered by itself.", "Kein Firmen-Login vor ${blocked.host}: Der Server hat selbst geantwortet.")) +
                        tr("\nWay: ", "\nWeg: ") + trail.joinToString(" → "))
                }
                if (GatewayLogin.isLoginPath(next.encodedPath) || !next.host.equals(blocked.host, true)) sawLogin = true
                current = next
            }
            throw Failed(tr("Too many redirects while logging in to ${blocked.host}.\nWay: ", "Zu viele Umleitungen beim Anmelden an ${blocked.host}.\nWeg: ") + trail.takeLast(8).joinToString(" → "))
        }

    /**
     * Where does the blocked request get through with these cookies: at its own address, or at the address of
     * [page], when the browser ended there and it is the same kind of server (Outline or Kaneo)?
     */
    fun probe(base: OkHttpClient, blocked: HttpUrl, page: HttpUrl?, cookies: (HttpUrl) -> String?): Probe {
        val http = base.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false).build()
        val refusal = refusal(http, blocked, cookies) ?: return Probe(address(blocked), "")
        if (page == null || address(page) == address(blocked)) return Probe(null, refusal)
        val moved = blocked.newBuilder().scheme(page.scheme).host(page.host).port(page.port).build()
        // never step down from https, the key goes to this address
        if (blocked.isHttps && !page.isHttps) return Probe(null, refusal)
        val there = refusal(http, moved, cookies)
        if (there == null && isService(http, moved, cookies)) return Probe(address(moved), "")
        return Probe(null, "$refusal; " + (there ?: tr("${page.host} is not Outline or Kaneo", "${page.host} ist weder Outline noch Kaneo")))
    }

    /** Null when the server itself answers (also "no API key"), otherwise what stopped the request. */
    private fun refusal(http: OkHttpClient, url: HttpUrl, cookies: (HttpUrl) -> String?): String? = send(http, url, cookies, null).use { r ->
        val to = r.header("Location")?.takeIf { r.code in 300..399 }?.let { url.resolve(it) }
        val names = cookies(url)?.split(';')?.joinToString(", ") { it.substringBefore('=').trim() } ?: tr("none", "keine")
        when {
            to != null && GatewayLogin.isLoginRedirect(url.host, to.host, to.encodedPath) ->
                tr("${url.host}${url.encodedPath} → HTTP ${r.code} to ${to.host}${to.encodedPath} (cookies: $names)", "${url.host}${url.encodedPath} → HTTP ${r.code} nach ${to.host}${to.encodedPath} (Cookies: $names)")
            r.code == 401 && GatewayLogin.isRejection(r.body?.string().orEmpty()) ->
                tr("${url.host}${url.encodedPath} → refused by the login (cookies: $names)", "${url.host}${url.encodedPath} → vom Login abgelehnt (Cookies: $names)")
            else -> null
        }
    }

    /** Outline answers auth.info with {"ok":…}, Kaneo its public config: neither is a login page's answer. */
    private fun isService(http: OkHttpClient, url: HttpUrl, cookies: (HttpUrl) -> String?): Boolean {
        fun json(path: String, body: String?): JsonObject? = runCatching {
            send(http, origin(url).newBuilder().encodedPath(path).build(), cookies, body).use { r ->
                if (r.code in 300..399 || r.code == 404) null else McpJson.parseToJsonElement(r.body?.string().orEmpty()) as? JsonObject
            }
        }.getOrNull()
        return json("/api/auth.info", "{}")?.containsKey("ok") == true || json("/api/config", null)?.isNotEmpty() == true
    }

    private fun send(http: OkHttpClient, url: HttpUrl, cookies: (HttpUrl) -> String?, body: String?): okhttp3.Response {
        val b = Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", "MiniiChat")
        cookies(url)?.let { b.header("Cookie", it) }
        if (body != null) b.post(body.toRequestBody(JSON)) else b.get()
        return http.newCall(b.build()).execute()
    }

    private fun origin(url: HttpUrl): HttpUrl = url.newBuilder().encodedPath("/").query(null).fragment(null).build()
    private fun address(url: HttpUrl): String = origin(url).toString().trimEnd('/')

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
                "ak-stage-access-denied" -> throw Failed(tr("Authentik refused the login: ", "Authentik hat die Anmeldung abgelehnt: ") +
                    challenge.s("error_message").ifEmpty { tr("access denied", "Zugriff verweigert") })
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
                        ?: throw Failed(tr("Authentik only offers 2FA the app cannot answer (security key or push): use the login window.", "Authentik bietet nur 2FA an, die die App nicht beantworten kann (Sicherheitsschlüssel oder Push): Nimm das Anmeldefenster."))
                    buildJsonObject {
                        put("component", component); put("code", code.trim()); put("selected_challenge", device)
                    }
                }
                else -> throw Failed(tr("Authentik asks for a step the app cannot answer ($component): use the login window.", "Authentik verlangt einen Schritt, den die App nicht beantworten kann ($component): Nimm das Anmeldefenster."))
            }
            challenge = call(http, jar, api, origin, page, body)
        }
        throw Failed(tr("The Authentik login has more steps than expected.", "Die Authentik-Anmeldung hat mehr Schritte als erwartet."))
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
                    url = url.resolve(loc) ?: throw Failed(tr("Bad redirect from the Authentik API: $loc", "Fehlerhafte Umleitung der Authentik-API: $loc"))
                    payload = null
                    return@repeat
                }
                val parsed = runCatching { McpJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
                if (!r.isSuccessful && parsed?.containsKey("component") != true)
                    throw Failed(tr("The Authentik API answered HTTP ${r.code}: ", "Die Authentik-API antwortete mit HTTP ${r.code}: ") + text.replace(Regex("\\s+"), " ").take(200))
                return parsed ?: throw Failed(tr("The Authentik API gave no readable answer (HTTP ${r.code}).", "Die Authentik-API gab keine lesbare Antwort (HTTP ${r.code})."))
            }
        }
        throw Failed(tr("The Authentik API kept redirecting.", "Die Authentik-API leitete immer weiter um."))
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
    private class MemoryJar(private val known: (String) -> String?) : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { c -> this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path } }
            this.cookies += cookies.filter { it.expiresAt > System.currentTimeMillis() }
        }
        /** What this login collected, plus older cookies of the app's web window it has not replaced. */
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val own = cookies.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
            val old = known(url.toString()).orEmpty().split(';').mapNotNull { Cookie.parse(url, it.trim()) }
            return own + old.filter { o -> own.none { it.name == o.name } }
        }
        fun value(url: HttpUrl, name: String): String? = loadForRequest(url).firstOrNull { it.name == name }?.value
        /** The cookies as requests of the app will carry them. */
        fun header(url: HttpUrl): String? =
            GatewayLogin.sessionCookies(loadForRequest(url).joinToString("; ") { "${it.name}=${it.value}" })
        @Synchronized fun setFor(url: HttpUrl): List<Cookie> =
            cookies.filter { it.matches(url) && GatewayLogin.sessionCookies("${it.name}=${it.value}") != null }
    }
}
