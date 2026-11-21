package com.arabicsmart.keyboard.clip

import java.io.File
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * تجزئة HMAC-SHA-256 للنص بمفتاح واحد ثابت خاص بتثبيت التطبيق (لا ملح مستقل لكل مقطع)،
 * فيتطابق ناتج النصوص المتطابقة وتُكشف المكررة دون تخزين نص ثانٍ.
 */
class ClipHasher(private val key: ByteArray) {

    fun hash(text: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))

        val out = mac.doFinal(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(out.size * 2)

        for (b in out) {
            sb.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
        }

        return sb.toString()
    }

    companion object {
        const val KEY_BYTES = 32
    }
}

/** مفتاح التجزئة: يُولَّد عشوائيًا مرة واحدة ويُحفظ في مجلد الحافظة المستبعد من النسخ الاحتياطي. */
object ClipHashKey {

    fun load(root: File): ByteArray {
        val file = File(root, "hash.key")

        if (file.isFile && file.length() == ClipHasher.KEY_BYTES.toLong()) {
            return file.readBytes()
        }

        val key = ByteArray(ClipHasher.KEY_BYTES)
        SecureRandom().nextBytes(key)

        root.mkdirs()
        file.writeBytes(key)

        return key
    }
}
