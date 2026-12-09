package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.settings.ProtectionMessages
import com.arabicsmart.keyboard.vault.AuthOutcome
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultFault
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 8.2-B2-1 — حدود النطاق والرسائل (فحوص نصية ومنطق نصوص؛ لا تثبت سلوك الشاشة على الجهاز). */
class ProtectionStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(path).readText(Charsets.UTF_8)

    private val manifest get() = read("src/main/AndroidManifest.xml")
    private val activity get() = read(root + "settings/ProtectionActivity.kt")
    private val manager get() = read(root + "vault/VaultManager.kt")

    // ---------------- Manifest والإعدادات ----------------

    @Test
    fun protectionActivityIsRegisteredInternalAndPlain() {
        val match = Regex("<activity\\s+android:name=\"\\.settings\\.ProtectionActivity\"[\\s\\S]*?/>").find(manifest)

        assertTrue("activity block missing", match != null)
        assertTrue(match!!.value.contains("android:exported=\"false\""))
        assertFalse(manifest.contains("configChanges"))
        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertFalse(manifest.contains("<uses-permission"))
    }

    @Test
    fun settingsActivityOnlyGainedAnEntryButton() {
        val settings = read(root + "settings/SettingsActivity.kt")

        assertTrue(settings.contains("ProtectionActivity::class.java"))
        // لم يُعاد تصميمها: عناصرها السابقة باقية.
        assertTrue(settings.contains("ThemeSettingsActivity::class.java"))
        assertTrue(settings.contains("clearClip"))
    }

    @Test
    fun gradleConfigurationIsUnchangedByThisBatch() {
        val gradle = read("build.gradle.kts")

        assertTrue(gradle.contains("applicationId = \"com.arabicsmart.keyboard\""))
        assertTrue(gradle.contains("minSdk = 29"))
        assertFalse(gradle.contains("androidx.biometric"))
        assertEquals(1, Regex("implementation\\(\"androidx").findAll(gradle).count())
    }

    // ---------------- حدود النطاق ----------------

    @Test
    fun clipManagerAndTheLegacyRepositoryAreNotWiredToTheVault() {
        for (name in listOf("ClipManager.kt", "ClipRepository.kt", "SqliteClipStorage.kt", "ClipDraftStore.kt", "ClipShareEngine.kt")) {
            val file = File(root + "clip/" + name)

            if (file.isFile) {
                val text = file.readText(Charsets.UTF_8)

                assertFalse(name, text.contains("VaultManager"))
                assertFalse(name, text.contains("VaultSession"))
            }
        }

        assertFalse(manager.contains("ClipManager"))
        assertFalse(manager.contains("SecureClipRepository"))
        assertFalse(manager.contains("ClipAccessAuthority"))
        assertFalse(activity.contains("ClipManager"))
        assertFalse(activity.contains("SecureClipRepository"))
    }

    @Test
    fun nothingInTheImeServiceOrDisplayEngineReferencesTheVaultManager() {
        val service = read(root + "ime/ArabicImeService.kt")

        assertFalse(service.contains("VaultManager"))
        assertFalse(service.contains("ProtectionActivity"))
    }

    @Test
    fun keystoreAliasesAndTheKeyFileAreUntouched() {
        val keys = read(root + "vault/KeystoreKeys.kt")

        assertTrue(keys.contains("\"askb_vault_pepper_v1\""))
        assertTrue(keys.contains("\"askb_vault_device_v1\""))
        assertTrue(keys.contains("\"askb_vault_attempts_v1\""))

        // لا aliases موازية في الملفات الجديدة.
        for (name in listOf("VaultManager.kt", "VaultPaths.kt", "VaultState.kt", "DeviceAuth.kt")) {
            assertFalse(name, read(root + "vault/" + name).contains("askb_vault_"))
        }
    }

    // ---------------- الشاشة والأسرار ----------------

    @Test
    fun theScreenIsSecureAndNeverTurnsThePinIntoAStringOrABundle() {
        val text = activity

        assertTrue(text.contains("FLAG_SECURE"))
        assertFalse(text.contains("text.toString()"))
        assertFalse(text.contains(".text.toString"))
        assertFalse(text.contains("putExtra"))
        assertFalse(text.contains("putString"))
        assertFalse(text.contains("putCharArray"))
        assertFalse(text.contains("onSaveInstanceState"))
        assertFalse(text.contains("SharedPreferences"))
        assertFalse(text.contains("Log."))
    }

    @Test
    fun theManagerRunsWorkOnItsExecutorAndKeepsTheSessionOutOfStorage() {
        val text = manager

        assertTrue(text.contains("executor.execute"))
        assertTrue(text.contains("\"vault-io\""))
        assertFalse(text.contains("putExtra"))
        assertFalse(text.contains("Bundle"))
    }

    @Test
    fun theVaultDirectoryLivesUnderNoBackupFilesDir() {
        val paths = read(root + "vault/VaultPaths.kt")

        assertTrue(paths.contains("File(context.noBackupFilesDir, DIR_NAME)"))
        assertTrue(paths.contains("const val DIR_NAME = \"vault\""))
    }

    @Test
    fun noRecoveryKeyOrRecoveryCodeWasAdded() {
        for (name in listOf("settings/ProtectionActivity.kt", "settings/ProtectionMessages.kt", "vault/VaultManager.kt")) {
            val text = read(root + name).lowercase()

            assertFalse(name, text.contains("recoverykey"))
            assertFalse(name, text.contains("recovery_code"))
            assertFalse(name, text.contains("recovery key"))
        }
    }

    // ---------------- الرسائل ----------------

    @Test
    fun theContentProtectionLineIsConstantAndStatesItIsNotActive() {
        val line = ProtectionMessages.CONTENT_PROTECTION_LINE

        assertTrue(line.contains("غير مفعّلة"))
        assertTrue(line.contains("لا يشفّر"))

        // السطر ثابت: لا يعتمد على حالة الخزنة.
        assertTrue(activity.contains("ProtectionMessages.CONTENT_PROTECTION_LINE"))
    }

    @Test
    fun noVaultStateMessageClaimsThatClipContentIsProtectedOrEncrypted() {
        val states = mutableListOf(
            VaultState(VaultPhase.UNINITIALIZED),
            VaultState(VaultPhase.LOCKED),
            VaultState(VaultPhase.UNLOCKED)
        )

        for (fault in VaultFault.values()) {
            states.add(VaultState(VaultPhase.FAULT, fault))
        }

        for (state in states) {
            val line = ProtectionMessages.vaultLine(state)

            assertFalse(line, line.contains("محمي"))
            assertFalse(line, line.contains("مشفّر"))
            assertFalse(line, line.contains("مشفر"))
        }

        // رسالة نجاح الإعداد تنفي التشفير صراحةً.
        assertTrue(ProtectionMessages.SETUP_DONE.contains("لا يعني"))
    }

    @Test
    fun vaultLineAndContentLineAreSeparateAndTheVaultLineNamesTheFourStates() {
        assertEquals("حالة الخزنة: غير مهيأة", ProtectionMessages.vaultLine(VaultState(VaultPhase.UNINITIALIZED)))
        assertEquals("حالة الخزنة: مهيأة ومقفلة", ProtectionMessages.vaultLine(VaultState(VaultPhase.LOCKED)))
        assertEquals("حالة الخزنة: مهيأة ومفتوحة", ProtectionMessages.vaultLine(VaultState(VaultPhase.UNLOCKED)))
        assertTrue(ProtectionMessages.vaultLine(VaultState(VaultPhase.FAULT, VaultFault.PEPPER_MISSING)).startsWith("حالة الخزنة: خطأ"))
    }

    @Test
    fun everyErrorHasItsOwnMessageAndCancelUnavailableFailedAreNotAWrongPin() {
        for (error in VaultError.values()) {
            assertTrue(error.name, ProtectionMessages.errorText(error, 30_000L).isNotEmpty())
        }

        val wrong = ProtectionMessages.errorText(VaultError.WRONG_PIN)

        for (outcome in listOf(AuthOutcome.CANCELED, AuthOutcome.UNAVAILABLE, AuthOutcome.FAILED)) {
            assertNotEquals(wrong, ProtectionMessages.authText(outcome))
            assertFalse(ProtectionMessages.authText(outcome).contains("الرقم السري غير صحيح"))
        }

        assertNotEquals(ProtectionMessages.authText(AuthOutcome.CANCELED), ProtectionMessages.authText(AuthOutcome.UNAVAILABLE))
        assertNotEquals(ProtectionMessages.authText(AuthOutcome.UNAVAILABLE), ProtectionMessages.authText(AuthOutcome.FAILED))
        assertNotEquals(ProtectionMessages.errorText(VaultError.AUTH_CANCELED), wrong)
        assertNotEquals(ProtectionMessages.errorText(VaultError.AUTH_REQUIRED), wrong)
    }

    @Test
    fun lockoutTextRoundsSecondsUp() {
        assertTrue(ProtectionMessages.lockoutLine(30_000L).contains("30 ثانية"))
        assertTrue(ProtectionMessages.lockoutLine(30_001L).contains("31 ثانية"))
    }
}
