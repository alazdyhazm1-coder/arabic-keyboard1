package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.purposeKey
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/** إسقاط مستقل ومحدود للمعاينة؛ لا يتضمن نص الجسم أو تجزئته أو بيانات DEK. */
internal data class ClipPreviewProjection(
    val preview: String,
    val previewTail: String,
    val charCount: Int
)

/**
 * preview_blob: AES-256-GCM بمفتاح مشتق من VMK لغرض clip-preview/v1.
 * يربط AAD بهوية الخزنة والمقطع وإصدار الإسقاط ومعرّف الملف الحالي.
 */
internal object ClipPreviewProjectionCodec {
    private const val FORMAT = 1
    private const val PURPOSE = "clip-preview/v1"
    private const val MAX_FIELD_BYTES = 2 * 1024 * 1024
    private val TAG = "ASKP1".toByteArray(Charsets.US_ASCII)

    private fun aad(vaultId: ByteArray, clipId: Long, fileId: ByteArray): ByteArray {
        require(vaultId.isNotEmpty())
        require(fileId.size == 16)
        val out = ByteBuffer.allocate(TAG.size + 1 + 4 + vaultId.size + 8 + 1 + 16)
            .order(ByteOrder.BIG_ENDIAN)
        out.put(TAG)
        out.put(1.toByte())
        out.putInt(vaultId.size)
        out.put(vaultId)
        out.putLong(clipId)
        out.put(FORMAT.toByte())
        out.put(fileId)
        return out.array()
    }

    fun seal(
        projection: ClipPreviewProjection,
        session: VaultSession,
        clipId: Long,
        fileId: ByteArray,
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        var previewBytes: ByteArray? = null
        var tailBytes: ByteArray? = null
        var plain: ByteArray? = null
        var key: ByteArray? = null
        var nonce: ByteArray? = null
        var vaultId: ByteArray? = null
        var associatedData: ByteArray? = null
        return try {
            val encodedPreview = projection.preview.toByteArray(Charsets.UTF_8)
            previewBytes = encodedPreview
            val encodedTail = projection.previewTail.toByteArray(Charsets.UTF_8)
            tailBytes = encodedTail
            require(encodedPreview.size <= MAX_FIELD_BYTES && encodedTail.size <= MAX_FIELD_BYTES)
            require(projection.charCount in 0..ClipLimits.MAX_CODE_POINTS)
            val plainBytes = ByteBuffer.allocate(4 + encodedPreview.size + 4 + encodedTail.size + 4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(encodedPreview.size).put(encodedPreview)
                .putInt(encodedTail.size).put(encodedTail)
                .putInt(projection.charCount)
                .array()
            plain = plainBytes
            val activeKey = session.purposeKey(PURPOSE)
            key = activeKey
            val activeNonce = ByteArray(AesGcm.NONCE_BYTES)
            nonce = activeNonce
            random.nextBytes(activeNonce)
            val activeVaultId = session.vaultId.copyOf()
            vaultId = activeVaultId
            val aadBytes = aad(activeVaultId, clipId, fileId)
            associatedData = aadBytes
            byteArrayOf(FORMAT.toByte()) + activeNonce +
                AesGcm.seal(activeKey, activeNonce, aadBytes, plainBytes, 0, plainBytes.size)
        } finally {
            previewBytes?.fill(0)
            tailBytes?.fill(0)
            plain?.fill(0)
            key?.fill(0)
            nonce?.fill(0)
            vaultId?.fill(0)
            associatedData?.fill(0)
        }
    }

    fun open(
        blob: ByteArray,
        session: VaultSession,
        clipId: Long,
        fileId: ByteArray
    ): ClipPreviewProjection {
        if (blob.size < 1 + AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES ||
            (blob[0].toInt() and 0xff) != FORMAT
        ) throw CryptoException("invalid clip preview projection")
        var key: ByteArray? = null
        var nonce: ByteArray? = null
        var vaultId: ByteArray? = null
        var associatedData: ByteArray? = null
        var plain: ByteArray? = null
        var previewBytes: ByteArray? = null
        var tailBytes: ByteArray? = null
        return try {
            val activeKey = session.purposeKey(PURPOSE)
            key = activeKey
            val activeNonce = blob.copyOfRange(1, 1 + AesGcm.NONCE_BYTES)
            nonce = activeNonce
            val activeVaultId = session.vaultId.copyOf()
            vaultId = activeVaultId
            val aadBytes = aad(activeVaultId, clipId, fileId)
            associatedData = aadBytes
            val decoded = AesGcm.open(
                activeKey, activeNonce, aadBytes, blob,
                1 + AesGcm.NONCE_BYTES, blob.size - 1 - AesGcm.NONCE_BYTES
            )
            plain = decoded
            DataInputStream(ByteArrayInputStream(decoded)).use { input ->
                val previewLength = input.readInt()
                if (previewLength !in 0..MAX_FIELD_BYTES || previewLength > input.available() - 8) {
                    throw CryptoException("invalid clip preview length")
                }
                val p = ByteArray(previewLength)
                previewBytes = p
                input.readFully(p)
                val tailLength = input.readInt()
                if (tailLength !in 0..MAX_FIELD_BYTES || tailLength > input.available() - 4) {
                    throw CryptoException("invalid clip preview tail length")
                }
                val t = ByteArray(tailLength)
                tailBytes = t
                input.readFully(t)
                val count = input.readInt()
                if (input.available() != 0 || count !in 0..ClipLimits.MAX_CODE_POINTS) {
                    throw CryptoException("invalid clip preview projection payload")
                }
                ClipPreviewProjection(
                    Utf8.decodeStrict(p, 0, p.size),
                    Utf8.decodeStrict(t, 0, t.size),
                    count
                )
            }
        } catch (_: IOException) {
            throw CryptoException("invalid clip preview projection payload")
        } finally {
            key?.fill(0)
            nonce?.fill(0)
            vaultId?.fill(0)
            associatedData?.fill(0)
            previewBytes?.fill(0)
            tailBytes?.fill(0)
            plain?.fill(0)
        }
    }
}
