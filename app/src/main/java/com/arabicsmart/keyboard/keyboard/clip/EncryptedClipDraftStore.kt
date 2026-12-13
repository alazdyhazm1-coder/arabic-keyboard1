package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.EncryptedBlockByteSource
import com.arabicsmart.keyboard.crypto.EncryptedBlockFormat
import com.arabicsmart.keyboard.crypto.EncryptedBlockWriter
import com.arabicsmart.keyboard.crypto.KeyWrapper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/**
 * تخزين المسودات المشفرة. يعيد استخدام صيغة A1 وAES-GCM وKeyWrapper الحالي؛ نطاق التغليف
 * الخاص بالمسودات يمنع إعادة استعمال wrapped key الخاص بجسم مقطع خارج مجاله.
 */
class EncryptedClipDraftStore(
    root: File,
    private val random: SecureRandom = SecureRandom()
) {
    private val finalDir = File(root, "drafts_enc")
    private val tempDir = File(root, "drafts_enc_tmp")

    init {
        finalDir.mkdirs()
        tempDir.mkdirs()
    }

    private fun safeClipId(clipId: Long) = clipId.toString()
    private fun finalFile(clipId: Long) = File(finalDir, "draft_${safeClipId(clipId)}.enc")

    /**
     * يكتب نسخة مؤقتة، ويفك كامل كتلها للتحقق من GCM ومطابقة البايتات، ثم يطلب من
     * VaultManager بوابة الاعتماد لتنفيذ النقل الذري القصير. false تعني أن الجلسة لم تعد صالحة.
     */
    @Throws(IOException::class)
    fun write(
        record: ClipDraftRecord,
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        if (!finalDir.isDirectory && !finalDir.mkdirs() && !finalDir.isDirectory) {
            throw IOException("encrypted drafts directory unavailable")
        }
        if (!tempDir.isDirectory && !tempDir.mkdirs() && !tempDir.isDirectory) {
            throw IOException("encrypted drafts temp directory unavailable")
        }

        val fileId = ByteArray(EncryptedBlockFormat.FILE_ID_BYTES).also(random::nextBytes)
        val fileIdHex = fileId.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        val temp = File(tempDir, "draft_${safeClipId(record.clipId)}_${record.generation}_$fileIdHex.tmp")
        val target = finalFile(record.clipId)
        val scoped = DraftKeyWrapper(keyWrapper)

        try {
            FileOutputStream(temp).use { output ->
                EncryptedBlockWriter(scoped, random).write(
                    output,
                    record.clipId,
                    fileId,
                    record.openInputStream(),
                    record.serializedLength()
                )
                output.flush()
                output.fd.sync()
            }

            verify(temp, record, fileId, scoped)

            val committed = commitGate {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            if (!committed) throw IOException("draft commit lease expired")
        } catch (e: Exception) {
            try { temp.delete() } catch (_: Exception) { }
            if (e is IOException) throw e
            throw IOException("encrypted draft write failed", e)
        } finally {
            fileId.fill(0)
        }
    }

    fun read(clipId: Long, keyWrapper: KeyWrapper): ClipDraftRecord? {
        val file = finalFile(clipId)
        if (!file.isFile) return null
        val scoped = DraftKeyWrapper(keyWrapper)
        try {
            EncryptedBlockByteSource.open(FileByteSource(file), scoped, clipId, 1).use { source ->
                return ClipDraftRecord.read(SourceInputStream(source), clipId)
            }
        } catch (e: Exception) {
            throw IOException("encrypted draft could not be verified", e)
        }
    }

    fun delete(clipId: Long): Boolean {
        val file = finalFile(clipId)
        return !file.exists() || file.delete()
    }

    fun hasDraft(clipId: Long): Boolean = finalFile(clipId).isFile

    fun hasPendingTemps(): Boolean = tempDir.listFiles()?.any { it.isFile } == true

    fun deleteUncommittedTemps() {
        tempDir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }

    fun listFinalFiles(): List<File> = finalDir.listFiles()?.filter { it.isFile } ?: emptyList()

    private fun verify(file: File, record: ClipDraftRecord, expectedFileId: ByteArray, wrapper: KeyWrapper) {
        val header = FileByteSource(file).use { raw -> EncryptedBlockFormat.readHeader(raw) }
        if (header.clipId != record.clipId ||
            header.version != EncryptedBlockFormat.VERSION ||
            !header.fileId.contentEquals(expectedFileId) ||
            header.expectedFileSize != file.length()
        ) {
            throw CryptoException("encrypted draft identity mismatch")
        }

        EncryptedBlockByteSource.open(FileByteSource(file), wrapper, record.clipId, 1).use { decrypted ->
            record.openInputStream().use { expected ->
                SourceInputStream(decrypted).use { actual ->
                    if (!encryptedDraftStreamsEqual(expected, actual)) {
                        throw CryptoException("encrypted draft content or length mismatch")
                    }
                }
            }
        }
    }

    /** تغليف مجال خاص للمسودات قبل تمريره إلى KeyWrapper الخاص بالجلسة. */
    private class DraftKeyWrapper(private val delegate: KeyWrapper) : KeyWrapper {
        override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray =
            delegate.wrap(fileKey, DOMAIN + aad)

        override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray =
            delegate.unwrap(wrapped, DOMAIN + aad)

        companion object {
            private val DOMAIN = "ASKDRAFT-KEY-V1".toByteArray(StandardCharsets.US_ASCII)
        }
    }
}


/**
 * Compares two independent streams without assuming that a read call fills the requested range.
 * Each side is filled independently up to the buffer size or EOF. Reading the decrypted side to EOF
 * also forces EncryptedBlockByteSource to authenticate every GCM block.
 */
internal fun encryptedDraftStreamsEqual(
    expected: InputStream,
    actual: InputStream,
    bufferSize: Int = 8192
): Boolean {
    require(bufferSize > 0)
    val left = ByteArray(bufferSize)
    val right = ByteArray(bufferSize)
    try {
        while (true) {
            val leftCount = readDraftChunk(expected, left)
            val rightCount = readDraftChunk(actual, right)
            if (leftCount != rightCount) return false
            if (leftCount < 0) return true
            for (index in 0 until leftCount) {
                if (left[index] != right[index]) return false
            }
        }
    } finally {
        left.fill(0)
        right.fill(0)
    }
}

private fun readDraftChunk(input: InputStream, buffer: ByteArray): Int {
    var count = 0
    while (count < buffer.size) {
        val read = input.read(buffer, count, buffer.size - count)
        if (read < 0) return if (count == 0) -1 else count
        if (read == 0) {
            val next = input.read()
            if (next < 0) return if (count == 0) -1 else count
            buffer[count++] = next.toByte()
        } else {
            count += read
        }
    }
    return count
}
