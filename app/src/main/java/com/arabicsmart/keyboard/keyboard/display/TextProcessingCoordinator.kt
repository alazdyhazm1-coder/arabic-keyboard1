package com.arabicsmart.keyboard.display

enum class Strategy { NATIVE_UNICODE, SHAPED_LOGICAL, LEGACY_VISUAL_RTL }

data class CompatibilityProfile(
    val packageName: String,
    val strategy: Strategy = Strategy.NATIVE_UNICODE,
    val lamAlefLigature: Boolean = false,
    val forceRtlBase: Boolean = true,
    val sendVerified: Boolean = false
)

data class TextProcessingResult(
    val original: String,
    val shaped: String,
    val finalText: String,
    val profile: CompatibilityProfile,
    val changed: Boolean,
    val warnings: List<String>
)

object TextProcessingCoordinator {

    fun process(text: String, profile: CompatibilityProfile): TextProcessingResult {
        if (text.isEmpty() || profile.strategy == Strategy.NATIVE_UNICODE) {
            return unchanged(text, profile, emptyList())
        }
        if (containsPresentationForms(text)) {
            return unchanged(text, profile, listOf("ALREADY_PROCESSED"))
        }
        return try {
            val shaped = mapLines(text) { ArabicGlyphShaper.shape(it, profile.lamAlefLigature) }
            val finalText = if (profile.strategy == Strategy.LEGACY_VISUAL_RTL) {
                mapLines(shaped) { BidiCompatibilitySerializer.toVisual(it, profile.forceRtlBase) }
            } else {
                shaped
            }
            TextProcessingResult(text, shaped, finalText, profile, finalText != text, emptyList())
        } catch (e: Exception) {
            unchanged(text, profile, listOf("ENGINE_ERROR"))
        }
    }

    private fun unchanged(
        text: String,
        profile: CompatibilityProfile,
        warnings: List<String>
    ) = TextProcessingResult(text, text, text, profile, false, warnings)

    private fun containsPresentationForms(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (ArabicJoining.isPresentationForm(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /** يعالج كل سطر على حدة ويحفظ فواصل الأسطر كما هي. */
    private fun mapLines(text: String, transform: (String) -> String): String {
        val out = StringBuilder(text.length)
        var start = 0
        var i = 0
        while (i <= text.length) {
            if (i == text.length || text[i] == '\n' || text[i] == '\r') {
                out.append(transform(text.substring(start, i)))
                if (i < text.length) out.append(text[i])
                start = i + 1
            }
            i++
        }
        return out.toString()
    }
}

/** ذاكرة جلسة مؤقتة: تمنع إعادة معالجة ناتج سبق إنتاجه. لا تُحفظ في أي مكان. */
class TextProcessingSession {
    private var lastOutput: String? = null

    fun process(text: String, profile: CompatibilityProfile): TextProcessingResult {
        if (text == lastOutput) {
            return TextProcessingResult(text, text, text, profile, false, listOf("SAME_AS_LAST_OUTPUT"))
        }
        val result = TextProcessingCoordinator.process(text, profile)
        if (result.changed) lastOutput = result.finalText
        return result
    }

    fun clear() {
        lastOutput = null
    }
}

class TargetAppProfileRegistry(initial: Collection<CompatibilityProfile> = emptyList()) {
    private val profiles = HashMap<String, CompatibilityProfile>()

    init {
        for (profile in initial) profiles[profile.packageName] = profile
    }

    fun profileFor(packageName: String?): CompatibilityProfile {
        if (packageName == null) return CompatibilityProfile("")
        return profiles[packageName] ?: CompatibilityProfile(packageName)
    }

    fun put(profile: CompatibilityProfile) {
        profiles[profile.packageName] = profile
    }

    fun all(): List<CompatibilityProfile> = profiles.values.toList()

    companion object {
        // War Thunder Mobile: الإرسال بزر الإدخال أكده المستخدم، والاستراتيجية تُحدَّد بالتجربة
        val DEFAULTS = listOf(CompatibilityProfile("com.gaijingames.wtm", sendVerified = true))
    }
}
