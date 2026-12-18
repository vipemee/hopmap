package io.github.vipemee.hopmap.mls

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** CR-B5: no ciphertext leaves when the MLS state could not be saved (no AES-GCM key and nonce reuse after a restart). */
class CrB5PersistTest {
    private fun id(): String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    @Test fun `an encryption whose state was not saved throws and gives no ciphertext`() {
        var failing = false
        val saved = ArrayList<ByteArray>()
        val e = MlsKmpEngine(persister = { if (failing) throw java.io.IOException("disk full") else saved += it })
        e.createGroup(id(), id())
        val ok = e.encryptApplicationMessage("a".toByteArray())
        failing = true
        assertThrows(MlsStateNotSavedException::class.java) { e.encryptApplicationMessage("b".toByteArray()) }
        failing = false
        // once the disk works again, encryption works and its state is saved first
        val n = saved.size
        val again = e.encryptApplicationMessage("c".toByteArray())
        assertEquals(n + 1, saved.size)
        assertEquals(false, ok.contentEquals(again))
    }

    @Test fun `a decryption whose receiver state was not saved still returns the message`() {
        val gid = id()
        val alice = MlsKmpEngine()
        alice.createGroup(gid, id())
        val bob = MlsKmpEngine()
        val add = alice.addMember(bob.prepareJoin(id()))
        bob.joinGroup(add.welcome)
        bob.persister = { throw java.io.IOException("disk full") }
        val ct = alice.encryptApplicationMessage("hello".toByteArray())
        assertArrayEquals("hello".toByteArray(), bob.decryptWithSender(ct).content)
    }
}
