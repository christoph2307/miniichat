package com.miniichat.mail

import com.miniichat.util.tr
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NTLMv2 client messages (MS-NLMP) for Exchange servers that do not offer Basic login.
 * Pure Kotlin (MD4 is implemented here, Android has no provider for it). Used with the
 * `NTLM` scheme or inside `Negotiate`, which Windows servers accept as raw NTLM tokens.
 */
object Ntlm {
    private const val UNICODE = 0x00000001
    private const val REQUEST_TARGET = 0x00000004
    private const val NTLM = 0x00000200
    private const val ALWAYS_SIGN = 0x00008000
    private const val EXTENDED_SESSION = 0x00080000
    private const val TARGET_INFO = 0x00800000
    private const val N128 = 0x20000000
    private const val N56 = 0x80000000.toInt()
    const val FLAGS = UNICODE or REQUEST_TARGET or NTLM or ALWAYS_SIGN or EXTENDED_SESSION or TARGET_INFO or N128 or N56
    private val SIGNATURE = "NTLMSSP\u0000".toByteArray(Charsets.US_ASCII)

    data class Challenge(val flags: Int, val serverChallenge: ByteArray, val targetInfo: ByteArray) {
        /** MsvAvTimestamp from the target info (Windows FILETIME), null when absent. */
        val timestamp: Long? get() {
            var i = 0
            while (i + 4 <= targetInfo.size) {
                val id = u16(targetInfo, i); val len = u16(targetInfo, i + 2)
                if (id == 0) break
                if (id == 7 && len == 8 && i + 12 <= targetInfo.size) return i64(targetInfo, i + 4)
                i += 4 + len
            }
            return null
        }
    }

    /** "DOMAIN\user" → (DOMAIN, user); "user@firma.de" stays one name with an empty domain. */
    fun splitUser(login: String): Pair<String, String> {
        val i = login.indexOf('\\')
        return if (i > 0) login.substring(0, i) to login.substring(i + 1) else "" to login
    }

    fun type1(): ByteArray {
        val b = ByteArray(32)
        SIGNATURE.copyInto(b, 0)
        put32(b, 8, 1)
        put32(b, 12, FLAGS)
        return b   // empty domain / workstation buffers
    }

    fun parseType2(msg: ByteArray): Challenge {
        require(msg.size >= 32 && msg.copyOfRange(0, 8).contentEquals(SIGNATURE) && i32(msg, 8) == 2) { tr("Not an NTLM challenge", "Keine NTLM-Anfrage") }
        val flags = i32(msg, 20)
        val challenge = msg.copyOfRange(24, 32)
        val info = if (msg.size >= 48) {
            val len = u16(msg, 40); val off = i32(msg, 44)
            if (len > 0 && off >= 0 && off + len <= msg.size) msg.copyOfRange(off, off + len) else ByteArray(0)
        } else ByteArray(0)
        return Challenge(flags, challenge, info)
    }

    fun ntowfV2(user: String, domain: String, password: String): ByteArray =
        hmacMd5(md4(password.toByteArray(Charsets.UTF_16LE)), (user.uppercase() + domain).toByteArray(Charsets.UTF_16LE))

    /** NTLMv2 response = NTProofStr + temp; also returns the LMv2 response. */
    fun responses(ntowf: ByteArray, c: Challenge, clientChallenge: ByteArray, time: Long): Pair<ByteArray, ByteArray> {
        val temp = ByteArray(28 + c.targetInfo.size + 4)
        temp[0] = 1; temp[1] = 1
        put64(temp, 8, time)
        clientChallenge.copyInto(temp, 16)
        c.targetInfo.copyInto(temp, 28)
        val proof = hmacMd5(ntowf, c.serverChallenge + temp)
        val lm = hmacMd5(ntowf, c.serverChallenge + clientChallenge) + clientChallenge
        return (proof + temp) to lm
    }

