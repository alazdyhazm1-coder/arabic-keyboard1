package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.VaultPaths
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 8.2-B2-1 — فحص ملفات الخزنة (وجود، نوع، صلاحيات) دون إنشاء أي شيء. */
class VaultPathsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun namesAreTheApprovedOnes() {
        assertEquals("vault", VaultPaths.DIR_NAME)
        assertEquals("vault.bin", VaultPaths.VAULT_FILE)
        assertEquals("attempts.bin", VaultPaths.ATTEMPTS_FILE)
    }

    @Test
    fun missingDirectoryAndFilesAreReportedAbsentAndNothingIsCreated() {
        val dir = File(tmp.root, "vault")
        val report = VaultPaths.inspect(dir)

        assertFalse(report.dirExists)
        assertEquals(VaultPaths.FileCondition.ABSENT, report.vault)
        assertEquals(VaultPaths.FileCondition.ABSENT, report.attempts)
        assertFalse(dir.exists())
    }

    @Test
    fun regularFilesAreOk() {
        val dir = tmp.newFolder("vault")

        File(dir, "vault.bin").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "attempts.bin").writeBytes(byteArrayOf(4))

        val report = VaultPaths.inspect(dir)

        assertTrue(report.dirExists)
        assertEquals(VaultPaths.FileCondition.OK, report.vault)
        assertEquals(VaultPaths.FileCondition.OK, report.attempts)
    }

    @Test
    fun aDirectoryInPlaceOfTheVaultFileIsNotAFile() {
        val dir = tmp.newFolder("vault")

        File(dir, "vault.bin").mkdirs()

        assertEquals(VaultPaths.FileCondition.NOT_A_FILE, VaultPaths.inspect(dir).vault)
    }

    @Test
    fun anUnreadableFileIsReportedUnreadable() {
        val dir = tmp.newFolder("vault")
        val file = File(dir, "vault.bin")

        file.writeBytes(byteArrayOf(1))

        if (!file.setReadable(false) || file.canRead()) {
            // يعمل الاختبار كمستخدم يتجاوز الصلاحيات (root): لا يمكن محاكاة الحالة هنا.
            return
        }

        assertEquals(VaultPaths.FileCondition.UNREADABLE, VaultPaths.inspect(dir).vault)
    }

    @Test
    fun worldAccessIsReportedButOnlyForExistingFiles() {
        val dir = tmp.newFolder("vault")
        val file = File(dir, "vault.bin")

        assertNull(VaultPaths.inspect(dir).vaultWorldAccessible)

        file.writeBytes(byteArrayOf(1))

        try {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
            assertEquals(false, VaultPaths.inspect(dir).vaultWorldAccessible)

            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            assertEquals(true, VaultPaths.inspect(dir).vaultWorldAccessible)
        } catch (e: UnsupportedOperationException) {
            // نظام ملفات بلا POSIX.
        }
    }
}
