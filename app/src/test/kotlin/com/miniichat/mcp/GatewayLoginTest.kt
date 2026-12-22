package com.miniichat.mcp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** A server behind an Authentik-like login, over real HTTP. */
class GatewayLoginTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val seen = CopyOnWriteArrayList<String>()
    private var interceptHeader = false

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { ex ->
            seen += ex.requestMethod + " " + ex.requestURI.path
            val auth = ex.requestHeaders.getFirst("Authorization")
            val loggedIn = ex.requestHeaders.getFirst("Cookie") == "authentik_proxy_ab=S"
            val path = ex.requestURI.path
            fun send(code: Int, body: String, type: String = "application/json") {
                ex.responseHeaders.add("Content-Type", type)
                val b = body.toByteArray(); ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
            when {
                path.startsWith("/outpost.goauthentik.io") -> send(404, "not found", "text/html")
                !loggedIn && interceptHeader && auth != null ->
                    send(401, "<p>Due to 'Receive header authentication' being set, no redirect is performed.</p>", "text/html")
                !loggedIn -> { ex.responseHeaders.add("Location", "$base/outpost.goauthentik.io/start?rd=x"); send(302, "") }
                path == "/old" -> { ex.responseHeaders.add("Location", "/api/auth/organization/list"); send(307, "") }
                auth != "Bearer KEY" -> send(401, "{\"error\":\"invalid_token\"}")
                else -> send(200, "[{\"id\":\"w1\"}]")
            }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun transport(cookies: String?) = OkHttpTransport(gatewayCookies = { GatewayLogin.sessionCookies(cookies) })
    private fun kaneo(cookies: String?, key: String = "KEY") =
        RestToolCaller(McpKind.KANEO, base, transport(cookies)) { mapOf("Authorization" to "Bearer $key") }

    private fun assertLoginNeeded(block: suspend () -> Unit) = runBlocking {
        try { block() } catch (e: McpGatewayLogin) { return@runBlocking }
        fail("expected McpGatewayLogin")
    }

    @Test fun redirectToLoginIsRecognisedAndNotFollowed() {
        assertLoginNeeded { kaneo(null).check() }
        assertEquals(listOf("GET /api/auth/organization/list"), seen)
    }

    @Test fun mcpAndOAuthReportTheLoginToo() {
        assertLoginNeeded { McpClient("$base/api/mcp", transport(null)).listTools() }
        assertLoginNeeded { McpOAuth.begin(transport(null), "$base/api/mcp") }
        assertFalse(seen.any { it.contains("outpost") })
    }

    @Test fun rejectedAuthorizationHeaderIsTheLoginNotTheKey() {
        interceptHeader = true
        assertLoginNeeded { kaneo(null).check() }
    }

    @Test fun loginSessionGetsThrough() = runBlocking {
        assertEquals("1 workspaces", kaneo("kaneo.session=web; authentik_proxy_ab=S").check())
    }

    @Test fun wrongKeyIsNotMistakenForTheLogin() = runBlocking {
        try { kaneo("authentik_proxy_ab=S", "BAD").check(); fail() }
        catch (e: McpAuthRequired) { assertFalse(e is McpGatewayLogin) }
    }

    @Test fun redirectOnTheSameHostIsFollowed() = runBlocking {
        val r = transport("authentik_proxy_ab=S").request("GET", "$base/old", mapOf("Authorization" to "Bearer KEY"))
        assertEquals(200, r.code)
    }

    @Test fun onlyTheLoginCookieIsSent() {
        assertEquals("authentik_proxy_ab=S; _gate=b", GatewayLogin.sessionCookies("accessToken=x; authentik_proxy_ab=S; __Secure-better-auth.session_token=t; _gate=b"))
        assertTrue(GatewayLogin.sameDomain("wiki.firma.de", "outline.firma.de"))
        assertFalse(GatewayLogin.sameDomain("wiki.firma.de", "wiki.other.de"))
        assertFalse(GatewayLogin.sameDomain("10.0.0.1", "10.1.0.1"))
        assertNull(GatewayLogin.sessionCookies("accessToken=x"))
        assertNull(GatewayLogin.sessionCookies(null))
        assertTrue(GatewayLogin.isLoginRedirect("kaneo.firma.de", "auth.firma.de", "/application/o/authorize/"))
        assertFalse(GatewayLogin.isLoginRedirect("kaneo.firma.de", "kaneo.firma.de", "/api/mcp"))
    }
}
