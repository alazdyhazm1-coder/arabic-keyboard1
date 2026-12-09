package com.arabicsmart.keyboard.vault

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * مسارات الخزنة الدائمة (8.2-B2-1): كل شيء داخل `noBackupFilesDir/vault/` المستبعد من النسخ الاحتياطي.
 * لا يُنشأ أي ملف هنا؛ الفحص للقراءة فقط. لا يحوي التقرير أي محتوى للملفات.
 */
object VaultPaths {

    const val DIR_NAME = "vault"
    const val VAULT_FILE = "vault.bin"
    const val ATTEMPTS_FILE = "attempts.bin"

    enum class FileCondition {
        /** غير موجود. */
        ABSENT,

        /** ملف عادي يقرؤه التطبيق ويكتب فيه. */
        OK,

        /** موجود لكنه ليس ملفًا عاديًا (مجلد مثلًا). */
        NOT_A_FILE,

        /** موجود لكن التطبيق لا يستطيع قراءته أو الكتابة فيه. */
        UNREADABLE
    }

    class Report(
        val dirExists: Boolean,
        val vault: FileCondition,
        val attempts: FileCondition,
        /** null إن تعذر فحص الصلاحيات (نظام ملفات بلا POSIX). يُبلَّغ فقط ولا يُغيّر الحالة. */
        val vaultWorldAccessible: Boolean?,
        val attemptsWorldAccessible: Boolean?
    )

    fun dir(context: Context): File = File(context.noBackupFilesDir, DIR_NAME)

    fun vaultFile(dir: File): File = File(dir, VAULT_FILE)

    fun attemptsFile(dir: File): File = File(dir, ATTEMPTS_FILE)

    fun inspect(dir: File): Report {
        val vault = vaultFile(dir)
        val attempts = attemptsFile(dir)

        return Report(
            dir.isDirectory,
            condition(vault),
            condition(attempts),
            worldAccessible(vault),
            worldAccessible(attempts)
        )
    }

    internal fun condition(file: File): FileCondition = when {
        !file.exists() -> FileCondition.ABSENT
        !file.isFile -> FileCondition.NOT_A_FILE
        !file.canRead() || !file.canWrite() -> FileCondition.UNREADABLE
        else -> FileCondition.OK
    }

    private fun worldAccessible(file: File): Boolean? {
        if (!file.isFile) {
            return null
        }

        return try {
            val permissions = Files.getPosixFilePermissions(file.toPath())

            PosixFilePermission.OTHERS_READ in permissions ||
                PosixFilePermission.OTHERS_WRITE in permissions ||
                PosixFilePermission.OTHERS_EXECUTE in permissions
        } catch (e: Exception) {
            null
        }
    }

    /** تقرير مسارات وحالات فقط (بلا محتوى) لعرضه في شاشة الحماية. */
    fun diagnostics(context: Context): String {
        val dir = dir(context)
        val report = inspect(dir)
        val noBackup = context.noBackupFilesDir.absolutePath

        return buildString {
            append("مسار الخزنة: ").append(dir.absolutePath).append('\n')
            append("داخل no_backup: ").append(if (dir.absolutePath.startsWith(noBackup)) "نعم" else "لا").append('\n')
            append(VAULT_FILE).append(": ").append(report.vault.name).append('\n')
            append(ATTEMPTS_FILE).append(": ").append(report.attempts.name)
        }
    }
}
