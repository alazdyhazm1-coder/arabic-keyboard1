package com.arabicsmart.keyboard.clip

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * ملفات المشاركة تحت cacheDir/share/: التجهيز في staging لا يمكن لـ FileProvider كشفه،
 * والملفات المكتملة وحدها تنتقل إلى outbound. الأسماء عشوائية والنسخ بايتية تدفقية.
 */
class ShareFiles(private val dir: File, private val clock: () -> Long) {

    private val stagingDir = File(dir, STAGING_DIR_NAME)
    private val outboundDir = File(dir, OUTBOUND_DIR_NAME)

    /** يحذف كل ملف مرحلي متبقٍ، والملفات الصادرة التي تجاوزت 24 ساعة فقط. */
    fun cleanup(): Int {
        val now = try {
            clock()
        } catch (_: Exception) {
            return 0
        }

        var deleted = 0
        deleted += deleteFiles(stagingDir) { true }
        deleted += deleteFiles(outboundDir) { file ->
            val modified = file.lastModified()
            modified > 0L && now - modified > MAX_AGE_MS
        }
        return deleted
    }

    /**
     * يكتب أولًا في staging ثم ينقل الملف المكتمل ذريًا إلى outbound.
     * لا يعيد ملفًا مرحليًا أو ملفًا لم يكتمل نقله؛ null عند الإلغاء.
     */
    fun createFrom(source: ClipByteSource, cancelled: () -> Boolean = { false }): File? {
        ensureDirectory(dir, "share")
        ensureDirectory(stagingDir, "staging")
        ensureDirectory(outboundDir, "outbound")

        val staged = createUniqueFile(stagingDir)
        val target = File(outboundDir, UUID.randomUUID().toString() + ".txt")
        var published = false

        try {
            val finished = FileOutputStream(staged).use { out ->
                if (cancelled()) false else ClipStreams.copy(source, out, cancelled)
            }

            if (!finished || cancelled()) return null

            if (!ClipPaths.isInside(stagingDir, staged)) {
                throw IOException("outside staging directory")
            }
            if (!ClipPaths.isInside(outboundDir, target)) {
                throw IOException("outside outbound directory")
            }

            try {
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (error: Exception) {
                throw IOException("could not atomically publish share file", error)
            }

            if (!target.isFile || !ClipPaths.isInside(outboundDir, target)) {
                throw IOException("published file outside outbound directory")
            }

            published = true
            return target
        } finally {
            if (!published) {
                deleteIfInside(stagingDir, staged)
                deleteIfInside(outboundDir, target)
            }
        }
    }

    private fun ensureDirectory(directory: File, label: String) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("$label directory unavailable")
        }
        if (!ClipPaths.isInside(dir, directory)) {
            throw IOException("$label directory outside share root")
        }
    }

    private fun createUniqueFile(directory: File): File {
        repeat(MAX_NAME_ATTEMPTS) {
            val candidate = File(directory, UUID.randomUUID().toString() + ".tmp")
            if (candidate.createNewFile()) {
                if (ClipPaths.isInside(directory, candidate)) return candidate
                candidate.delete()
                throw IOException("staging file outside staging directory")
            }
        }
        throw IOException("could not allocate unique staging file")
    }

    private fun deleteFiles(directory: File, shouldDelete: (File) -> Boolean): Int {
        val children = try {
            if (!directory.isDirectory) return 0
            directory.listFiles()
        } catch (_: Exception) {
            null
        } ?: return 0

        var deleted = 0
        for (file in children) {
            try {
                if (file.isFile &&
                    ClipPaths.isInside(directory, file) &&
                    shouldDelete(file) &&
                    file.delete()
                ) {
                    deleted++
                }
            } catch (_: Exception) {
                // يُترك الملف المتعذر حذفه لمحاولة تنظيف لاحقة.
            }
        }
        return deleted
    }

    private fun deleteIfInside(parent: File, file: File) {
        try {
            if (file.exists() && ClipPaths.isInside(parent, file)) file.delete()
        } catch (_: Exception) {
            // يبقى الملف لمحاولة تنظيف لاحقة.
        }
    }

    companion object {
        const val DIR_NAME = "share"
        const val STAGING_DIR_NAME = "staging"
        const val OUTBOUND_DIR_NAME = "outbound"
        const val MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_NAME_ATTEMPTS = 8
    }
}
