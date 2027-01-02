package io.github.vipemee.hopmap.mls

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Sealed key seal/unseal round-trip — the format must stay identical to the one
 * expected by the webapp (src/decrypt.js + test/seal-format.test.js in the vipemee/hopmap-viewer repo):
 * "FNDMKEY1" || salt(16) || iv(12) || AES-256-GCM, PBKDF2-HMAC-SHA256 600,000 iterations.
 */
class SealedKeyTest {

    @Test
    fun `seal then unseal returns the initial state`() {
        val state = "FICTIONAL-MLS-STATE".toByteArray(Charsets.UTF_8)
        val sealed = SealedKey.seal(state, "my-secret-passphrase")
        // magic + salt + iv at the start
        assertEquals("FNDMKEY1", String(sealed.copyOfRange(0, 8), Charsets.US_ASCII))
        assertArrayEquals(state, SealedKey.unseal(sealed, "my-secret-passphrase"))
    }

    @Test
    fun `wrong passphrase fails`() {
        val sealed = SealedKey.seal(byteArrayOf(1, 2, 3), "good-passphrase")
        assertThrows(Exception::class.java) {
            SealedKey.unseal(sealed, "wrong-passphrase")
        }
    }

    // ---- version 2: the vectors of docs/SEAL-V2.md section 5 (the viewer checks the same) ----

    private val v2Pass = "4OHi4-Tl5ufo6err7O3u7_Dx8vP09fb3-Pn6-_z9_v8"
    private val v2Dev = "00112233445566778899aabbccddeeff"
    private val v2Salt = ByteArray(16) { it.toByte() }
    private val v2Iv = ByteArray(12) { (0xa0 + it).toByte() }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun v2(name: String, gen: Long, plain: String) = SealedKey.sealV2(plain.toByteArray(), v2Pass, name, v2Dev, gen, v2Salt, v2Iv)

    @Test
    fun `version 2 gives the bytes of the contract`() {
        val base = v2("keystore.sealed.viewer", 1798700000000, """{"v":2,"kind":"hopmap-trace","filtered":[]}""")
        assertEquals(
            "464e444d4b455932000001a2cadfe300000102030405060708090a0b0c0d0e0fa0a1a2a3a4a5a6a7a8a9aaabef36cb54ae12fa2f1d3313f35ecf3662234ef2d9a912165fd5f25530972f4f6305c40ab2ed7fc488b15381efbcd3a8ef80f449f532c4ba6f4f5d4d",
            hex(base),
        )
        val days = v2("days/2026-12.sealed", 1798700000001, """{"v":1}""")
        assertEquals("464e444d4b455932000001a2cadfe301000102030405060708090a0b0c0d0e0fa0a1a2a3a4a5a6a7a8a9aaab225804619af8f55fe4f9554692e7c8abc0e938556b8a6a", hex(days))
        val (gen, plain) = SealedKey.openV2(days, v2Pass, "days/2026-12.sealed", v2Dev)
        assertEquals(1798700000001, gen)
        assertEquals("""{"v":1}""", String(plain))
        assertEquals(listOf(2, 1, 0, 0), listOf(days, SealedKey.seal(ByteArray(1), "x"), ByteArray(3), ByteArray(60)).map { SealedKey.versionOf(it) })
    }

    @Test
    fun `version 2 opens only as itself`() {
        val f = v2("days/2026-12.sealed", 7, "x")
        fun refused(sealed: ByteArray = f, pass: String = v2Pass, name: String = "days/2026-12.sealed", dev: String = v2Dev) =
            assertThrows(Exception::class.java) { SealedKey.openV2(sealed, pass, name, dev) }
        refused(name = "days/2026-11.sealed")
        refused(dev = "f".repeat(32))
        refused(pass = "A".repeat(43))
        refused(sealed = f.copyOf().also { it[15] = 8 }) // another generation written over it
        refused(sealed = f.copyOf().also { it[7] = '1'.code.toByte() })
        assertThrows(Exception::class.java) { SealedKey.unseal(f, v2Pass) }
    }

    @Test
    fun `version 2 refuses a typed passphrase`() {
        for (p in listOf("correct horse battery staple", "A".repeat(42), "A".repeat(42) + " "))
            assertThrows(Exception::class.java) { SealedKey.sealV2(ByteArray(1), p, "n", v2Dev, 1) }
    }

    @Test
    fun `two successive seals differ (random salt and iv)`() {
        val a = SealedKey.seal(byteArrayOf(1, 2, 3), "phrase")
        val b = SealedKey.seal(byteArrayOf(1, 2, 3), "phrase")
        assert(a.contentEquals(b).not())
    }
}
