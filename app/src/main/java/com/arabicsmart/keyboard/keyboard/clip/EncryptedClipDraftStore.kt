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
 * تخزين المسودات المشفرة. يعيد استخدام صيغة A1 وAES-GCM وKeyWrapper الحالي؛
 * نطاق التغليف الخاص بالمسودات يمنع إعادة استعمال wrapped key الخاص بجسم مقطع خارج مجاله.
 */
class EncryptedClipDraftStore(
    root: File,
    private val random: SecureRandom = SecureRandom()
) {
    private val finalDir = File(root, "drafts_enc")
    private val tempDir = File(root, "drafts_enc_tmp")
    private val recoveryDir = File(finalDir, "recovery")
    private val rejectedTempDir = File(finalDir, "rejected_temps")
    private val activeTempLock = Any()
    private val activeTemps = HashSet<String>()

    init {
        finalDir.mkdirs()
        tempDir.mkdirs()
        recoveryDir.mkdirs()
        rejectedTempDir.mkdirs()
    }

    private fun safeClipId(clipId: Long) = clipId.toString()
    private fun finalFile(clipId: Long) = File(finalDir, "draft_${safeClipId(clipId)}.enc")
    private fun recoveryRecordFile(recoveryId: Long) = File(recoveryDir, "draft_${safeClipId(recoveryId)}.enc")
    private fun recoveryRawFile(recoveryId: Long) = File(recoveryDir, "legacy_raw_${safeClipId(recoveryId)}.enc")

    /** كتابة النسخة النشطة المعتمدة. */
    @Throws(IOException::class)
    fun write(
        record: ClipDraftRecord,
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) = writeRecordTo(record, finalFile(record.clipId), "draft", keyWrapper, commitGate)

    /** كتابة نسخة استعادة مستقلة لا تستبدل المسودة الرئيسية. */
    @Throws(IOException::class)
    fun writeRecoveryRecord(
        recoveryId: Long,
        record: ClipDraftRecord,
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) = writeRecordTo(record, recoveryRecordFile(recoveryId), "draft", keyWrapper, commitGate)

    private fun writeRecordTo(
        record: ClipDraftRecord,
        target: File,
        tempPrefix: String,
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        val scoped = DraftKeyWrapper(keyWrapper)
        val fileId = ByteArray(EncryptedBlockFormat.FILE_ID_BYTES).also(random::nextBytes)
        val fileIdHex = hex(fileId)
        val temp = File(tempDir, "${tempPrefix}_${record.clipId}_${record.generation}_${fileIdHex}.tmp")
        val tempKey = canonicalKey(temp)
        registerActive(tempKey)
        try {
            ensureParents(target)
            FileOutputStream(temp).use { output ->
                record.openInputStream().use { plain ->
                    EncryptedBlockWriter(scoped, random).write(
                        output, record.clipId, fileId, plain, record.serializedLength()
                    )
                }
                output.flush()
                output.fd.sync()
            }

            verifyPayload(temp, record.clipId, fileId, scoped) { actual ->
                record.openInputStream().use { expected ->
                    if (!encryptedDraftStreamsEqual(expected, actual)) {
                        throw CryptoException("encrypted draft content or length mismatch")
                    }
                }
            }

            val committed = commitGate {
                Files.move(
                    temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            if (!committed) throw IOException("draft commit lease expired")
            verifyPayload(target, record.clipId, fileId, scoped) { actual ->
                record.openInputStream().use { expected ->
                    if (!encryptedDraftStreamsEqual(expected, actual)) {
                        throw CryptoException("committed draft verification mismatch")
                    }
                }
            }
        } catch (e: Exception) {
            try { temp.delete() } catch (_: Exception) { }
            if (e is IOException) throw e
            throw IOException("encrypted draft write failed", e)
        } finally {
            unregisterActive(tempKey)
            fileId.fill(0)
        }
    }

    /**
     * يحفظ المصدر التالف كما هو داخل ملف مشفر مستقل. لا يحوله إلى نص ولا يخصص مصفوفة بحجم المصدر.
     */
    @Throws(IOException::class)
    fun writeRawRecoveryCopy(
        recoveryId: Long,
        sourceClipId: Long,
        sourceFile: File,
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        if (!sourceFile.isFile) throw IOException("legacy recovery source missing")
        if (sourceFile.length() > MAX_RECOVERY_BYTES) throw IOException("legacy recovery source exceeds ClipLimits")
        val scoped = DraftKeyWrapper(keyWrapper)
        val fileId = ByteArray(EncryptedBlockFormat.FILE_ID_BYTES).also(random::nextBytes)
        val fileIdHex = hex(fileId)
        val temp = File(tempDir, "draft_${sourceClipId}_0_${fileIdHex}.tmp")
        val target = recoveryRawFile(recoveryId)
        val tempKey = canonicalKey(temp)
        registerActive(tempKey)
        try {
            ensureParents(target)
            val expectedLength = sourceFile.length()
            FileOutputStream(temp).use { output ->
                FileInputStream(sourceFile).use { input ->
                    EncryptedBlockWriter(scoped, random).write(
                        output, sourceClipId, fileId, input, expectedLength
                    )
                }
                output.flush()
                output.fd.sync()
            }
            verifyPayload(temp, sourceClipId, fileId, scoped) { actual ->
                FileInputStream(sourceFile).use { expected ->
                    if (!encryptedDraftStreamsEqual(expected, actual)) {
                        throw CryptoException("raw recovery verification mismatch")
                    }
                }
            }
            val committed = commitGate {
                Files.move(
                    temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            if (!committed) throw IOException("recovery commit lease expired")
            verifyPayload(target, sourceClipId, fileId, scoped) { actual ->
                FileInputStream(sourceFile).use { expected ->
                    if (!encryptedDraftStreamsEqual(expected, actual)) {
                        throw CryptoException("raw recovery read-back mismatch")
                    }
                }
            }
        } catch (e: Exception) {
            try { temp.delete() } catch (_: Exception) { }
            if (e is IOException) throw e
            throw IOException("raw recovery encryption failed", e)
        } finally {
            unregisterActive(tempKey)
            fileId.fill(0)
        }
    }

    fun read(clipId: Long, keyWrapper: KeyWrapper): ClipDraftRecord? =
        readRecordFile(finalFile(clipId), clipId, keyWrapper)

    fun readRecoveryRecord(recoveryId: Long, expectedClipId: Long, keyWrapper: KeyWrapper): ClipDraftRecord? =
        readRecordFile(recoveryRecordFile(recoveryId), expectedClipId, keyWrapper)

    private fun readRecordFile(file: File, clipId: Long, keyWrapper: KeyWrapper): ClipDraftRecord? {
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

    /** يفتح نسخة raw recovery بعد مصادقة الرأس وجميع كتل GCM أثناء القراءة حتى EOF. */
    fun openRawRecovery(recoveryId: Long, sourceClipId: Long, keyWrapper: KeyWrapper): InputStream {
        val file = recoveryRawFile(recoveryId)
        if (!file.isFile) throw IOException("raw recovery copy missing")
        val scoped = DraftKeyWrapper(keyWrapper)
        val header = FileByteSource(file).use { EncryptedBlockFormat.readHeader(it) }
        if (header.clipId != sourceClipId || header.expectedFileSize != file.length()) {
            throw CryptoException("raw recovery identity mismatch")
        }
        return SourceInputStream(EncryptedBlockByteSource.open(FileByteSource(file), scoped, sourceClipId, 1))
    }

    fun delete(clipId: Long): Boolean {
        val file = finalFile(clipId)
        return !file.exists() || file.delete()
    }

    fun hasDraft(clipId: Long): Boolean = finalFile(clipId).isFile

    /** تبقى الملفات المؤقتة الحية أو التي لم تتم مصالحتها مانعًا للقفل. */
    fun hasPendingTemps(): Boolean = tempDir.listFiles()?.any { it.isFile } == true

    /**
     * مصالحة بعد فتح الخزنة: كل temp غير مستخدم يُفحص رأسه ويُفك حتى EOF للتحقق من جميع وسوم GCM.
     * لا يُستبدل final مطلقًا؛ تنقل البيانات القابلة للتحقق إلى recovery، وغير القابلة للتحقق إلى quarantine.
     */
    @Throws(IOException::class)
    fun reconcileAbandonedTemps(
        keyWrapper: KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ): TempReconciliation {
        val files = tempDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        var recovered = 0
        var quarantined = 0
        var stillActive = 0
        val scoped = DraftKeyWrapper(keyWrapper)

        for (temp in files) {
            if (isActive(temp)) {
                stillActive++
                continue
            }

            val parsed = parseTempName(temp.name)
            val valid = if (parsed == null) false else try {
                verifyPayload(temp, parsed.clipId, parsed.fileId, scoped) { actual ->
                    drainToEnd(actual)
                }
                true
            } catch (_: Exception) {
                false
            }

            if (valid) {
                if (!recoveryDir.isDirectory && !recoveryDir.mkdirs() && !recoveryDir.isDirectory) {
                    throw IOException("draft recovery directory unavailable")
                }
                val destination = uniqueDestination(recoveryDir, temp.name + ".recovered")
                val moved = commitGate {
                    Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
                if (!moved) throw IOException("draft temp reconciliation lease expired")
                recovered++
            } else {
                // لا ننقل بايتات غير موثوقة كما هي إلى مجلد التخزين النهائي؛ نعيد تغليفها
                // بتشفير جديد ونفك النسخة للتحقق قبل إزالة المصدر المؤقت.
                val recoveryId = recoveryIdForTemp(temp)
                val sourceClipId = parsed?.clipId ?: recoveryId
                writeRawRecoveryCopy(recoveryId, sourceClipId, temp, keyWrapper, commitGate)
                if (temp.exists() && !temp.delete()) {
                    throw IOException("unverified temp source deletion failed")
                }
                quarantined++
            }
        }

        return TempReconciliation(recovered, quarantined, stillActive)
    }

    data class TempReconciliation(
        val recovered: Int,
        val quarantined: Int,
        val stillActive: Int
    )

    fun listFinalFiles(): List<File> = finalDir.listFiles()?.filter { it.isFile && it.name.endsWith(".enc") } ?: emptyList()
    fun listRecoveryFiles(): List<File> = recoveryDir.listFiles()?.filter { it.isFile && it.isFile } ?: emptyList()
    fun listRejectedTempFiles(): List<File> = rejectedTempDir.listFiles()?.filter { it.isFile } ?: emptyList()

    private data class TempName(val clipId: Long, val generation: Long, val fileId: ByteArray)

    private fun parseTempName(name: String): TempName? {
        val match = TEMP_NAME.matchEntire(name) ?: return null
        val clipId = match.groupValues[1].toLongOrNull() ?: return null
        val generation = match.groupValues[2].toLongOrNull() ?: return null
        val hex = match.groupValues[3]
        val fileId = decodeHex(hex) ?: return null
        if (generation < 0L || fileId.size != EncryptedBlockFormat.FILE_ID_BYTES) return null
        return TempName(clipId, generation, fileId)
    }

    private fun verifyPayload(
        file: File,
        expectedClipId: Long,
        expectedFileId: ByteArray?,
        wrapper: KeyWrapper,
        consume: (InputStream) -> Unit
    ) {
        val header = FileByteSource(file).use { EncryptedBlockFormat.readHeader(it) }
        if (header.clipId != expectedClipId ||
            header.version != EncryptedBlockFormat.VERSION ||
            header.expectedFileSize != file.length() ||
            (expectedFileId != null && !header.fileId.contentEquals(expectedFileId))
        ) throw CryptoException("encrypted draft identity mismatch")

        EncryptedBlockByteSource.open(FileByteSource(file), wrapper, expectedClipId, 1).use { decrypted ->
            SourceInputStream(decrypted).use(consume)
        }
    }

    private fun drainToEnd(input: InputStream) {
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
            }
        } finally {
            buffer.fill(0)
        }
    }

    private fun recoveryIdForTemp(file: File): Long {
        val identity = "${file.name}:${file.length()}".toByteArray(StandardCharsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(identity)
        val unsigned = java.nio.ByteBuffer.wrap(digest, 0, java.lang.Long.BYTES).long and Long.MAX_VALUE
        return Long.MIN_VALUE + 1L + unsigned.coerceAtMost(Long.MAX_VALUE - 1L)
    }

    private fun uniqueDestination(directory: File, name: String): File {
        val base = File(directory, name)
        if (!base.exists()) return base
        val suffix = ByteArray(8).also(random::nextBytes)
        return File(directory, name + "." + hex(suffix))
    }

    private fun ensureParents(target: File) {
        if (!target.parentFile.isDirectory && !target.parentFile.mkdirs() && !target.parentFile.isDirectory) {
            throw IOException("encrypted draft destination unavailable")
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun decodeHex(value: String): ByteArray? {
        if (value.length % 2 != 0) return null
        val output = ByteArray(value.length / 2)
        for (i in output.indices) {
            val a = value[i * 2].digitToIntOrNull(16) ?: return null
            val b = value[i * 2 + 1].digitToIntOrNull(16) ?: return null
            output[i] = ((a shl 4) or b).toByte()
        }
        return output
    }

    private fun canonicalKey(file: File): String = try { file.canonicalPath } catch (_: Exception) { file.absolutePath }
    private fun registerActive(key: String) { synchronized(activeTempLock) { activeTemps.add(key) } }
    private fun unregisterActive(key: String) { synchronized(activeTempLock) { activeTemps.remove(key) } }
    private fun isActive(file: File): Boolean = synchronized(activeTempLock) { canonicalKey(file) in activeTemps }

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

    companion object {
        private val TEMP_NAME = Regex("^draft_(-?[0-9]+)_([0-9]+)_([0-9a-fA-F]{32})\\.tmp$")
        private const val MAX_RECOVERY_BYTES = ClipLimits.MAX_TOTAL_BYTES * 2L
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