    fun type3(
        c: Challenge, login: String, password: String, workstation: String = "MINIICHAT",
        clientChallenge: ByteArray = ByteArray(8).also { SecureRandom().nextBytes(it) },
        now: Long = System.currentTimeMillis()
    ): ByteArray {
        val (domain, user) = splitUser(login)
        val serverTime = c.timestamp
        val time = serverTime ?: ((now + 11_644_473_600_000L) * 10_000L)
        val (nt, lmv2) = responses(ntowfV2(user, domain, password), c, clientChallenge, time)
        // with a server timestamp the LM response must be zeros (MS-NLMP 3.1.5.1.2)
        val lm = if (serverTime != null) ByteArray(24) else lmv2
        val d = domain.toByteArray(Charsets.UTF_16LE)
        val u = user.toByteArray(Charsets.UTF_16LE)
        val w = workstation.toByteArray(Charsets.UTF_16LE)
        val head = 64
        val out = ByteArray(head + d.size + u.size + w.size + lm.size + nt.size)
        SIGNATURE.copyInto(out, 0)
        put32(out, 8, 3)
        var off = head
        fun buf(at: Int, data: ByteArray) { put16(out, at, data.size); put16(out, at + 2, data.size); put32(out, at + 4, off); data.copyInto(out, off); off += data.size }
        // payload order: domain, user, workstation, LM, NT
        val dAt = 28; val uAt = 36; val wAt = 44; val lmAt = 12; val ntAt = 20
        buf(dAt, d); buf(uAt, u); buf(wAt, w); buf(lmAt, lm); buf(ntAt, nt)
        put16(out, 52, 0); put16(out, 54, 0); put32(out, 56, off)   // no session key
        put32(out, 60, (FLAGS and c.flags) or UNICODE or NTLM)
        return out
    }

    /**
     * The next Authorization header for a 401 answer: Basic, or the NTLM handshake (also inside
     * Negotiate). [challenges] are the WWW-Authenticate values, [prior] the header of the request
     * that got the 401. Null = give up (wrong password, or the server only accepts Kerberos).
     */
    fun nextAuthorization(challenges: List<String>, prior: String?, login: String, password: String): String? {
        fun offered(scheme: String) = challenges.firstOrNull { it.trim().startsWith(scheme, ignoreCase = true) }
        val ntlm = offered("NTLM") ?: offered("Negotiate")
        if (ntlm != null) {
            val scheme = ntlm.trim().substringBefore(' ')
            val token = ntlm.trim().substringAfter(' ', "").trim()
            if (token.isEmpty()) {
                // a bare challenge after we already answered = rejected
                return if (prior != null) null else "$scheme ${encode(type1())}"
            }
            val type2 = runCatching { parseType2(decode(token)) }.getOrNull() ?: return null   // Kerberos token, not NTLM
            if (prior != null && !prior.startsWith(scheme, ignoreCase = true)) return null
            return "$scheme ${encode(type3(type2, login, password))}"
        }
        if (offered("Basic") != null && prior == null) {
            return "Basic " + encode("$login:$password".toByteArray(Charsets.UTF_8))
        }
        return null
    }

    /** Why a login failed, from the server's last WWW-Authenticate values. */
    fun describeFailure(challenges: List<String>): String = when {
        challenges.isEmpty() -> tr("Login failed", "Anmeldung fehlgeschlagen")
        challenges.any { it.startsWith("NTLM", true) || it.startsWith("Basic", true) } -> tr("Login failed (check DOMAIN\\user and password)", "Anmeldung fehlgeschlagen (DOMÄNE\\Benutzer und Passwort prüfen)")
        challenges.all { it.startsWith("Negotiate", true) || it.startsWith("Kerberos", true) } ->
            tr("Login failed: the server accepts only Kerberos (NTLM is disabled); a domain-joined device or the company's Outlook app is needed", "Anmeldung fehlgeschlagen: Der Server akzeptiert nur Kerberos (NTLM ist abgeschaltet); nötig ist ein Gerät in der Domäne oder die Outlook-App der Firma")
        else -> tr("Login failed (server offers: ", "Anmeldung fehlgeschlagen (Server bietet an: ") + challenges.joinToString { it.substringBefore(' ') } + ")"
    }

