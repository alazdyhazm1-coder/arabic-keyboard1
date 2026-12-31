package com.arabicsmart.keyboard.clip

import android.content.Context
import com.arabicsmart.keyboard.vault.VaultPhase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

enum class ClipboardPinPolicy(
    val storedValue: String,
    val title: String,
    val description: String
) {
    ONE_TIME("one_time", "استخدام مرة واحدة",
        "يُطلب الرقم عند بدء جلسة الحافظة، ثم يبقى الوصول متاحًا خلال الجلسة حتى القفل اليدوي أو انتهاء العملية."),
    AFTER_SCREEN_LOCK("after_screen_lock", "بعد كل مرة تُقفل فيها الشاشة",
        "تُغلق جلسة الحافظة عند قفل شاشة الجهاز، ويُطلب الرقم عند العودة."),
    EVERY_ENTRY("every_entry", "في كل مرة تستخدمها",
        "يُطلب الرقم عند كل دخول جديد إلى قسم الحافظة، ويبقى الوصول متاحًا أثناء الجلسة الحالية.");

    companion object {
        fun fromStoredValue(value: String?): ClipboardPinPolicy? =
            values().firstOrNull { it.storedValue == value }
    }
}

/** غياب القيمة أو تلفها لا يختار سياسة ضمنية. */
class ClipboardPinPolicyStore(private val file: File) {
    @Synchronized
    fun load(): ClipboardPinPolicy? {
        if (!file.isFile) return null
        return try {
            val props = Properties()
            file.inputStream().use(props::load)
            ClipboardPinPolicy.fromStoredValue(props.getProperty(KEY_POLICY))
        } catch (_: Exception) { null }
    }

    @Synchronized
    fun save(policy: ClipboardPinPolicy): Boolean {
        val parent = file.absoluteFile.parentFile ?: return false
        val temporary = File(parent, file.name + ".tmp")
        return try {
            if (!parent.exists() && !parent.mkdirs()) throw IOException("settings directory unavailable")
            val props = Properties().apply { setProperty(KEY_POLICY, policy.storedValue) }
            temporary.outputStream().use { props.store(it, null) }
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (_: Exception) {
            temporary.delete()
            false
        }
    }

    companion object {
        fun fromContext(context: Context): ClipboardPinPolicyStore =
            ClipboardPinPolicyStore(
                File(ClipPaths.root(context.applicationContext), "pin-policy.properties")
            )

        private const val KEY_POLICY = "pin_request_policy"
    }
}


enum class ClipboardPinEntryAction { OPEN, UNLOCK, VERIFY, REQUIRE_POLICY, DENY }

/** قرار دخول نقي، كي لا ترتبط سياسة PIN مباشرةً ببناء واجهة IME. */
object ClipboardPinEntryPolicy {
    fun decide(
        phase: VaultPhase,
        policy: ClipboardPinPolicy?,
        pinSatisfiedForThisEntry: Boolean
    ): ClipboardPinEntryAction = when (phase) {
        VaultPhase.UNINITIALIZED -> ClipboardPinEntryAction.OPEN
        VaultPhase.LOCKED -> ClipboardPinEntryAction.UNLOCK
        VaultPhase.UNLOCKED -> when {
            policy == null -> ClipboardPinEntryAction.REQUIRE_POLICY
            policy == ClipboardPinPolicy.EVERY_ENTRY && !pinSatisfiedForThisEntry ->
                ClipboardPinEntryAction.VERIFY
            else -> ClipboardPinEntryAction.OPEN
        }
        VaultPhase.FAULT -> ClipboardPinEntryAction.DENY
    }

    fun shouldRelockOnScreenOff(policy: ClipboardPinPolicy?, clipboardSectionActive: Boolean): Boolean =
        clipboardSectionActive && policy == ClipboardPinPolicy.AFTER_SCREEN_LOCK
}
