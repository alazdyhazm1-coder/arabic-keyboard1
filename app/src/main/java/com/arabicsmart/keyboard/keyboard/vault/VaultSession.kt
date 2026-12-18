package com.arabicsmart.keyboard.vault

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.KeyWrapper
import java.io.Closeable
import java.security.SecureRandom
import java.security.MessageDigest

/**
 * جلسة خزنة مفتوحة: VMK في الذاكرة فقط. ليست Singleton عامًا؛ يملكها من فتحها ويغلقها صراحةً.
 * عند [close] يُمسح المفتاح بأفضل جهد (لا ضمان على نسخ JVM الأخرى). كل عملية على جلسة مغلقة
 * تُرفض بـSESSION_CLOSED. لا تُعرَض VMK خارج هذه الحزمة؛ تُقدَّم [keyWrapper] متوافقة مع A1.
 */
class VaultSession internal constructor(
    private var vmk: ByteArray?,
    val vaultId: ByteArray
) : Closeable {

    /** هوية مبهمة فريدة لعمر هذه الجلسة؛ لا تشير إلى مفاتيحها أو تحتفظ بالجلسة نفسها. */
    internal val accessIdentity: Any = Any()

    @get:Synchronized
    val isOpen: Boolean get() = vmk != null

    /** ينفّذ اعتمادًا حساسًا بينما إغلاق الجلسة ينتظر؛ إما أن يسبق الاعتماد القفل أو يُرفض بعده. */
    @Synchronized
    internal fun <T> withOpen(block: () -> T): T {
        if (vmk == null) {
            throw VaultException(VaultError.SESSION_CLOSED, "session closed")
        }

        return block()
    }

    @Synchronized
    internal fun <T> withVmk(block: (ByteArray) -> T): T {
        val key = vmk ?: throw VaultException(VaultError.SESSION_CLOSED, "session closed")

        return block(key)
    }

    /**
     * مقارنة هوية الخزنة ومادة VMK داخل الجلسة. تُنسخ المادتان مؤقتًا تحت قفل كل جلسة على حدة
     * ثم تُمحى النسختان؛ لا نحتفظ بقفلي الجلستين معًا كي لا يحدث deadlock عند المقارنة المتعاكسة.
     * تُجرى المقارنتان constant-time ولا يخرج VMK من هذا الكائن.
     */
    internal fun sameMaterialAs(other: VaultSession): Boolean {
        val sameVault = MessageDigest.isEqual(vaultId, other.vaultId)
        val left = withVmk { it.copyOf() }
        val right = try {
            other.withVmk { it.copyOf() }
        } catch (error: Exception) {
            left.fill(0)
            throw error
        }
        return try {
            val sameKey = MessageDigest.isEqual(left, right)
            sameVault && sameKey
        } finally {
            left.fill(0)
            right.fill(0)
        }
    }

    /** مغلِّف مفاتيح ملفات (A1) يستخدم VMK الجلسة ويفشل بعد إغلاقها. */
    fun keyWrapper(): KeyWrapper = SessionKeyWrapper(this)

    @Synchronized
    override fun close() {
        vmk?.fill(0)
        vmk = null
    }
}

private class SessionKeyWrapper(
    private val session: VaultSession,
    private val random: SecureRandom = SecureRandom()
) : KeyWrapper {

    override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
        require(fileKey.size == AesGcm.KEY_BYTES) { "file key must be 32 bytes" }

        val nonce = ByteArray(AesGcm.NONCE_BYTES)
        random.nextBytes(nonce)

        return session.withVmk { vmk ->
            nonce + AesGcm.seal(vmk, nonce, aad, fileKey, 0, fileKey.size)
        }
    }

    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (wrapped.size != KeyWrapper.WRAPPED_BYTES) {
            throw CryptoException("invalid wrapped key")
        }

        val nonce = wrapped.copyOfRange(0, AesGcm.NONCE_BYTES)

        val key = session.withVmk { vmk ->
            AesGcm.open(vmk, nonce, aad, wrapped, AesGcm.NONCE_BYTES, wrapped.size - AesGcm.NONCE_BYTES)
        }

        if (key.size != AesGcm.KEY_BYTES) {
            key.fill(0)
            throw CryptoException("invalid wrapped key")
        }

        return key
    }
}