    fun encode(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun decode(s: String): ByteArray = Base64.getDecoder().decode(s.trim())

    // ── crypto ──

    fun hmacMd5(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacMD5").apply { init(SecretKeySpec(key, "HmacMD5")) }.doFinal(data)

    /** RFC 1320. */
    fun md4(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8
        val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
        val msg = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(msg); msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[msg.size - 8 + i] = (bitLen ushr (8 * i)).toByte()
        var a = 0x67452301; var b = 0xefcdab89.toInt(); var c = 0x98badcfe.toInt(); var d = 0x10325476
        val x = IntArray(16)
        for (blk in msg.indices step 64) {
            for (i in 0 until 16) x[i] = i32(msg, blk + i * 4)
            val aa = a; val bb = b; val cc = c; val dd = d
            fun f(x: Int, y: Int, z: Int) = (x and y) or (x.inv() and z)
            fun g(x: Int, y: Int, z: Int) = (x and y) or (x and z) or (y and z)
            fun h(x: Int, y: Int, z: Int) = x xor y xor z
            for (i in 0 until 16) {
                val s = intArrayOf(3, 7, 11, 19)[i % 4]
                when (i % 4) {
                    0 -> a = Integer.rotateLeft(a + f(b, c, d) + x[i], s)
                    1 -> d = Integer.rotateLeft(d + f(a, b, c) + x[i], s)
                    2 -> c = Integer.rotateLeft(c + f(d, a, b) + x[i], s)
                    else -> b = Integer.rotateLeft(b + f(c, d, a) + x[i], s)
                }
            }
            for (i in 0 until 16) {
                val k = (i % 4) * 4 + i / 4
                val s = intArrayOf(3, 5, 9, 13)[i % 4]
                val t = x[k] + 0x5A827999
                when (i % 4) {
                    0 -> a = Integer.rotateLeft(a + g(b, c, d) + t, s)
                    1 -> d = Integer.rotateLeft(d + g(a, b, c) + t, s)
                    2 -> c = Integer.rotateLeft(c + g(d, a, b) + t, s)
                    else -> b = Integer.rotateLeft(b + g(c, d, a) + t, s)
                }
            }
            val order = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
            for (i in 0 until 16) {
                val s = intArrayOf(3, 9, 11, 15)[i % 4]
                val t = x[order[i]] + 0x6ED9EBA1
                when (i % 4) {
                    0 -> a = Integer.rotateLeft(a + h(b, c, d) + t, s)
                    1 -> d = Integer.rotateLeft(d + h(a, b, c) + t, s)
                    2 -> c = Integer.rotateLeft(c + h(d, a, b) + t, s)
                    else -> b = Integer.rotateLeft(b + h(c, d, a) + t, s)
                }
            }
            a += aa; b += bb; c += cc; d += dd
        }
        val out = ByteArray(16)
        put32(out, 0, a); put32(out, 4, b); put32(out, 8, c); put32(out, 12, d)
        return out
    }

    // ── little-endian helpers ──
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v ushr 8).toByte() }
    private fun put32(b: ByteArray, o: Int, v: Int) { for (i in 0 until 4) b[o + i] = (v ushr (8 * i)).toByte() }
    private fun put64(b: ByteArray, o: Int, v: Long) { for (i in 0 until 8) b[o + i] = (v ushr (8 * i)).toByte() }
    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun i32(b: ByteArray, o: Int) = (0 until 4).fold(0) { acc, i -> acc or ((b[o + i].toInt() and 0xff) shl (8 * i)) }
    private fun i64(b: ByteArray, o: Int) = (0 until 8).fold(0L) { acc, i -> acc or ((b[o + i].toLong() and 0xff) shl (8 * i)) }
}
