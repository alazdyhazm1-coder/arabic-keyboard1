package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.DeviceKeyProvider
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultStore
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 8.2-B2-2 — VaultManager.exists(): «بدأ التشفير» مستقل عن الجلسة وعن حالة القفل، ويفشل مغلقًا. */
class VaultManagerExistsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Device : DeviceKeyProvider {
        private val cipher = SoftDeviceCipher()
        var present = false

        override fun exists() = present

        override fun create() {
            present = true
        }

        override fun delete() {
            present = false
        }

        override fun cipher(): EnvelopeCipher = cipher
    }

    private fun manager(dir: File, store: VaultStore, device: Device = Device(), pepper: SoftHmacKey = SoftHmacKey()): VaultManager =
        VaultManager(
            dir,
            store,
            FileAttemptStorage(File(dir, "attempts.bin")),
            pepper,
            SoftHmacKey(VaultError.KEY_MISSING),
            device,
            { true },
            Executor { it.run() },
            { it.run() },
            FakeClock(),
            100_000
        )

    private fun call(op: ((VaultOutcome) -> Unit) -> Unit): VaultOutcome {
        var result: VaultOutcome? = null

        op { result = it }

        return result!!
    }

    @Test
    fun noVaultFileMeansEncryptionHasNotStarted() {
        val dir = File(tmp.newFolder(), "vault")

        assertFalse(manager(dir, FileVaultStore(File(dir, "vault.bin"))).exists())
        assertFalse(dir.exists())
    }

    @Test
    fun afterSetupItStaysTrueWhetherLockedUnlockedOrInANewProcess() {
        val dir = File(tmp.newFolder(), "vault")
        val device = Device()
        val pepper = SoftHmacKey()
        val m = manager(dir, FileVaultStore(File(dir, "vault.bin")), device, pepper)

        assertTrue(call { m.beginSetup(it) }.ok)
        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)
        assertTrue(m.exists())

        m.lock()

        assertTrue(m.exists())
        assertTrue(manager(dir, FileVaultStore(File(dir, "vault.bin")), device, pepper).exists())
    }

    @Test
    fun aCorruptOrReplacedVaultFileStillCountsAsStarted() {
        val dir = File(tmp.newFolder(), "vault")

        dir.mkdirs()
        File(dir, "vault.bin").writeBytes(ByteArray(40) { 9 })

        assertTrue(manager(dir, FileVaultStore(File(dir, "vault.bin"))).exists())

        val other = File(tmp.newFolder(), "vault")

        File(other, "vault.bin").mkdirs()

        assertTrue(manager(other, FileVaultStore(File(other, "vault.bin"))).exists())
    }

    @Test
    fun aStoreThatCannotBeReadFailsClosedAsStarted() {
        val dir = File(tmp.newFolder(), "vault")
        val broken = object : VaultStore {
            override fun read(): ByteArray? {
                throw IOException("unreadable")
            }

            override fun write(data: ByteArray) {
                throw IOException("unreadable")
            }
        }

        assertTrue(manager(dir, broken).exists())
    }
}
