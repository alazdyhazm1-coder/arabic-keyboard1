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

    // يزيل التعليقات (سطرية وكتلية متداخلة وشروح KDoc) ويُبقي كل ما عداها، ومنه محتوى النصوص
    // (عاديةً وخامًا) والأحرف، فلا تبتلع الشرطتان المائلتان داخل نص ما بعدهما من الكود.
    private fun codeOnly(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockDepth = 0

        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'

            if (blockDepth > 0) {
                if (c == '/' && next == '*') {
                    blockDepth++
                    i += 2
                } else if (c == '*' && next == '/') {
                    blockDepth--
                    i += 2
                } else {
                    i++
                }
            } else if (c == '/' && next == '*') {
                blockDepth = 1
                i += 2
            } else if (c == '/' && next == '/') {
                while (i < source.length && source[i] != '\n') {
                    i++
                }
            } else if (source.startsWith("\"\"\"", i)) {
                val end = source.indexOf("\"\"\"", i + 3)
                val stop = if (end < 0) source.length else end + 3

                out.append(source, i, stop)
                i = stop
            } else if (c == '"' || c == '\'') {
                out.append(c)
                i++

                while (i < source.length && source[i] != c) {
                    if (source[i] == '\\' && i + 1 < source.length) {
                        out.append(source[i])
                        i++
                    }

                    out.append(source[i])
                    i++
                }

                if (i < source.length) {
                    out.append(c)
                    i++
                }
            } else {
                out.append(c)
                i++
            }
        }

        return out.toString()
    }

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
        // الفحص على الكود الفعلي: التعليقات (KDoc وغيرها) تُزال أولًا، فلا يُحسب ذكر اسم في شرح كاعتماد.
        // الأسطر النصية داخل الكود تبقى، فاستدعاء بالاسم أو import أو استعمال حقيقي يظل مكشوفًا.
        for (name in listOf("ClipManager.kt", "ClipRepository.kt", "SqliteClipStorage.kt", "ClipDraftStore.kt", "ClipShareEngine.kt")) {
            val file = File(root + "clip/" + name)

            if (file.isFile) {
                val code = codeOnly(file.readText(Charsets.UTF_8))

                assertFalse(name, code.contains("VaultManager"))
                assertFalse(name, code.contains("VaultSession"))
            }
        }

        val managerCode = codeOnly(manager)
        val activityCode = codeOnly(activity)

        assertFalse(managerCode.contains("ClipManager"))
        assertFalse(managerCode.contains("SecureClipRepository"))
        assertFalse(managerCode.contains("ClipAccessAuthority"))
        assertFalse(activityCode.contains("ClipManager"))
        assertFalse(activityCode.contains("SecureClipRepository"))
    }

    @Test
    fun commentStrippingDropsCommentedMentionsButKeepsEveryRealReference() {
        val source = """
            package demo

            import com.arabicsmart.keyboard.clip.ClipManager
            /** شرح يذكر ClipManager و SecureClipRepository فقط. */
            // سطر تعليق يذكر ClipAccessAuthority
            /* كتلة /* متداخلة ClipManager */ ما زالت تعليقًا */
            class Demo {
                val url = "http://example.com/ClipRepository" // تعليق ذيلي يذكر ClipManager
                val real = SecureClipRepository.create()
                val c = '/'; val used = ClipAccessAuthority.get()
            }
        """.trimIndent()

        val code = codeOnly(source)

        // اعتماد حقيقي (import واستدعاء) يبقى مكشوفًا.
        assertTrue(code.contains("import com.arabicsmart.keyboard.clip.ClipManager"))
        assertTrue(code.contains("SecureClipRepository.create()"))
        assertTrue(code.contains("ClipAccessAuthority.get()"))
        // `//` داخل نص لا يبتلع بقية السطر ولا يُعدّ تعليقًا.
        assertTrue(code.contains("\"http://example.com/ClipRepository\""))
        // ما كان في تعليق فقط يُحذف.
        assertFalse(code.contains("شرح"))
        assertFalse(code.contains("تعليق ذيلي"))
        assertFalse(code.contains("متداخلة"))
        assertFalse(code.contains("ما زالت تعليقًا"))
        assertEquals(1, Regex("ClipManager").findAll(code).count())
    }

    @Test
    fun commentStrippingDoesNotBlankTheRealSources() {
        // حارس: الإزالة لا تُفرغ الملفين (وإلا نجح فحص الاستقلال دون معنى).
        val managerCode = codeOnly(manager)
        val activityCode = codeOnly(activity)

        assertTrue(managerCode.contains("class VaultManager"))
        assertTrue(managerCode.contains("VaultCore("))
        assertTrue(managerCode.contains("executor.execute"))
        assertTrue(activityCode.contains("class ProtectionActivity"))
        assertTrue(activityCode.contains("VaultManager.get(this)"))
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
