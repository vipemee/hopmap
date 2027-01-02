package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.mls.SealedKey
import org.json.JSONObject
import java.security.MessageDigest

/**
 * CR-X3 (docs/SEAL-V2.md): how the files for the paired desktop viewer are sealed now. Taken once per upload step, so that one step never
 * mixes two versions. [version] 1 until the viewer of this pairing said that it reads 2.
 */
class ViewerSeal(
    val passphrase: String, private val deviceId: String, val version: Int,
    /** Gives the generation of the next file; it is on disk before this returns, and it throws when it is not. */
    private val nextGen: () -> Long,
) {
    /** [name]: the path in the device folder, for example `days/2026-12.sealed`. */
    fun seal(name: String, plaintext: ByteArray): ByteArray =
        if (version >= V2) SealedKey.sealV2(plaintext, passphrase, name, deviceId, nextGen()) else SealedKey.seal(plaintext, passphrase)

    /**
     * What the phone remembers for ONE pairing. [pairing] names the pairing without its secret: a value that belongs to another passphrase
     * counts for nothing, so a new pairing and an unpairing start again at version 1 even if the app is stopped halfway.
     */
    class State(
        val pairing: String, val version: Int = 1, val gen: Long = 0L,
        /** Seal version of the base on the server. */
        val baseVersion: Int = 1,
    ) {
        fun toJson(): String = JSONObject().put("p", pairing).put("v", version).put("gen", gen).put("base", baseVersion).toString()
        fun with(version: Int = this.version, gen: Long = this.gen, baseVersion: Int = this.baseVersion) = State(pairing, version, gen, baseVersion)
    }

    companion object {
        const val V2 = 2

        fun pairingOf(passphrase: String): String =
            MessageDigest.getInstance("SHA-256").digest("HopMap-viewer-pairing|$passphrase".toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }

        /** The stored state when it belongs to [passphrase], else that of a new pairing. */
        fun stateFor(stored: String?, passphrase: String): State {
            val mine = pairingOf(passphrase)
            if (stored == null) return State(mine)
            return try {
                val o = JSONObject(stored)
                if (o.getString("p") != mine) State(mine) else State(mine, o.optInt("v", 1).coerceIn(1, V2), o.optLong("gen"), o.optInt("base", 1))
            } catch (e: Exception) { State(mine) }
        }

        /** Never lower than the clock, never twice the same, also when the clock is set back. */
        fun nextGen(last: Long, nowMs: Long): Long = maxOf(last + 1, nowMs)

        /** The state after the viewer declared [declared] ("highest version it reads"); never back to 1. */
        fun declared(s: State, declared: Int, passphrase: String): State =
            if (declared >= V2 && s.version < V2 && SealedKey.isPairingPassphrase(passphrase)) s.with(version = V2) else s
    }
}
