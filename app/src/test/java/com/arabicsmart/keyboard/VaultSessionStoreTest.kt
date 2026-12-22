package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.EncryptedBlockByteSource
import com.arabicsmart.keyboard.crypto.EncryptedBlockWriter
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultRecord
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 8.2-A2 — الجلسة (VMK في الذاكرة فقط)، والتخزين الذري لسجل الغلافين، والتكامل مع صيغة A1. */
class VaultSessionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val random = SecureRandom()
    private val pepper = SoftHmacKey().also { it.create() }
    private val attemptsKey = SoftHmacKey(VaultError.KEY_MISSING)
    private val device = SoftDeviceCipher()

    private fun newCore(dir: File): VaultCore = VaultCore(
        FileVaultStore(File(dir, "vault.bin")),
        pepper,
        PinAttemptGuard(com.arabicsmart.keyboard.vault.FileAttemptStorage(File(dir, "attempts.bin")), attemptsKey),
        random,
        100_000
    )

    private fun pin(text: String = "123456") = text.toCharArray()

    private fun closedError(block: () -> Unit): VaultError {
        try {
            block()
        } catch (e: VaultException) {
            return e.error
        } catch (e: CryptoException) {
            fail("closed session must raise VaultException, not CryptoException")
        }

        fail("expected VaultException")
        throw IllegalStateException()
    }

    // ---------------- الجلسة ----------------

    @Test
    fun aSessionIsOpenUntilClosedAndClosingTwiceIsHarmless() {
        val session = newCore(tmp.newFolder()).setup(pin(), device)

        assertTrue(session.isOpen)

        session.close()

        assertFalse(session.isOpen)

        session.close()

        assertFalse(session.isOpen)
    }

    @Test
    fun operationsOnAClosedSessionAreRejected() {
        val session = newCore(tmp.newFolder()).setup(pin(), device)
        val wrapper = session.keyWrapper()
        val key = ByteArray(32) { 1 }
        val wrapped = wrapper.wrap(key, "a".toByteArray())

        session.close()

        assertEquals(VaultError.SESSION_CLOSED, closedError { wrapper.wrap(key, "a".toByteArray()) })
        assertEquals(VaultError.SESSION_CLOSED, closedError { wrapper.unwrap(wrapped, "a".toByteArray()) })
        assertEquals(VaultError.SESSION_CLOSED, closedError { session.keyWrapper().wrap(key, "a".toByteArray()) })
    }

    @Test
    fun theSessionWrapperRoundTripsAndBindsKeyAndAad() {
        val session = newCore(tmp.newFolder()).setup(pin(), device)
        val wrapper = session.keyWrapper()
        val key = ByteArray(32).also { random.nextBytes(it) }
        val wrapped = wrapper.wrap(key, "aad".toByteArray())

        assertArrayEquals(key, wrapper.unwrap(wrapped, "aad".toByteArray()))
        assertFalse(wrapped.contentEquals(wrapper.wrap(key, "aad".toByteArray())))

        try {
            wrapper.unwrap(wrapped, "other".toByteArray())
            fail("expected CryptoException")
        } catch (e: CryptoException) {
            // متوقع.
        }

        val other = newCore(tmp.newFolder()).setup(pin(), SoftDeviceCipher())

        try {
            other.keyWrapper().unwrap(wrapped, "aad".toByteArray())
            fail("expected CryptoException")
        } catch (e: CryptoException) {
            // خزنة أخرى = VMK آخر.
        }
    }

    @Test
    fun theSessionWrapperPlugsIntoTheA1EncryptedFileFormatAcrossSessions() {
        val dir = tmp.newFolder()
        val core = newCore(dir)
        val first = core.setup(pin(), device)
        val plain = "نص سري Secret ١٢٣ 😀 ".repeat(2_000).toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream()
        val writer = EncryptedBlockWriter(first.keyWrapper(), random)
        writer.writeBytes(out, 42L, writer.newFileId(), plain)
        val file = out.toByteArray()

        first.close()

        // جلسة جديدة (فتح بالرقم) تقرأ الملف نفسه بـVMK نفسه.
        val second = core.unlockWithPin(pin())

        EncryptedBlockByteSource.open(BytesSource(file), second.keyWrapper(), 42L).use { source ->
            val buffer = ByteArray(plain.size)
            var position = 0

            while (position < plain.size) {
                val n = source.read(position.toLong(), buffer, position, plain.size - position)

                assertTrue(n > 0)
                position += n
            }

            assertArrayEquals(plain, buffer)
        }
    }

    @Test
    fun filesWrittenBeforeAPinChangeStillOpenAfterwards() {
        val core = newCore(tmp.newFolder())
        val first = core.setup(pin(), device)
        val plain = ByteArray(50_000) { (it % 91).toByte() }
        val out = ByteArrayOutputStream()
        val writer = EncryptedBlockWriter(first.keyWrapper(), random)

        writer.writeBytes(out, 5L, writer.newFileId(), plain)

        core.changePin(pin("123456"), pin("654321"))

        val reopened = core.unlockWithPin(pin("654321"))

        EncryptedBlockByteSource.open(BytesSource(out.toByteArray()), reopened.keyWrapper(), 5L).use { source ->
            assertEquals(plain.size.toLong(), source.length)

            val head = ByteArray(10)
            assertEquals(10, source.read(0L, head, 0, 10))
            assertArrayEquals(plain.copyOfRange(0, 10), head)
        }
    }

    // ---------------- التخزين ----------------

    @Test
    fun theRecordRoundTripsAndRejectsMalformedInput() {
        val pin = ByteArray(100) { 1 }
        val dev = ByteArray(80) { 2 }
        val decoded = VaultRecord.decode(VaultRecord(pin, dev).encode())

        assertArrayEquals(pin, decoded.pinEnvelope)
        assertArrayEquals(dev, decoded.deviceEnvelope)

        val good = VaultRecord(pin, dev).encode()

        for (bad in listOf(ByteArray(0), good.copyOf(good.size - 1), good.copyOf(good.size + 1), ByteArray(60))) {
            try {
                VaultRecord.decode(bad)
                fail("expected VaultException")
            } catch (e: VaultException) {
                assertEquals(VaultError.ENVELOPE_CORRUPT, e.error)
            }
        }
    }

    @Test
    fun theFileStoreWritesAtomicallyAndLeavesNoTemporaryFile() {
        val dir = tmp.newFolder()
        val store = FileVaultStore(File(dir, "vault.bin"))

        assertNull(store.read())

        store.write(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.read())

        store.write(byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(4, 5), store.read())

        assertEquals(listOf("vault.bin"), dir.list()!!.toList())
    }

    @Test
    fun aVaultSurvivesRecreatingTheCoreAndStoreFromDisk() {
        val dir = tmp.newFolder()
        val first = newCore(dir).setup(pin(), device)

        val again = newCore(dir)

        assertTrue(again.unlockWithPin(pin()).isOpen)
        assertTrue(again.unlockWithDevice(device).isOpen)
        assertEquals(VaultError.ALREADY_INITIALIZED, run {
            try {
                again.setup(pin(), device)
                null
            } catch (e: VaultException) {
                e.error
            }
        })

        first.close()
    }

    @Test
    fun theStoredRecordNeverContainsThePlainVmkOrThePin() {
        val dir = tmp.newFolder()
        val core = newCore(dir)
        val session = core.setup(pin("135790"), device)
        val raw = File(dir, "vault.bin").readBytes()
        val text = String(raw, Charsets.ISO_8859_1)

        assertFalse(text.contains("135790"))

        // الحجم يطابق تمامًا: ترويسة + غلاف رقم (49+60) + غلاف جهاز (27+60) فقط، بلا حقول إضافية.
        assertEquals(8 + 4 + (49 + 60) + 4 + (27 + 60), raw.size)
        session.close()
    }

    // ---------------- فحوص نصية (لا تثبت سلوك Android) ----------------

    private fun vaultSources(): List<File> =
        File("src/main/java/com/arabicsmart/keyboard/keyboard/vault").listFiles { f -> f.extension == "kt" }!!.toList()

    @Test
    fun structuralNoLoggingOrPlainPersistenceOfSecretsInTheVaultLayer() {
        val files = vaultSources()

        assertTrue(files.size >= 10)

        for (file in files) {
            val text = file.readText(Charsets.UTF_8)

            assertFalse(file.name, text.contains("Log."))
            assertFalse(file.name, text.contains("println"))
            assertFalse(file.name, text.contains("printStackTrace"))
            assertFalse(file.name, text.contains("SharedPreferences"))
            assertFalse(file.name, text.contains("getSharedPreferences"))
        }
    }

    @Test
    fun structuralAllowsOnlyTheClipDekRecoveryKeyAndStillBlocksGenericRecoveryAndSqlite() {
        for (file in vaultSources()) {
            val text = file.readText(Charsets.UTF_8).lowercase()
            val isKeystoreKeys = file.name == "KeystoreKeys.kt"
            val allowedTypeName = "keystoreclipdekrecoverykey"

            // الاستثناء يزيل اسم الصنف المحدد وحده؛ لا يستثني الملف ولا بقية نصوصه.
            val recoveryKeyScan = if (isKeystoreKeys) text.replace(allowedTypeName, "") else text
            assertFalse(file.name, recoveryKeyScan.contains("recoverykey"))
            assertFalse(file.name, text.contains("recovery_code"))
            assertFalse(file.name, text.contains("recoverycode"))
            assertFalse(file.name, text.contains("vmk_recovery"))
            assertFalse(file.name, text.contains("recovery_vmk"))
            assertFalse(file.name, text.contains("vmkrecovery"))
            assertFalse(file.name, text.contains("recoveryvmk"))
            assertFalse(file.name, text.contains("sqlite"))

            if (isKeystoreKeys) {
                assertEquals(1, Regex(allowedTypeName).findAll(text).count())
                assertTrue(text.contains("askb_clip_dek_recovery_v1"))
            }
        }

        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)

        assertFalse(manifest.contains("android.permission.INTERNET"))
    }

    @Test
    fun structuralTheKeystoreAliasesAreVersionedAndDistinct() {
        val text = File("src/main/java/com/arabicsmart/keyboard/keyboard/vault/KeystoreKeys.kt").readText(Charsets.UTF_8)

        assertTrue(text.contains("askb_vault_pepper_v1"))
        assertTrue(text.contains("askb_vault_device_v1"))
        assertTrue(text.contains("askb_vault_attempts_v1"))
        assertTrue(text.contains("setUserAuthenticationValidityDurationSeconds"))
        assertTrue(text.contains("setUserAuthenticationParameters"))
        assertTrue(text.contains("AUTH_DEVICE_CREDENTIAL"))
        assertTrue(text.contains("AUTH_BIOMETRIC_STRONG"))
        assertFalse(text.contains("CryptoObject"))
    }
}
