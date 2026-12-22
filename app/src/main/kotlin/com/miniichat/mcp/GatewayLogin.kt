package com.miniichat.mcp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Company login in front of the servers (Authentik proxy provider / forward auth). The browser gets
 * through with a session cookie; the app gets one by letting the user log in once in a WebView
 * (ui/GatewayLoginDialog.kt) and then sends that cookie along. Pure Kotlin, so it runs in JVM tests.
 */
object GatewayLogin {
    private const val OUTPOST = "/outpost.goauthentik.io"

    /** Pages of the login itself, also when they are served on the app's own host. */
    fun isLoginPath(path: String?): Boolean = path.orEmpty().startsWith(OUTPOST)

    /** A redirect to the login: to Authentik's start page, or away from the server altogether. */
    fun isLoginRedirect(fromHost: String, toHost: String, toPath: String): Boolean =
        isLoginPath(toPath) || !fromHost.equals(toHost, ignoreCase = true)

    /** Authentik answers 401 instead of redirecting when a request carries an Authorization header. */
    fun isRejection(body: String): Boolean = body.contains("Receive header authentication", ignoreCase = true)

    /**
     * The login session from a cookie string. Its name depends on the gateway (authentik_proxy_…, _oauth2_proxy,
     * a name of the company's own), so everything goes along except the web sessions of Outline and Kaneo
     * themselves: those would mix with the API key.
     */
    fun sessionCookies(all: String?): String? = all?.split(';')?.map { it.trim() }
        ?.filter { it.contains('=') && !isServiceCookie(it.substringBefore('=')) }?.joinToString("; ")?.takeIf { it.isNotEmpty() }

    private fun isServiceCookie(name: String): Boolean =
        name in setOf("accessToken", "csrfToken", "lastSignedIn", "sessions") ||
            name.contains("better-auth", ignoreCase = true) || name.startsWith("kaneo", ignoreCase = true)

    /** Both hosts under the same domain (wiki.firma.de, outline.firma.de): the API key may follow a move. */
    fun sameDomain(a: String, b: String): Boolean {
        // public suffix list: under co.uk or duckdns.org the next label is what belongs to one owner
        fun domain(h: String) = "https://$h/".toHttpUrlOrNull()?.topPrivateDomain()
        return a.equals(b, true) || domain(a).let { it != null && it == domain(b) }
    }
}
