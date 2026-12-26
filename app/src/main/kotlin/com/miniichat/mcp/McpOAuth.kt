package com.miniichat.mcp

import com.miniichat.util.tr
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * OAuth for MCP servers (the MCP authorization spec): protected-resource metadata → authorization-server
 * metadata → dynamic client registration → authorization code with PKCE (S256) → tokens.
 * Kaneo needs this; Outline and most others also accept a plain API key instead.
 */
object McpOAuth {
    const val REDIRECT_URI = "miniichat://oauth/callback"

    data class ServerInfo(
        val issuer: String,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val registrationEndpoint: String?,
        val scopes: List<String>,
        /** The MCP endpoint as protected resource (sent as `resource`). */
        val resource: String
    )

    data class Tokens(val accessToken: String, val refreshToken: String?, val expiresAt: Long)

    /** A started sign-in: open [url] in the browser; keep the rest until the redirect comes back. */
    data class Pending(
        val url: String, val state: String, val verifier: String, val clientId: String, val clientSecret: String?,
        val tokenEndpoint: String, val resource: String
    )

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** `resource_metadata="…"` from a 401 WWW-Authenticate header. */
    fun resourceMetadataUrl(wwwAuthenticate: String?): String? =
        wwwAuthenticate?.let { Regex("resource_metadata=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }

    suspend fun discover(http: McpHttp, mcpUrl: String, wwwAuthenticate: String? = null): ServerInfo {
        val u = URI(mcpUrl)
        val origin = "${u.scheme}://${u.authority}"
        val path = u.rawPath.orEmpty().trimEnd('/')

        val prmCandidates = listOfNotNull(
            resourceMetadataUrl(wwwAuthenticate),
            if (path.isNotEmpty()) "$origin/.well-known/oauth-protected-resource$path" else null,
            "$origin/.well-known/oauth-protected-resource"
        )
        var issuer: String? = null
        var scopes = emptyList<String>()
        var resource = mcpUrl
        for (c in prmCandidates) {
            val prm = getJson(http, c) ?: continue
            issuer = prm.arr("authorization_servers")?.firstOrNull()?.jsonPrimitive?.contentOrNull
            scopes = prm.arr("scopes_supported")?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            prm.str("resource")?.let { resource = it }
            if (issuer != null) break
        }
        val iss = (issuer ?: origin).trimEnd('/')
        val iu = URI(iss)
        val iOrigin = "${iu.scheme}://${iu.authority}"
        val iPath = iu.rawPath.orEmpty().trimEnd('/')
        val asCandidates = if (iPath.isNotEmpty()) listOf(
            "$iOrigin/.well-known/oauth-authorization-server$iPath",
            "$iOrigin/.well-known/openid-configuration$iPath",
            "$iss/.well-known/openid-configuration",
            "$iss/.well-known/oauth-authorization-server"
        ) else listOf("$iOrigin/.well-known/oauth-authorization-server", "$iOrigin/.well-known/openid-configuration")
        for (c in asCandidates) {
            val m = getJson(http, c) ?: continue
            val auth = m.str("authorization_endpoint") ?: continue
            val token = m.str("token_endpoint") ?: continue
            val s = scopes.ifEmpty { m.arr("scopes_supported")?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty() }
            return ServerInfo(m.str("issuer") ?: iss, auth, token, m.str("registration_endpoint"), s, resource)
        }
        throw McpProtocolError(tr("The server does not offer OAuth sign-in. Use an API key / token instead.", "Der Server bietet keine OAuth-Anmeldung an. Nimm stattdessen einen API-Schlüssel / Token."))
    }

    /** Dynamic client registration (RFC 7591). Returns client id and (rarely) a secret. */
    suspend fun register(http: McpHttp, info: ServerInfo, clientName: String = "MiniiChat"): Pair<String, String?> {
        val endpoint = info.registrationEndpoint
            ?: throw McpProtocolError(tr("The server has no client registration; enter a token instead.", "Der Server erlaubt keine Registrierung der App; gib stattdessen ein Token ein."))
        val body = buildJsonObject {
            put("client_name", clientName)
            putJsonArray("redirect_uris") { add(REDIRECT_URI) }
            putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
            putJsonArray("response_types") { add("code") }
            put("token_endpoint_auth_method", "none")
            put("application_type", "native")
        }.toString()
        val r = try { http.request("POST", endpoint, mapOf("Accept" to "application/json"), body, "application/json") }
            catch (e: McpAuthRequired) { throw e }
            catch (e: Exception) { throw McpUnreachable(e.message ?: tr("unreachable", "nicht erreichbar"), e) }
        if (!r.ok) throw McpProtocolError(tr("Registration failed: HTTP ${r.code} ${r.body.take(200)}", "Registrierung fehlgeschlagen: HTTP ${r.code} ${r.body.take(200)}"))
        val o = McpJson.parseToJsonElement(r.body) as JsonObject
        val id = o.str("client_id") ?: throw McpProtocolError(tr("Registration: no client_id", "Registrierung: keine client_id"))
        return id to o.str("client_secret")
    }

    fun newVerifier(random: SecureRandom = SecureRandom()): String {
        val b = ByteArray(48); random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    fun challenge(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun authorizeUrl(info: ServerInfo, clientId: String, verifier: String, state: String): String {
        val q = buildList {
            add("response_type" to "code")
            add("client_id" to clientId)
            add("redirect_uri" to REDIRECT_URI)
            add("code_challenge" to challenge(verifier))
            add("code_challenge_method" to "S256")
            add("state" to state)
            add("resource" to info.resource)
            if (info.scopes.isNotEmpty()) add("scope" to info.scopes.joinToString(" "))
        }.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        return info.authorizationEndpoint + (if (info.authorizationEndpoint.contains('?')) "&" else "?") + q
    }

    /** Everything up to the browser: discovery, registration (if needed), PKCE. */
    suspend fun begin(http: McpHttp, mcpUrl: String, wwwAuthenticate: String? = null, existingClientId: String? = null,
                      existingClientSecret: String? = null): Pending {
        val info = discover(http, mcpUrl, wwwAuthenticate)
        val (clientId, secret) = existingClientId?.takeIf { it.isNotBlank() }?.let { it to existingClientSecret?.ifBlank { null } } ?: register(http, info)
        val verifier = newVerifier()
        val state = newVerifier().take(24)
        return Pending(authorizeUrl(info, clientId, verifier, state), state, verifier, clientId, secret, info.tokenEndpoint, info.resource)
    }

    suspend fun exchange(http: McpHttp, p: Pending, code: String, now: Long = System.currentTimeMillis()): Tokens =
        tokenRequest(http, p.tokenEndpoint, listOfNotNull(
            "grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT_URI,
            "client_id" to p.clientId, "code_verifier" to p.verifier, "resource" to p.resource,
            p.clientSecret?.let { "client_secret" to it }
        ), now)

    suspend fun refresh(http: McpHttp, tokenEndpoint: String, clientId: String, refreshToken: String, resource: String,
                        clientSecret: String? = null, now: Long = System.currentTimeMillis()): Tokens =
        tokenRequest(http, tokenEndpoint, listOfNotNull(
            "grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to clientId, "resource" to resource,
            clientSecret?.takeIf { it.isNotBlank() }?.let { "client_secret" to it }
        ), now).let { if (it.refreshToken == null) it.copy(refreshToken = refreshToken) else it }

    private suspend fun tokenRequest(http: McpHttp, endpoint: String, form: List<Pair<String, String>>, now: Long): Tokens {
        val body = form.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        val r = try { http.request("POST", endpoint, mapOf("Accept" to "application/json"), body, "application/x-www-form-urlencoded") }
            catch (e: McpAuthRequired) { throw e }
            catch (e: Exception) { throw McpUnreachable(e.message ?: tr("unreachable", "nicht erreichbar"), e) }
        if (!r.ok) throw McpAuthRequired(null, tr("Sign-in failed: HTTP ${r.code} ${r.body.take(200)}", "Anmeldung fehlgeschlagen: HTTP ${r.code} ${r.body.take(200)}"))
        val o = McpJson.parseToJsonElement(r.body) as JsonObject
        val access = o.str("access_token") ?: throw McpProtocolError(tr("No access_token in answer", "Kein access_token in der Antwort"))
        val expiresIn = (o["expires_in"]?.jsonPrimitive?.longOrNull) ?: 0L
        return Tokens(access, o.str("refresh_token"), if (expiresIn > 0) now + expiresIn * 1000 else 0L)
    }

    private suspend fun getJson(http: McpHttp, url: String): JsonObject? = runCatching {
        val r = http.request("GET", url, mapOf("Accept" to "application/json"))
        if (r.ok) McpJson.parseToJsonElement(r.body) as? JsonObject else null
    }.getOrElse { if (it is McpGatewayLogin) throw it else null }
}
