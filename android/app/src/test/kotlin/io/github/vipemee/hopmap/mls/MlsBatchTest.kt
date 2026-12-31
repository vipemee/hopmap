package io.github.vipemee.hopmap.mls

import io.github.vipemee.pond.MlsKmpEngine
import io.github.vipemee.pond.MlsStateNotSavedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** CR-I1 with CR-B5: one save per batch, and no message key is ever used twice. The other member decrypts: a key used twice does not open. */
class MlsBatchTest {
    private val aliceId = "aa".repeat(16)
    private val bobId = "bb".repeat(16)

    private var disk: ByteArray? = null
    private var saves = 0
    private var full = false
    private val states = MlsBatch { if (full) throw IllegalStateException("disk full"); disk = it; saves++ }
    private val alice = MlsKmpEngine(persister = states::persist)
    private val bob = MlsKmpEngine()

    init {
        alice.createGroup("cd".repeat(16), aliceId)
        bob.joinGroup(alice.addMember(bob.prepareJoin(bobId)).welcome)
        saves = 0
    }

    private fun MlsKmpEngine.say(s: String) = encryptApplicationMessage(s.toByteArray())
    private fun hears(m: ByteArray) = String(bob.decryptApplicationMessage(m))

    /** The app is stopped and starts again from what is on the disk. */
    private fun restarted() = MlsKmpEngine(persister = states::persist).also { it.importState(disk!!) }

    @Test fun `one save for a batch, before anyone gets it`() {
        val sent = states.batch(alice) { (1..5).map { alice.say("m$it") }.also { assertEquals("nothing is saved inside", 0, saves) } }
        assertEquals(1, saves)
        assertTrue(disk!!.contentEquals(alice.exportState()))
        alice.say("alone")
        assertEquals("outside a batch: at once", 2, saves)
        assertEquals("m1", hears(sent[0]))
        assertEquals("a batch with nothing in it", 2, states.batch(alice) { saves })
    }

    @Test fun `stopped between the save and the upload, the next messages have new keys`() {
        val sent = states.batch(alice) { (1..3).map { alice.say("m$it") } }
        val next = restarted().say("after the restart")
        assertEquals(listOf("m1", "m2", "m3", "after the restart"), (sent + next).map { hears(it) })
    }

    @Test fun `stopped inside a batch, nothing left the phone and the keys are free`() {
        runCatching { states.batch(alice) { alice.say("lost"); error("stopped") } }
        assertEquals(0, saves)
        assertEquals("again", hears(restarted().say("again")))
    }

    @Test fun `a state that cannot be saved gives no messages`() {
        full = true
        assertThrows(MlsStateNotSavedException::class.java) { states.batch(alice) { alice.say("a"); alice.say("b") } }
        assertThrows(MlsStateNotSavedException::class.java) { alice.say("c") }
        full = false
        // Still running: the keys of the dropped messages stay used, and are saved with the next one.
        val m = states.batch(alice) { alice.say("d") }
        assertEquals("d", hears(m))
        assertEquals("e", hears(restarted().say("e")))
    }

    @Test fun `another thread that encrypts during a batch saves the keys of both`() {
        val inside = CountDownLatch(1)
        val other = CountDownLatch(1)
        lateinit var batch: List<ByteArray>
        val t = thread {
            batch = states.batch(alice) {
                val first = alice.say("batch 1")
                inside.countDown()
                other.await()
                listOf(first, alice.say("batch 2"))
            }
        }
        inside.await()
        val single = alice.say("single")
        assertEquals("the single one may leave now", 1, saves)
        assertEquals("not used again after a stop here", "restart", hears(restarted().say("restart")))
        other.countDown()
        t.join()
        assertEquals("the single one, the restarted phone, the batch", 3, saves)
        assertTrue(disk!!.contentEquals(alice.exportState()))
        assertEquals(listOf("batch 1", "single"), listOf(batch[0], single).map { hears(it) })
    }
}
