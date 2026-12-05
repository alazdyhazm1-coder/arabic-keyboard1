package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.AttemptStorage
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.HmacKey
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultStore
import com.arabicsmart.keyboard.vault.WallClock
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** بديل JCE لمفتاح HMAC في Keystore (للاختبارات البرمجية فقط؛ لا يثبت سلوك Keystore). */
class SoftHmacKey(private val missingError: VaultError = VaultError.PEPPER_MISSING) : HmacKey {

    private var key: ByteArray? = null

    override fun exists(): Boolean = key != null

    override fun create() {
        check(key == null) { "already exists" }

        key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    }

    /** يحاكي فقد المفتاح من Keystore. */
    fun lose() {
        key = null
    }

    override fun hmac(data: ByteArray): ByteArray {
        val k = key ?: throw VaultException(missingError, "missing")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(k, "HmacSHA256"))

        return mac.doFinal(data)
    }
}

/** بديل برمجي لمُشفِّر غلاف الجهاز؛ [failure] يحاكي AUTH_REQUIRED/KEY_INVALIDATED/KEY_MISSING. */
class SoftDeviceCipher(private val key: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) :
    EnvelopeCipher {

    var failure: VaultError? = null
    var opens = 0
        private set

    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray {
        failure?.let { throw VaultException(it) }

        return AesGcmEnvelopeCipher(key).seal(aad, plain)
    }

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
        opens++
        failure?.let { throw VaultException(it) }

        return AesGcmEnvelopeCipher(key).open(aad, sealed)
    }
}

class MemoryVaultStore : VaultStore {

    var data: ByteArray? = null
    var failWrites = false
    var writes = 0
        private set

    override fun read(): ByteArray? = data?.copyOf()

    override fun write(data: ByteArray) {
        if (failWrites) {
            throw IOException("simulated write failure")
        }

        writes++
        this.data = data.copyOf()
    }
}

class MemoryAttemptStorage : AttemptStorage {

    var data: ByteArray? = null
    var writes = 0
        private set

    override fun read(): ByteArray? = data?.copyOf()

    override fun write(data: ByteArray) {
        writes++
        this.data = data.copyOf()
    }
}

class FakeClock(var now: Long = 1_000_000_000L) : WallClock {
    override fun nowMillis(): Long = now
}
