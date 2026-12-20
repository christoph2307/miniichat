package com.miniichat.mail

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NtlmTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Test fun md4Vectors() {   // RFC 1320
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", Ntlm.md4(ByteArray(0)).hex())
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", Ntlm.md4("abc".toByteArray()).hex())
        assertEquals("e33b4ddc9c38f2199c3e7b164fcc0536",
            Ntlm.md4("12345678901234567890123456789012345678901234567890123456789012345678901234567890".toByteArray()).hex())
    }

    @Test fun ntlmV2SpecVectors() {   // MS-NLMP 4.2.4
        val ntowf = Ntlm.ntowfV2("User", "Domain", "Password")
        assertEquals("0c868a403bfd7a93a3001ef22ef02e3f", ntowf.hex())
        val info = hex("02000c0044006f006d00610069006e00" + "01000c00530065007200760065007200" + "00000000")
        val c = Ntlm.Challenge(0, hex("0123456789abcdef"), info)
        val (nt, lm) = Ntlm.responses(ntowf, c, hex("aaaaaaaaaaaaaaaa"), 0L)
        assertEquals("68cd0ab851e51c96aabc927bebef6a1c", nt.copyOfRange(0, 16).hex())
        assertEquals("86c35097ac9cec102554764a57cccc19aaaaaaaaaaaaaaaa", lm.hex())
    }

    @Test fun messagesRoundTrip() {
        val t1 = Ntlm.type1()
        assertEquals("NTLMSSP", String(t1, 0, 7))
        // a type 2 message with target info containing a timestamp
        val info = hex("02000c0044006f006d00610069006e00" + "0700080000000000000000aa" + "00000000")
        val t2 = ByteArray(48 + info.size)
        "NTLMSSP\u0000".toByteArray().copyInto(t2)
        t2[8] = 2; t2[20] = 0x01; t2[21] = 0x02
        hex("0123456789abcdef").copyInto(t2, 24)
        t2[40] = info.size.toByte(); t2[42] = info.size.toByte(); t2[44] = 48
        info.copyInto(t2, 48)
        val c = Ntlm.parseType2(t2)
        assertArrayEquals(hex("0123456789abcdef"), c.serverChallenge)
        assertEquals(0xaa00000000000000uL.toLong(), c.timestamp)
        val t3 = Ntlm.type3(c, "FIRMA\\max", "geheim", clientChallenge = hex("aaaaaaaaaaaaaaaa"))
        assertEquals(3, t3[8].toInt())
        // LM response is zeros when the server sent a timestamp
        val lmLen = t3[12].toInt(); val lmOff = (t3[16].toInt() and 0xff) or ((t3[17].toInt() and 0xff) shl 8)
        assertEquals(24, lmLen)
        assertArrayEquals(ByteArray(24), t3.copyOfRange(lmOff, lmOff + 24))
        val domLen = t3[28].toInt(); val domOff = (t3[32].toInt() and 0xff)
        assertEquals("FIRMA", String(t3, domOff, domLen, Charsets.UTF_16LE))
        assertEquals("" to "max@firma.de", Ntlm.splitUser("max@firma.de"))
    }

    @Test fun handshake() {
        val t1 = Ntlm.nextAuthorization(listOf("Negotiate", "NTLM"), null, "FIRMA\\max", "pw")!!
        assertEquals("NTLM", t1.substringBefore(' '))
        assertEquals(1, Ntlm.decode(t1.substringAfter(' '))[8].toInt())
        // only Negotiate offered: NTLM token inside Negotiate
        assertEquals("Negotiate", Ntlm.nextAuthorization(listOf("Negotiate"), null, "u", "p")!!.substringBefore(' '))
        // challenge → type 3
        val t2 = ByteArray(48); "NTLMSSP\u0000".toByteArray().copyInto(t2); t2[8] = 2
        val t3 = Ntlm.nextAuthorization(listOf("NTLM " + Ntlm.encode(t2)), t1, "FIRMA\\max", "pw")!!
        assertEquals(3, Ntlm.decode(t3.substringAfter(' '))[8].toInt())
        // rejected after type 3
        assertEquals(null, Ntlm.nextAuthorization(listOf("NTLM"), t3, "FIRMA\\max", "pw"))
        // Kerberos token instead of NTLM challenge → give up
        assertEquals(null, Ntlm.nextAuthorization(listOf("Negotiate YIIBcw=="), "Negotiate x", "u", "p"))
        // Basic once
        assertEquals("Basic dTpw", Ntlm.nextAuthorization(listOf("Basic realm=\"x\""), null, "u", "p"))
        assertEquals(null, Ntlm.nextAuthorization(listOf("Basic realm=\"x\""), "Basic dTpw", "u", "p"))
    }
}
