package com.miniichat.mcp

/**
 * Company login in front of the servers (Authentik proxy provider / forward auth). The browser gets
 * through with a session cookie; the app gets one by letting the user log in once in a WebView
 * (ui/GatewayLoginDialog.kt) and then sends that cookie along. Pure Kotlin, so it runs in JVM tests.
 */
object GatewayLogin {
    private const val OUTPOST = "/outpost.goauthentik.io"
    private const val COOKIE = "authentik_proxy_"

    /** Pages of the login itself, also when they are served on the app's own host. */
    fun isLoginPath(path: String?): Boolean = path.orEmpty().startsWith(OUTPOST)

    /** A redirect to the login: to Authentik's start page, or away from the server altogether. */
    fun isLoginRedirect(fromHost: String, toHost: String, toPath: String): Boolean =
        isLoginPath(toPath) || !fromHost.equals(toHost, ignoreCase = true)

    /** Authentik answers 401 instead of redirecting when a request carries an Authorization header. */
    fun isRejection(body: String): Boolean = body.contains("Receive header authentication", ignoreCase = true)

    /**
     * Only the login session from a cookie string. The WebView also holds the cookies of Kaneo and
     * Outline themselves; sending those would mix the web session with the API key.
     */
    fun sessionCookies(all: String?): String? = all?.split(';')?.map { it.trim() }
        ?.filter { it.startsWith(COOKIE) }?.joinToString("; ")?.takeIf { it.isNotEmpty() }
}
