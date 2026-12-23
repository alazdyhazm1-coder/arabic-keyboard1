package com.arabicsmart.keyboard.vault

import android.app.KeyguardManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8.2-A2 — اختبارات Android Keystore الفعلية على المحاكي (API 29 وAPI 30 في CI).
 *
 * ما يتطلب قفل شاشة آمنًا يُهيَّأ عبر أوامر shell من بيئة الاختبار فقط (locksettings) برقم اختباري
 * يُمسح في النهاية، ولا يوجد أي أثر له في كود الإنتاج. اختبارات استرداد DEK لا تستخدم Assume عند
 * فشل المصادقة أو فقد المفتاح؛ أما الاختبارات الأقدم لمفتاح الجهاز فقد تحتفظ بتخطي حالات البيئة الخاصة.
 * لا اختبار هنا يستخدم واجهة تأكيد بيانات الاعتماد المرئية ولا BiometricPrompt (الدفعة C + اختبار هاتف).
 */
@RunWith(AndroidJUnit4::class)
class KeystoreVaultInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val random = SecureRandom()

    private val pepperAlias = "askb_test_pepper"
    private val attemptsAlias = "askb_test_attempts"
    private val deviceAlias = "askb_test_device"
    private val testPin = "135790"
    private var lockScreenSetByTest = false

    private fun pepper() = KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING)
    private fun attempts() = KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING)

    private fun deviceKey(validity: Int = KeystoreDeviceKey.DEFAULT_VALIDITY_SECONDS) =
        KeystoreDeviceKey(deviceAlias, validity)

    private fun recoveryKey() =
        KeystoreClipDekRecoveryKey(VaultAliases.CLIP_DEK_RECOVERY)

    private fun authenticateRecoveryAndRun(action: () -> ByteArray): ByteArray {
        shell("locksettings verify --old $testPin")
        return action()
    }

    private fun requireRecoveryLockScreen() {
        if (!isDeviceSecure()) {
            shell("locksettings set-pin $testPin")
            assertTrue("could not enable a secure lock screen for DEK recovery", isDeviceSecure())
            lockScreenSetByTest = true
        }
        assertTrue("a secure lock screen is required for DEK recovery tests", isDeviceSecure())
    }

    @Before
    fun cleanKeys() {
        pepper().delete()
        attempts().delete()
        deviceKey().delete()
        recoveryKey().delete()
    }

    @After
    fun cleanUp() {
        pepper().delete()
        attempts().delete()
        deviceKey().delete()
        recoveryKey().delete()
        clearLockScreen()
    }

    // ---------------- أدوات البيئة ----------------

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)

        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun isDeviceSecure(): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    private fun requireLockScreen() {
        if (!isDeviceSecure()) {
            shell("locksettings set-pin $testPin")
            lockScreenSetByTest = true
        }

        assumeTrue("could not enable a secure lock screen on this emulator image", isDeviceSecure())
    }

    private fun clearLockScreen() {
        if (lockScreenSetByTest) {
            shell("locksettings clear --old $testPin")
            lockScreenSetByTest = false
        }
    }

    /** يحاول منح Keystore رمز مصادقة عبر التحقق من بيانات الاعتماد؛ يتخطى الاختبار إن لم ينجح. */
    private fun authenticateOrSkip(key: KeystoreDeviceKey) {
        shell("locksettings verify --old $testPin")

        try {
            key.cipher().seal("probe".toByteArray(), ByteArray(32))
        } catch (e: VaultException) {
            assumeTrue(
                "shell credential verification did not authorize Keystore use on this image (${e.error})",
                false
            )
        }
    }

    private fun errorOf(block: () -> Unit): VaultError {
        try {
            block()
        } catch (e: VaultException) {
            return e.error
        }

        fail("expected VaultException")
        throw IllegalStateException()
    }

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    // ---------------- Pepper (لا يتطلب قفل شاشة) ----------------

    @Test
    fun pepperKeyIsGeneratedInTheAndroidKeystore() {
        val key = pepper()

        assertFalse(key.exists())

        key.create()

        assertTrue(key.exists())
        assertTrue(androidKeyStore().containsAlias(pepperAlias))
    }

    @Test
    fun pepperKeySurvivesReloadingTheKeystoreAndGivesTheSameHmac() {
        pepper().create()

        val data = "input".toByteArray()
        val first = pepper().hmac(data)

        // مثيل KeyStore وكائن جديدان تمامًا.
        val reloaded = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        assertTrue(reloaded.containsAlias(pepperAlias))
        assertArrayEquals(first, KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).hmac(data))
    }

    @Test
    fun pepperWorksThroughHmacAndIsInputSensitive() {
        pepper().create()

        val a = pepper().hmac("a".toByteArray())
        val b = pepper().hmac("b".toByteArray())

        assertEquals(32, a.size)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(a, pepper().hmac("a".toByteArray()))
    }

    @Test
    fun pepperRawKeyCannotBeExported() {
        pepper().create()

        val key = androidKeyStore().getKey(pepperAlias, null) as SecretKey

        assertNull(key.encoded)

        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)

        assertNotNull(info)
    }

    @Test
    fun anExistingPepperIsNeverReplacedSilently() {
        pepper().create()

        val before = pepper().hmac("x".toByteArray())

        assertEquals(VaultError.ALREADY_INITIALIZED, errorOf { pepper().create() })
        assertArrayEquals(before, pepper().hmac("x".toByteArray()))
    }

    @Test
    fun aMissingPepperIsReportedAsPepperMissing() {
        assertEquals(VaultError.PEPPER_MISSING, errorOf { pepper().hmac("x".toByteArray()) })

        pepper().create()
        pepper().delete()

        assertEquals(VaultError.PEPPER_MISSING, errorOf { pepper().hmac("x".toByteArray()) })
    }

    @Test
    fun pinDerivationUsesTheRealKeystorePepper() {
        pepper().create()

        val kdf = PinKdf(pepper())
        val params = KdfParams(1, 100_000, ByteArray(16).also { random.nextBytes(it) })
        val a = kdf.deriveWrapKey("123456".toCharArray(), params)

        assertArrayEquals(a, kdf.deriveWrapKey("123456".toCharArray(), params))
        assertFalse(a.contentEquals(kdf.deriveWrapKey("123457".toCharArray(), params)))

        val salted = KdfParams(1, 100_000, ByteArray(16).also { random.nextBytes(it) })

        assertFalse(a.contentEquals(kdf.deriveWrapKey("123456".toCharArray(), salted)))
    }

    // ---------------- الخزنة مع Pepper وتوثيق المحاولات الحقيقيين (بلا مصادقة جهاز) ----------------

    private class SoftDevice : EnvelopeCipher {
        private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        override fun seal(aad: ByteArray, plain: ByteArray) = AesGcmEnvelopeCipher(key).seal(aad, plain)
        override fun open(aad: ByteArray, sealed: ByteArray) = AesGcmEnvelopeCipher(key).open(aad, sealed)
    }

    private fun realCore(dir: File) = VaultCore(
        FileVaultStore(File(dir, "vault.bin")),
        pepper(),
        PinAttemptGuard(FileAttemptStorage(File(dir, "attempts.bin")), attempts()),
        random,
        100_000
    )

    private fun tempDir(): File = File(context.cacheDir, "vault-test-${System.nanoTime()}").also { it.mkdirs() }

    private fun sameVmk(a: VaultSession, b: VaultSession): Boolean {
        val fileKey = ByteArray(32).also { random.nextBytes(it) }
        val wrapped = a.keyWrapper().wrap(fileKey, "probe".toByteArray())

        return try {
            b.keyWrapper().unwrap(wrapped, "probe".toByteArray()).contentEquals(fileKey)
        } catch (e: java.io.IOException) {
            false
        }
    }

    @Test
    fun wrongPinsNeverDeleteOrRegenerateRealKeystoreKeys() {
        val dir = tempDir()
        val core = realCore(dir)
        val device = SoftDevice()
        val original = core.setup("123456".toCharArray(), device)
        val pepperBefore = pepper().hmac("probe".toByteArray())
        val attemptsBefore = attempts().hmac("probe".toByteArray())
        val record = File(dir, "vault.bin").readBytes()

        repeat(3) {
            assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin("000000".toCharArray()) })
        }

        assertArrayEquals(pepperBefore, pepper().hmac("probe".toByteArray()))
        assertArrayEquals(attemptsBefore, attempts().hmac("probe".toByteArray()))
        assertArrayEquals(record, File(dir, "vault.bin").readBytes())
        assertEquals(VaultError.LOCKED_OUT, errorOf { core.unlockWithPin("123456".toCharArray()) })
        assertTrue(sameVmk(original, core.unlockWithDevice(device)))
    }

    @Test
    fun attemptLockoutSurvivesRecreationWithTheRealKeystoreMac() {
        val dir = tempDir()
        val core = realCore(dir)

        core.setup("123456".toCharArray(), SoftDevice())

        repeat(3) {
            assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin("000000".toCharArray()) })
        }

        val recreated = realCore(dir)

        assertEquals(VaultError.LOCKED_OUT, errorOf { recreated.unlockWithPin("123456".toCharArray()) })
    }

    @Test
    fun aLostPepperKeyIsAKeystoreLevelMissingKeyNotAWrongPin() {
        val dir = tempDir()
        val core = realCore(dir)

        core.setup("123456".toCharArray(), SoftDevice())
        pepper().delete()

        assertEquals(VaultError.PEPPER_MISSING, errorOf { core.unlockWithPin("123456".toCharArray()) })
        assertEquals(VaultStatus.PEPPER_MISSING, core.status())
        assertFalse(pepper().exists())
    }

    // ---------------- مفتاح الجهاز (يتطلب قفل شاشة آمنًا) ----------------

    @Test
    fun deviceKeyCreationIsRefusedWithoutASecureLockScreen() {
        shell("locksettings clear --old $testPin")
        assumeTrue("this image has a secure lock screen that the test cannot clear", !isDeviceSecure())

        assertEquals(VaultError.NO_SECURE_LOCK_SCREEN, errorOf { deviceKey().create() })
        assertFalse(deviceKey().exists())
    }

    @Test
    fun deviceKeyIsAuthenticationBoundAndNotExportable() {
        requireLockScreen()
        deviceKey().create()

        val key = androidKeyStore().getKey(deviceAlias, null) as SecretKey

        assertNull(key.encoded)

        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)
            as KeyInfo

        assertTrue(info.isUserAuthenticationRequired)
        assertEquals(KeystoreDeviceKey.DEFAULT_VALIDITY_SECONDS, info.userAuthenticationValidityDurationSeconds)
    }

    @Test
    fun anExistingDeviceKeyIsNeverReplacedSilently() {
        requireLockScreen()
        deviceKey().create()

        assertEquals(VaultError.ALREADY_INITIALIZED, errorOf { deviceKey().create() })
    }

    @Test
    fun deviceKeyIsUnusableOnceTheAuthenticationWindowHasExpired() {
        requireLockScreen()

        val key = deviceKey(validity = 1)

        key.create()
        Thread.sleep(2_500)

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { key.cipher().seal("a".toByteArray(), ByteArray(32)) })
    }

    @Test
    fun aFailedCredentialVerificationDoesNotAuthorizeTheKey() {
        requireLockScreen()

        val key = deviceKey(validity = 1)

        key.create()
        Thread.sleep(2_500)
        shell("locksettings verify --old 000000")

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { key.cipher().seal("a".toByteArray(), ByteArray(32)) })
    }

    @Test
    fun aMissingDeviceKeyIsKeyMissing() {
        assertEquals(VaultError.KEY_MISSING, errorOf { deviceKey().cipher().seal("a".toByteArray(), ByteArray(32)) })
        assertEquals(VaultError.KEY_MISSING, errorOf { deviceKey().cipher().open("a".toByteArray(), ByteArray(60)) })
    }

    @Test
    fun deviceKeyWrapsAndUnwrapsTheVmkAfterAuthentication() {
        requireLockScreen()

        val key = deviceKey()

        key.create()
        authenticateOrSkip(key)

        val vmk = ByteArray(32).also { random.nextBytes(it) }
        val aad = "aad".toByteArray()
        val sealed = key.cipher().seal(aad, vmk)

        assertEquals(12 + 32 + 16, sealed.size)
        assertArrayEquals(vmk, key.cipher().open(aad, sealed))

        val tampered = sealed.copyOf()
        tampered[20] = (tampered[20].toInt() xor 1).toByte()

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { key.cipher().open(aad, tampered) })
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { key.cipher().open("other".toByteArray(), sealed) })
    }

    @Test
    fun theAuthenticationWindowExpiresAfterItsValidity() {
        requireLockScreen()

        val key = deviceKey(validity = 3)

        key.create()
        authenticateOrSkip(key)

        key.cipher().seal("a".toByteArray(), ByteArray(32))
        Thread.sleep(4_500)

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { key.cipher().seal("a".toByteArray(), ByteArray(32)) })
    }

    @Test
    fun theThirtySecondWindowHoldsAndThenExpires() {
        requireLockScreen()

        val key = deviceKey()

        key.create()
        authenticateOrSkip(key)

        Thread.sleep(20_000)
        key.cipher().seal("a".toByteArray(), ByteArray(32))

        Thread.sleep(12_000)

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { key.cipher().seal("a".toByteArray(), ByteArray(32)) })
    }


    // ---------------- مفتاح استرداد DEK للمقاطع (RSA-OAEP مستقل عن مفتاح VMK) ----------------

    @Test
    @Suppress("DEPRECATION")
    fun clipDekRecoveryKeyHasRequiredKeystorePropertiesAndDecryptOnlyPurpose() {
        requireRecoveryLockScreen()
        deviceKey().create()

        val storeBefore = androidKeyStore()
        val devicePrivate = storeBefore.getKey(deviceAlias, null) as SecretKey
        assertEquals("AES", devicePrivate.algorithm)

        val recovery = recoveryKey()
        recovery.create()

        val store = androidKeyStore()
        assertTrue(recovery.exists())
        assertTrue(store.containsAlias(VaultAliases.CLIP_DEK_RECOVERY))
        assertEquals("askb_clip_dek_recovery_v1", VaultAliases.CLIP_DEK_RECOVERY)
        assertEquals("askb_vault_device_v1", VaultAliases.DEVICE)
        assertNotEquals(VaultAliases.DEVICE, VaultAliases.CLIP_DEK_RECOVERY)

        val publicKey = store.getCertificate(VaultAliases.CLIP_DEK_RECOVERY)!!.publicKey
        val privateKey = store.getKey(VaultAliases.CLIP_DEK_RECOVERY, null) as PrivateKey
        val keyInfo = KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            .getKeySpec(privateKey, KeyInfo::class.java)

        assertEquals("RSA", publicKey.algorithm)
        assertEquals("RSA", privateKey.algorithm)
        assertEquals(2048, keyInfo.keySize)
        assertNull("Android Keystore private key must not be exportable", privateKey.encoded)
        assertTrue("private key must require user authentication", keyInfo.isUserAuthenticationRequired)
        assertEquals(30, keyInfo.userAuthenticationValidityDurationSeconds)
        assertEquals(KeyProperties.PURPOSE_DECRYPT, keyInfo.purposes)
        assertTrue("creating recovery key must not replace the device key", deviceKey().exists())
        assertEquals("AES", store.getKey(deviceAlias, null).algorithm)
    }

    @Test
    fun clipDekRecoveryEnvelopeCreationNeedsNoAuthenticationButPrivateRewrapDoes() {
        requireRecoveryLockScreen()
        // قد يمنح locksettings set-pin رمز مصادقة؛ انتظر انتهاء نافذته قبل اختبار رفض العملية الخاصة.
        Thread.sleep(32_000L)
        val recovery = recoveryKey()

        // إنشاء زوج المفاتيح وقراءة مقبض الخاص/خصائصه لا ينفذان عملية RSA خاصة.
        recovery.create()
        val privateKeyHandle = androidKeyStore()
            .getKey(VaultAliases.CLIP_DEK_RECOVERY, null) as? PrivateKey
            ?: throw AssertionError("Android Keystore must return a private-key handle without authentication")
        assertNotNull(privateKeyHandle)
        val keyInfo = KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            .getKeySpec(privateKeyHandle, KeyInfo::class.java)
        assertTrue(keyInfo.isUserAuthenticationRequired)
        assertEquals(KeyProperties.PURPOSE_DECRYPT, keyInfo.purposes)

        val vaultId = ByteArray(16).also { random.nextBytes(it) }
        val dek = ByteArray(32).also { random.nextBytes(it) }
        val oldPinWrapKey = ByteArray(32).also { random.nextBytes(it) }
        val newPinWrapKey = ByteArray(32).also { random.nextBytes(it) }

        // createEnvelope يفحص المقبض ثم يستخدم الشهادة العامة؛ يجب أن ينجح دون مصادقة.
        val envelope = recovery.createEnvelope(dek, oldPinWrapKey, vaultId, 23L)
        assertTrue("public-key DEK wrapping must succeed without authentication", envelope.isNotEmpty())

        assertEquals(
            VaultError.AUTH_REQUIRED,
            errorOf {
                recovery.rewrapPinFromRecovery(envelope, newPinWrapKey, vaultId, 23L)
            }
        )

        val rewrapped = authenticateRecoveryAndRun {
            recovery.rewrapPinFromRecovery(envelope, newPinWrapKey, vaultId, 23L)
        }
        val opened = ClipDekEnvelope.openForPin(rewrapped, newPinWrapKey, vaultId, 23L)
        try {
            assertArrayEquals(dek, opened)
        } finally {
            opened.fill(0)
        }

        assertEquals(
            VaultError.ENVELOPE_CORRUPT,
            errorOf { ClipDekEnvelope.openForPin(rewrapped, oldPinWrapKey, vaultId, 23L) }
        )
        envelope.fill(0)
        rewrapped.fill(0)
        dek.fill(0)
        oldPinWrapKey.fill(0)
        newPinWrapKey.fill(0)
    }

    @Test
    fun anExistingClipDekRecoveryKeyIsNeverReplacedSilently() {
        requireRecoveryLockScreen()
        val recovery = recoveryKey()
        recovery.create()
        val originalPublic = androidKeyStore()
            .getCertificate(VaultAliases.CLIP_DEK_RECOVERY)!!.publicKey.encoded.copyOf()

        assertEquals(VaultError.ALREADY_INITIALIZED, errorOf { recovery.create() })
        assertArrayEquals(
            originalPublic,
            androidKeyStore().getCertificate(VaultAliases.CLIP_DEK_RECOVERY)!!.publicKey.encoded
        )
    }

    @Test
    fun aMissingClipDekRecoveryKeyFailsClosed() {
        val recovery = recoveryKey()
        recovery.delete()
        assertEquals(
            VaultError.KEY_MISSING,
            errorOf {
                recovery.createEnvelope(ByteArray(32), ByteArray(32), ByteArray(16), 1L)
            }
        )
        assertEquals(
            VaultError.KEY_MISSING,
            errorOf {
                recovery.rewrapPinFromRecovery(ByteArray(0), ByteArray(32), ByteArray(16), 1L)
            }
        )
        assertFalse(recovery.exists())
    }

    @Test
    fun clipDekRecoveryPublicWrappingContinuesAfterThirtySecondsButPrivateRewrapRequiresFreshAuthentication() {
        requireRecoveryLockScreen()
        val recovery = recoveryKey()
        recovery.create()
        val vaultId = ByteArray(16).also { random.nextBytes(it) }
        val dek = ByteArray(32).also { random.nextBytes(it) }
        val oldPinWrapKey = ByteArray(32).also { random.nextBytes(it) }
        val newPinWrapKey = ByteArray(32).also { random.nextBytes(it) }

        // التغليف بالمفتاح العام لا يستهلك نافذة المصادقة.
        val envelope = recovery.createEnvelope(dek, oldPinWrapKey, vaultId, 29L)
        assertTrue(envelope.isNotEmpty())

        val authenticatedRewrap = authenticateRecoveryAndRun {
            recovery.rewrapPinFromRecovery(envelope, newPinWrapKey, vaultId, 29L)
        }
        assertTrue(authenticatedRewrap.isNotEmpty())

        Thread.sleep(32_000L)

        val envelopeAfterExpiry = recovery.createEnvelope(dek, oldPinWrapKey, vaultId, 29L)
        assertTrue("public wrapping must remain available after the auth window expires", envelopeAfterExpiry.isNotEmpty())

        assertEquals(
            VaultError.AUTH_REQUIRED,
            errorOf { recovery.rewrapPinFromRecovery(envelope, newPinWrapKey, vaultId, 29L) }
        )

        envelope.fill(0)
        authenticatedRewrap.fill(0)
        envelopeAfterExpiry.fill(0)
        dek.fill(0)
        oldPinWrapKey.fill(0)
        newPinWrapKey.fill(0)
    }

    @Test
    fun removingTheSecureLockScreenInvalidatesOrRemovesThePrivateKeyAndBlocksNewEnvelopes() {
        assertFalse("this test requires an emulator without a pre-existing secure lock screen", isDeviceSecure())
        requireRecoveryLockScreen()
        val recovery = recoveryKey()
        recovery.create()
        val vaultId = ByteArray(16).also { random.nextBytes(it) }
        val dek = ByteArray(32).also { random.nextBytes(it) }
        val pinWrapKey = ByteArray(32).also { random.nextBytes(it) }
        val envelope = recovery.createEnvelope(dek, pinWrapKey, vaultId, 31L)

        // إزالة القفل تُزيل أو تُبطل مادة المفتاح الخاص المحمية في Android Keystore.
        shell("locksettings clear --old $testPin")
        lockScreenSetByTest = false
        assertFalse("the secure lock screen must actually be removed", isDeviceSecure())

        val aliasPresentAfterRemoval = recovery.exists()
        val publicCertificateStillPresent =
            androidKeyStore().getCertificate(VaultAliases.CLIP_DEK_RECOVERY)?.publicKey != null

        // فحص مباشر لنفس lookup الذي يستخدمه loadPrivateKey؛ أي مقبض غير null بعد الإزالة
        // يعني أن شرط fail-closed لا يزال غير مثبت على صورة المحاكي.
        val privateLookupError = try {
            val privateHandle = androidKeyStore().getKey(VaultAliases.CLIP_DEK_RECOVERY, null)
            if (privateHandle == null) {
                VaultError.KEY_MISSING
            } else {
                fail("Android Keystore still returned a private-key handle after secure lock-screen removal")
                throw IllegalStateException("unreachable")
            }
        } catch (error: VaultException) {
            error.error
        } catch (error: Exception) {
            mapKeystoreException(error).error
        }
        assertTrue(
            "private key lookup after lock-screen removal must report KEY_INVALIDATED/KEY_MISSING; public certificate remaining=$publicCertificateStillPresent; got=$privateLookupError",
            privateLookupError == VaultError.KEY_INVALIDATED || privateLookupError == VaultError.KEY_MISSING
        )

        val rewrapError = errorOf {
            recovery.rewrapPinFromRecovery(envelope, pinWrapKey, vaultId, 31L)
        }
        assertTrue(
            "recovery must fail after private-key invalidation: $rewrapError",
            rewrapError == VaultError.KEY_INVALIDATED || rewrapError == VaultError.KEY_MISSING
        )

        val createError = errorOf {
            recovery.createEnvelope(dek, pinWrapKey, vaultId, 31L)
        }
        assertTrue(
            "new envelope creation must fail closed after private-key invalidation: $createError",
            createError == VaultError.KEY_INVALIDATED || createError == VaultError.KEY_MISSING
        )
        assertEquals(
            "failed envelope creation must not silently create or replace a recovery key",
            aliasPresentAfterRemoval,
            recovery.exists()
        )
        envelope.fill(0)
        dek.fill(0)
        pinWrapKey.fill(0)
    }

    @Test
    fun removingTheLockScreenInvalidatesOrRemovesTheDeviceKey() {
        requireLockScreen()

        val key = deviceKey()

        key.create()

        shell("locksettings clear --old $testPin")
        lockScreenSetByTest = false
        assumeTrue("the lock screen could not be removed on this image", !isDeviceSecure())

        val error = errorOf { key.cipher().seal("a".toByteArray(), ByteArray(32)) }

        // يختلف سلوك الإصدارات: إبطال صريح أو حذف المفتاح؛ كلاهما يجب ألا يُعرض كرقم خاطئ أو مصادقة مطلوبة.
        assertTrue("unexpected error $error", error == VaultError.KEY_INVALIDATED || error == VaultError.KEY_MISSING)
    }

    // ---------------- تكامل الخزنة مع مفتاح الجهاز الحقيقي ----------------

    @Test
    fun resettingThePinThroughTheRealDeviceKeyKeepsTheVmk() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey()

        key.create()
        authenticateOrSkip(key)

        val core = realCore(dir)
        val original = core.setup("123456".toCharArray(), key.cipher())

        authenticateOrSkip(key)

        val reset = core.resetPin(key.cipher(), "999999".toCharArray())

        assertTrue(sameVmk(original, reset))
        assertTrue(sameVmk(original, core.unlockWithPin("999999".toCharArray())))
        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin("123456".toCharArray()) })
    }

    @Test
    fun aFailedDeviceAuthenticationNeverResetsThePinOrChangesTheRecord() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey(validity = 10)

        key.create()
        authenticateOrSkip(key)

        val core = realCore(dir)

        core.setup("123456".toCharArray(), key.cipher())

        val record = File(dir, "vault.bin").readBytes()

        Thread.sleep(11_500)

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { core.resetPin(key.cipher(), "999999".toCharArray()) })
        assertArrayEquals(record, File(dir, "vault.bin").readBytes())
        assertTrue(core.unlockWithPin("123456".toCharArray()).isOpen)
    }
}
