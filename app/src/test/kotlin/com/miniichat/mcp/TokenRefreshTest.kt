package com.miniichat.mcp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections

class TokenRefreshTest {
    /** Two connections at once: one refresh (with the client secret), both use the new token. */
    @Test fun refreshHappensOnce() = runBlocking {
        val refreshes = Collections.synchronizedList(mutableListOf<String>())
        val auth = Collections.synchronizedList(mutableListOf<String?>())
        val http = object : McpHttp {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse {
                if (url.endsWith("/token")) {
                    refreshes += body.orEmpty(); delay(100)
                    return HttpResponse(200, emptyMap(), """{"access_token":"new","refresh_token":"r2","expires_in":3600}""")
                }
                auth += headers["Authorization"]
                return HttpResponse(500, emptyMap(), "")
            }
        }
        var stored = McpServerConfig(id = "s", name = "s", url = "https://x.firma.de/mcp", auth = McpAuthType.OAUTH,
            oauthAccessToken = "old", oauthRefreshToken = "r1", oauthExpiresAt = 1, oauthClientId = "c", oauthClientSecret = "geheim",
            oauthTokenEndpoint = "https://x.firma.de/token")
        val lock = Mutex()
        val old = stored
        (1..2).map {
            async(Dispatchers.Default) {
                runCatching { McpConnection(old, http, { stored = stored.withTokensOf(it) }, { stored }, lock).client.callOk("t", kotlinx.serialization.json.JsonObject(emptyMap())) }
            }
        }.awaitAll()
        assertEquals(1, refreshes.size)
        assertTrue(refreshes.single().contains("client_secret=geheim"))
        assertEquals("r2", stored.oauthRefreshToken)
        assertEquals(setOf<String?>("Bearer new"), auth.toSet())
    }

    @Test fun domainsOfDifferentOwners() {
        assertFalse(GatewayLogin.sameDomain("wiki.firma.co.uk", "wiki.other.co.uk"))
        assertTrue(GatewayLogin.sameDomain("wiki.firma.co.uk", "auth.firma.co.uk"))
        assertFalse(GatewayLogin.sameDomain("me.duckdns.org", "you.duckdns.org"))
        assertTrue(GatewayLogin.sameDomain("wiki.firma.local", "auth.firma.local"))
    }

    @Test fun timeoutEndsASilentRequest() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        server.createContext("/") { Thread.sleep(5_000) }
        server.start()
        try {
            val t = System.currentTimeMillis()
            assertNull(withTimeoutOrNull(300) { OkHttpTransport().request("GET", "http://127.0.0.1:${server.address.port}/", emptyMap()) })
            assertTrue(System.currentTimeMillis() - t < 2_000)
        } finally { server.stop(0) }
    }
}
