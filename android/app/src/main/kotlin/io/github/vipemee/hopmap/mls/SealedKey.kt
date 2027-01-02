package io.github.vipemee.hopmap.mls

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * "Sealed" decryption key (Nextcloud E2E model): the solo group's MLS state is
 * encrypted with a key derived from a passphrase chosen by the user, then published
 * in the WebDAV folder (`HopMap/solo/keystore.sealed`). The passphrase is never transmitted
 * or stored: it is re-entered on each device (e.g. the local webapp on PC).
 *
 * Format (identical in the browser, see src/decrypt.js in the vipemee/hopmap-viewer repo):
 * ```
 * "FNDMKEY1" (8 bytes) || salt (16) || iv (12) || ciphertext AES-256-GCM (tag en suffixe)
 * key = PBKDF2-HMAC-SHA256(passphrase, salt, 600,000 iterations, 32 bytes)
 * ```
 * NEVER use the WebDAV app password as the passphrase: it transits on the
 * server (Basic header) and could be tested offline against the sealed key.
 */
object SealedKey {

    private const val MAGIC = "FNDMKEY1"
    private const val ITERATIONS = 600_000
    private const val KEY_LEN_BITS = 256
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    /** Seals the MLS state with the passphrase. */
    fun seal(state: ByteArray, passphrase: String): ByteArray {
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(state)
        val buf = ByteArray(MAGIC.length + SALT_LEN + IV_LEN + ct.size)
        var o = 0
        MAGIC.toByteArray(Charsets.US_ASCII).also { System.arraycopy(it, 0, buf, o, it.size); o += it.size }
        System.arraycopy(salt, 0, buf, o, SALT_LEN); o += SALT_LEN
        System.arraycopy(iv, 0, buf, o, IV_LEN); o += IV_LEN
        System.arraycopy(ct, 0, buf, o, ct.size)
        return buf
    }

    /** Opens a sealed key (test/local) — throws if the passphrase is wrong. */
    fun unseal(sealed: ByteArray, passphrase: String): ByteArray {
        require(sealed.size > MAGIC.length + SALT_LEN + IV_LEN) { "sealed key too short" }
        require(String(sealed.copyOfRange(0, MAGIC.length), Charsets.US_ASCII) == MAGIC) { "unknown magic" }
        val salt = sealed.copyOfRange(MAGIC.length, MAGIC.length + SALT_LEN)
        val iv = sealed.copyOfRange(MAGIC.length + SALT_LEN, MAGIC.length + SALT_LEN + IV_LEN)
        val ct = sealed.copyOfRange(MAGIC.length + SALT_LEN + IV_LEN, sealed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_LEN_BITS)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(skf.generateSecret(spec).encoded, "AES")
    }

    // ---- version 2 (CR-X3, docs/SEAL-V2.md) ------------------------------------------------------------------

    private const val MAGIC2 = "FNDMKEY2"
    private const val GEN_LEN = 8
    private val PAIRING_PASSPHRASE = Regex("[A-Za-z0-9_-]{43}")

    /** True for the random passphrase of pairing v2 (base64url of 32 bytes): the only one version 2 may be used with. */
    fun isPairingPassphrase(p: String): Boolean = PAIRING_PASSPHRASE.matches(p)

    /**
     * Version 2: no slow key derivation (the passphrase is 256 random bits), and the file is bound to its [name] (path in the
     * device folder), to the phone ([deviceId]) and to its generation [gen], which only grows: the reader refuses an older copy.
     */
    fun sealV2(
        plaintext: ByteArray, passphrase: String, name: String, deviceId: String, gen: Long,
        salt: ByteArray = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }, iv: ByteArray = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) },
    ): ByteArray {
        require(isPairingPassphrase(passphrase)) { "seal v2 needs the random passphrase of a pairing" }
        require(salt.size == SALT_LEN && iv.size == IV_LEN)
        val head = MAGIC2.toByteArray(Charsets.US_ASCII) + java.nio.ByteBuffer.allocate(GEN_LEN).putLong(gen).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyV2(passphrase, salt, name, deviceId), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(head + idV2(name, deviceId))
        return head + salt + iv + cipher.doFinal(plaintext)
    }

    /** Opens a version 2 file: its generation and content. Throws when it is not this file of this phone for this passphrase. */
    fun openV2(sealed: ByteArray, passphrase: String, name: String, deviceId: String): Pair<Long, ByteArray> {
        val headLen = MAGIC2.length + GEN_LEN
        val start = headLen + SALT_LEN + IV_LEN
        require(sealed.size > start && versionOf(sealed) == 2) { "not a version 2 file" }
        val salt = sealed.copyOfRange(headLen, headLen + SALT_LEN)
        val iv = sealed.copyOfRange(headLen + SALT_LEN, start)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyV2(passphrase, salt, name, deviceId), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(sealed.copyOfRange(0, headLen) + idV2(name, deviceId))
        return java.nio.ByteBuffer.wrap(sealed, MAGIC2.length, GEN_LEN).long to cipher.doFinal(sealed, start, sealed.size - start)
    }

    /** 1, 2, or 0 for something else. */
    fun versionOf(sealed: ByteArray): Int =
        if (sealed.size < MAGIC.length) 0 else when (String(sealed, 0, MAGIC.length, Charsets.US_ASCII)) { MAGIC -> 1; MAGIC2 -> 2; else -> 0 }

    private fun idV2(name: String, deviceId: String) = "$name|$deviceId".toByteArray(Charsets.UTF_8)

    private fun keyV2(passphrase: String, salt: ByteArray, name: String, deviceId: String): SecretKeySpec = SecretKeySpec(
        io.github.vipemee.hopmap.sync.WatchSeal.hkdfSha256(
            passphrase.toByteArray(Charsets.UTF_8), salt, "HopMap-seal-v2|".toByteArray(Charsets.UTF_8) + idV2(name, deviceId), KEY_LEN_BITS / 8,
        ),
        "AES",
    )
}
