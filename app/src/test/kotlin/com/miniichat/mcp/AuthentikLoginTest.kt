package com.miniichat.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder

/**
 * A server behind an Authentik proxy, over real HTTP. 127.0.0.1 plays the server with its outpost,
 * "localhost" plays Authentik: two hosts, so cookies stay apart as they do for real.
 */
class AuthentikLoginTest {
    private lateinit var http: HttpServer
    private var port = 0
    private val server get() = "http://127.0.0.1:$port"
    private val authentik get() = "http://localhost:$port"
    private var twoFactor = false
    private var proxy = true
    private var csrfMissing = false
    /** The proxy covers the whole domain: after the callback it ends on Authentik's home page. */
    private var endsAtHome = false
    /** The login flow forgets where the user came from. */
    private var forgetsNext = false
    /** The proxy never accepts its own session. */
    private var neverAccepts = false
    /** Another gateway than Authentik's own proxy: its session cookie has its own name. */
    private var gate = "authentik_proxy_ab"

    @Before fun start() {
        http = HttpServer.create(InetSocketAddress(0), 0)
        port = http.address.port
        http.createContext("/") { ex -> runCatching { handle(ex) }.onFailure { send(ex, 500, it.toString()) } }
        http.start()
    }

    @After fun stop() = http.stop(0)

    private fun cookie(ex: HttpExchange, name: String): String? = ex.requestHeaders["Cookie"].orEmpty()
        .flatMap { it.split(";") }.map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

    private fun send(ex: HttpExchange, code: Int, body: String = "", location: String? = null, cookies: List<String> = emptyList()) {
        location?.let { ex.responseHeaders.add("Location", it) }
        cookies.forEach { ex.responseHeaders.add("Set-Cookie", "$it; Path=/") }
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
    }

    private fun handle(ex: HttpExchange) {
        val host = ex.requestHeaders.getFirst("Host").substringBefore(':')
        val path = ex.requestURI.path
        val query = ex.requestURI.rawQuery.orEmpty()
        if (host == "127.0.0.2") send(ex, 302, location = "$server/") // another name for the same server
        else if (host == "127.0.0.1") when {
            path == "/outpost.goauthentik.io/start" ->
                send(ex, 302, location = "$authentik/application/o/authorize/?client_id=x&state=st")
            path == "/outpost.goauthentik.io/callback" ->
                if (query.contains("code=C") && query.contains("state=st"))
                    send(ex, 302, location = if (endsAtHome) "$authentik/if/user/" else "/", cookies = listOf("$gate=S; HttpOnly", "accessToken=web"))
                else send(ex, 400, "bad callback")
            !proxy || (cookie(ex, gate) == "S" && !neverAccepts) ->
                if (path == "/api/auth.info") send(ex, 401, """{"ok":false,"error":"authentication_required"}""") else send(ex, 200, "<html>Kaneo</html>")
            else -> send(ex, 302, location = "/outpost.goauthentik.io/start?rd=%2F")
        } else when {
            path == "/application/o/authorize/" ->
                if (cookie(ex, "authentik_session") == "LOGGED")
                    send(ex, 302, location = "$server/outpost.goauthentik.io/callback?code=C&state=st")
                else send(ex, 302, location = "/flows/-/default/authentication/?next=%2Fapplication%2Fo%2Fauthorize%2F%3Fclient_id%3Dx%26state%3Dst")
            path == "/flows/-/default/authentication/" -> send(ex, 302, location = "/if/flow/default-authentication-flow/?$query")
            path == "/if/flow/default-authentication-flow/" ->
                send(ex, 200, "<html>flow</html>", cookies = if (csrfMissing) emptyList() else listOf("authentik_csrf=T", "authentik_session=ANON"))
            path == "/api/v3/flows/executor/default-authentication-flow/" -> executor(ex, query)
            path == "/if/user/" -> send(ex, 200, "<html>My applications</html>")
            else -> send(ex, 404, "nope")
        }
    }

