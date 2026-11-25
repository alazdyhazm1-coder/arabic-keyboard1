package com.arabicsmart.keyboard.clip

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/**
 * ملفات نصوص المقاطع داخل [root]: bodies/ للنصوص النهائية، وtmp/ للمؤقتة، وdrafts/ للمسودات (7.3).
 * المجلدات الثلاثة في نظام الملفات نفسه، فإعادة التسمية ذرية.
 */
class ClipBodyFiles(private val root: File) : ClipBodies {

    private val bodiesDir = File(root, "bodies")
    private val tmpDir = File(root, "tmp")
    private val draftsDir = File(root, "drafts")
    private val random = SecureRandom()

    init {
        bodiesDir.mkdirs()
        tmpDir.mkdirs()
        draftsDir.mkdirs()
    }

    private fun uniqueName(prefix: String, suffix: String, dir: File): String {
        while (true) {
            val name = prefix + java.lang.Long.toHexString(System.currentTimeMillis()) +
                "_" + java.lang.Integer.toHexString(random.nextInt()) + suffix

            if (!File(dir, name).exists()) {
                return name
            }
        }
    }

    override fun newFinalName(): String = uniqueName("c", ".txt", bodiesDir)

    override fun writeTemp(text: String): String {
        val name = uniqueName("t", ".tmp", tmpDir)

        // ترميز كامل للنص قبل الكتابة: البديل المنفرد في آخر النص يُرمَّز "?" كما يحسبه
        // UnicodeText.utf8Length، فيتطابق حجم الملف مع byte_count (لا كاتب يحتفظ بمحرف معلّق).
        val bytes = text.toByteArray(Charsets.UTF_8)

        FileOutputStream(File(tmpDir, name)).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }

        return name
    }

    override fun commitTemp(tempName: String, finalName: String) {
        Files.move(
            File(tmpDir, tempName).toPath(),
            File(bodiesDir, finalName).toPath(),
            StandardCopyOption.ATOMIC_MOVE
        )
    }

    override fun deleteBody(name: String) {
        File(bodiesDir, name).delete()
    }

    override fun deleteTemp(name: String) {
        File(tmpDir, name).delete()
    }

    override fun readText(name: String): String? {
        val file = File(bodiesDir, name)

        return try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (e: Exception) {
            null
        }
    }

    override fun openSource(name: String): ClipByteSource? {
        val file = File(bodiesDir, name)

        return try {
            if (file.isFile) FileByteSource(file) else null
        } catch (e: Exception) {
            null
        }
    }

    override fun listFiles(): List<ClipReconciler.FileInfo>? {
        val bodies = bodiesDir.listFiles() ?: return null
        val temps = tmpDir.listFiles() ?: return null

        val result = ArrayList<ClipReconciler.FileInfo>()

        for (f in bodies) {
            if (f.isFile) {
                result.add(ClipReconciler.FileInfo(f.name, f.lastModified(), false))
            }
        }

        for (f in temps) {
            if (f.isFile) {
                result.add(ClipReconciler.FileInfo(f.name, f.lastModified(), true))
            }
        }

        return result
    }

    override fun extraBytes(): Long {
        var total = 0L

        for (dir in listOf(tmpDir, draftsDir)) {
            for (f in dir.listFiles() ?: emptyArray()) {
                if (f.isFile) {
                    total += f.length()
                }
            }
        }

        return total
    }

    override fun deleteAllFiles() {
        for (dir in listOf(bodiesDir, tmpDir, draftsDir)) {
            for (f in dir.listFiles() ?: emptyArray()) {
                f.delete()
            }
        }
    }
}
