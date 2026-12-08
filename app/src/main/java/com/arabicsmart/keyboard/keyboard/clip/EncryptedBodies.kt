package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.EncryptedBlockByteSource
import com.arabicsmart.keyboard.crypto.EncryptedBlockFormat
import com.arabicsmart.keyboard.crypto.EncryptedBlockWriter
import com.arabicsmart.keyboard.crypto.KeyWrapper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** ملف مشفر أو مؤقت في مجلدات الأجسام المشفرة. */
class EncryptedFileInfo(val name: String, val lastModified: Long, val temp: Boolean)

/** ما يُقرأ من ترويسة ملف مشفر دون أي مفتاح (الهوية والطول وتماسك الحجم). */
class EncryptedHeaderInfo(
    val clipId: Long,
    val fileIdHex: String,
    val plainLength: Long,
    val sizeConsistent: Boolean
)

/**
 * ملفات الأجسام المشفرة (صيغة A1) في مجلدين منفصلين عن الأجسام القديمة، فلا ترى المصالحة القديمة
 * هذه الملفات أبدًا: «enc» للنهائية و«enc_tmp» للمؤقتة. اسم المؤقت مشتق من اسم الوجهة
 * ("<dest>.tmp") كي تربط المصالحة المؤقت بسجل PENDING دون تخمين.
 */
interface EncryptedBodies {

    fun newFileName(): String

    /** يكتب ملفًا مؤقتًا مشفرًا (A1) ويضمن وصوله للقرص (fsync). لا نص صريح يُكتب إطلاقًا. */
    fun writeTemp(dest: String, clipId: Long, fileId: ByteArray, plain: ByteArray, wrapper: KeyWrapper)

    /** نقل ذري من المؤقت إلى الاسم النهائي. */
    fun commit(dest: String)

    fun exists(name: String): Boolean

    fun tempExists(dest: String): Boolean

    /** مصدر نطاقي للنص الصريح (يفك الكتل المطلوبة فقط). يرمي [CryptoException]/IOException عند الفشل. */
    fun open(name: String, clipId: Long, wrapper: KeyWrapper): ClipByteSource

    fun openTemp(dest: String, clipId: Long, wrapper: KeyWrapper): ClipByteSource

    fun delete(name: String)

    fun deleteTemp(dest: String)

    /** null عند تعذر قراءة المجلدين (فلا تُنفَّذ مصالحة على بيانات ناقصة). */
    fun list(): List<EncryptedFileInfo>?

    /** ترويسة الملف دون مفتاح، أو null إن لم يكن ملفًا بصيغة A1 صالحة الترويسة. */
    fun peekHeader(name: String, temp: Boolean = false): EncryptedHeaderInfo?
}

class EncryptedBodyFiles(
    root: File,
    private val random: SecureRandom = SecureRandom()
) : EncryptedBodies {

    private val encDir = File(root, "enc")
    private val tmpDir = File(root, "enc_tmp")

    init {
        encDir.mkdirs()
        tmpDir.mkdirs()
    }

    private fun safe(name: String): String {
        require(name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && name != "." && name != "..") {
            "invalid file name"
        }

        return name
    }

    private fun tempName(dest: String) = safe(dest) + ".tmp"

    override fun newFileName(): String {
        while (true) {
            val bytes = ByteArray(10)
            random.nextBytes(bytes)

            val sb = StringBuilder("e")

            for (b in bytes) {
                sb.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
            }

            sb.append(".enc")

            val name = sb.toString()

            if (!File(encDir, name).exists() && !File(tmpDir, tempName(name)).exists()) {
                return name
            }
        }
    }

    override fun writeTemp(dest: String, clipId: Long, fileId: ByteArray, plain: ByteArray, wrapper: KeyWrapper) {
        val file = File(tmpDir, tempName(dest))
        val writer = EncryptedBlockWriter(wrapper, random)

        try {
            FileOutputStream(file).use { out ->
                writer.writeBytes(out, clipId, fileId, plain)
                out.flush()
                out.fd.sync()
            }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
    }

    override fun commit(dest: String) {
        Files.move(
            File(tmpDir, tempName(dest)).toPath(),
            File(encDir, safe(dest)).toPath(),
            StandardCopyOption.ATOMIC_MOVE
        )
    }

    override fun exists(name: String): Boolean = File(encDir, safe(name)).isFile

    override fun tempExists(dest: String): Boolean = File(tmpDir, tempName(dest)).isFile

    override fun open(name: String, clipId: Long, wrapper: KeyWrapper): ClipByteSource =
        EncryptedBlockByteSource.open(FileByteSource(File(encDir, safe(name))), wrapper, clipId)

    override fun openTemp(dest: String, clipId: Long, wrapper: KeyWrapper): ClipByteSource =
        EncryptedBlockByteSource.open(FileByteSource(File(tmpDir, tempName(dest))), wrapper, clipId)

    override fun delete(name: String) {
        File(encDir, safe(name)).delete()
    }

    override fun deleteTemp(dest: String) {
        File(tmpDir, tempName(dest)).delete()
    }

    override fun list(): List<EncryptedFileInfo>? {
        val finals = encDir.listFiles() ?: return null
        val temps = tmpDir.listFiles() ?: return null
        val result = ArrayList<EncryptedFileInfo>()

        for (f in finals) {
            if (f.isFile) {
                result.add(EncryptedFileInfo(f.name, f.lastModified(), false))
            }
        }

        for (f in temps) {
            if (f.isFile) {
                // اسم المؤقت "<dest>.tmp": نعرضه باسم الوجهة ليرتبط بسجله.
                result.add(EncryptedFileInfo(f.name.removeSuffix(".tmp"), f.lastModified(), true))
            }
        }

        return result
    }

    override fun peekHeader(name: String, temp: Boolean): EncryptedHeaderInfo? {
        val file = if (temp) File(tmpDir, tempName(name)) else File(encDir, safe(name))

        if (!file.isFile) {
            return null
        }

        try {
            FileByteSource(file).use { source ->
                val header = EncryptedBlockFormat.readHeader(source)
                val hex = StringBuilder(32)

                for (b in header.fileId) {
                    hex.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
                }

                return EncryptedHeaderInfo(
                    header.clipId,
                    hex.toString(),
                    header.plainLength,
                    source.length == header.expectedFileSize
                )
            }
        } catch (e: IOException) {
            return null
        }
    }
}