    private fun executor(ex: HttpExchange, query: String) {
        // query=<the flow page's query>, which holds next=<where to go after the login>
        val flowQuery = URLDecoder.decode(query.substringAfter("query="), "UTF-8")
        val next = URLDecoder.decode(flowQuery.substringAfter("next="), "UTF-8")
        if (ex.requestMethod == "GET") { send(ex, 200, """{"component":"ak-stage-identification"}"""); return }
        if (ex.requestHeaders.getFirst("X-authentik-CSRF") != "T") { send(ex, 403, """{"detail":"CSRF Failed"}"""); return }
        val body = McpJson.parseToJsonElement(ex.requestBody.readBytes().decodeToString())
        val login = """{"component":"ak-stage-user-login"}"""
        when (body.str("component")) {
            "ak-stage-identification" ->
                if (body.str("uid_field") == "anna") send(ex, 200, """{"component":"ak-stage-password"}""")
                else send(ex, 200, """{"component":"ak-stage-identification","response_errors":{"uid_field":[{"string":"Unknown user","code":"invalid"}]}}""")
            "ak-stage-password" ->
                if (body.str("password") != "pw")
                    send(ex, 200, """{"component":"ak-stage-password","response_errors":{"password":[{"string":"Invalid password","code":"invalid"}]}}""")
                else if (twoFactor)
                    send(ex, 200, """{"component":"ak-stage-authenticator-validate","device_challenges":[{"device_class":"webauthn","device_uid":"9","challenge":{}},{"device_class":"totp","device_uid":"1","challenge":{}}]}""")
                else send(ex, 200, login)
            "ak-stage-authenticator-validate" ->
                if (body.str("code") == "123456" && body.obj("selected_challenge").str("device_class") == "totp") send(ex, 200, login)
                else send(ex, 200, """{"component":"ak-stage-authenticator-validate","response_errors":{"code":[{"string":"Invalid Token","code":"invalid"}]}}""")
            "ak-stage-user-login" -> send(ex, 200, """{"component":"xak-flow-redirect","to":${kotlinx.serialization.json.JsonPrimitive(if (forgetsNext) "/if/user/" else next)}}""",
                cookies = listOf("authentik_session=LOGGED"))
            else -> send(ex, 400, "unexpected")
        }
    }

    // ── tests ──

    private fun login(code: String? = null) = runBlocking {
        AuthentikLogin.login(OkHttpClient(), "$server/api/mcp", "anna", "pw", code).cookies
    }

    @Test fun logsInWithoutAPage() {
        val cookies = login()
        assertEquals(listOf("authentik_proxy_ab" to "S"), cookies.map { it.name to it.value })
    }

    @Test fun wrongPasswordSaysSo() {
        try { runBlocking { AuthentikLogin.login(OkHttpClient(), server, "anna", "nope") }; fail() }
        catch (e: AuthentikLogin.Failed) { assertTrue(e.message, e.message!!.contains("Invalid password")) }
    }

    @Test fun oneTimeCodeIsAskedForThenUsed() {
        twoFactor = true
        try { login(); fail() } catch (e: AuthentikLogin.NeedsCode) { }
        assertEquals("S", login("123456").single().value)
    }

    @Test fun noProxyInFront() {
        proxy = false
        try { login(); fail() } catch (e: AuthentikLogin.Failed) { assertTrue(e.message, e.message!!.contains("No company login")) }
    }

    @Test fun csrfRejectionIsReported() {
        csrfMissing = true
        try { login(); fail() } catch (e: AuthentikLogin.Failed) { assertTrue(e.message, e.message!!.contains("403")) }
    }

    @Test fun endingOnAuthentiksHomePageStillCounts() {
        endsAtHome = true
        assertEquals("S", login().single().value)
    }

    @Test fun goesBackToTheServerWhenTheFlowForgotIt() {
        forgetsNext = true
        assertEquals("S", login().single().value)
    }

    @Test fun aSessionTheServerRefusesIsNoSuccess() {
        endsAtHome = true; neverAccepts = true
        try { login(); fail() } catch (e: AuthentikLogin.Failed) { assertTrue(e.message, e.message!!.contains("still turns the app away") && e.message!!.contains("authentik_proxy_ab")) }
    }

    @Test fun otherAddressOfTheSameServerIsNamed() {
        val r = runBlocking { AuthentikLogin.login(OkHttpClient(), "http://127.0.0.2:$port/mcp", "anna", "pw") }
        assertEquals(server, r.origin)
        assertEquals("S", r.cookies.single().value)
    }

    @Test fun anyCookieNameOfTheGatewayWorks() {
        gate = "_company_gate"
        assertEquals(listOf("_company_gate" to "S"), login().map { it.name to it.value })
    }

    @Test fun movedAddressNeedsNoPassword() {
        val r = runBlocking { AuthentikLogin.login(OkHttpClient(), "http://127.0.0.2:$port/mcp", "", "",
            known = { if (it.startsWith(server)) "$gate=S" else null }) }
        assertEquals(server, r.origin)
    }

    @Test fun withoutPasswordTheLoginIsAskedFor() {
        try { runBlocking { AuthentikLogin.login(OkHttpClient(), "$server/mcp", "", "") }; fail() } catch (e: AuthentikLogin.NeedsLogin) { }
    }

    @Test fun webWindowOnTheOtherAddressIsRecognised() {
        fun u(s: String) = s.toHttpUrl()
        val blocked = u("http://127.0.0.2:$port/mcp")
        assertEquals(server, AuthentikLogin.probe(OkHttpClient(), blocked, u("$server/home")) { "$gate=S" }.origin)
        // Authentik's own page is not the server
        assertEquals(null, AuthentikLogin.probe(OkHttpClient(), blocked, u("$authentik/if/user/")) { "$gate=S" }.origin)
    }
}
