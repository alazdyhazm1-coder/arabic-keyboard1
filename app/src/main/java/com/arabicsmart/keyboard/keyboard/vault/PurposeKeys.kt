package com.arabicsmart.keyboard.vault

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * أغراض المفاتيح الفرعية. كل غرض يعطي مفتاحًا مستقلًا؛ لا يُستخدم مفتاح غرض لغرض آخر، ولا يُستخدم
 * أي منها مكان مفاتيح تغليف PIN أو Pepper أو مفاتيح Keystore.
 */
object KeyPurpose {
    /** تشفير البيانات الوصفية الحساسة للمقطع (meta_blob). */
    const val METADATA = "metadata/v1"

    /** HMAC تجزئة المحتوى لاكتشاف التكرار. */
    const val CONTENT_HASH = "content-hash/v1"
}

/** اشتقاق مفتاح فرعي (HMAC-SHA256 بفصل الغرض) من مفتاح أب (VMK أو DEK مقطع). */
object PurposeKeys {

    fun derive(parent: ByteArray, purpose: String): ByteArray {
        require(parent.size == 32) { "parent key must be 32 bytes" }
        require(purpose.isNotEmpty()) { "purpose must not be empty" }

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(parent, "HmacSHA256"))
        mac.update("askb/purpose/".toByteArray(Charsets.US_ASCII))
        mac.update(purpose.toByteArray(Charsets.UTF_8))
        mac.update(1.toByte())

        return mac.doFinal()
    }
}

/** مفتاح فرعي من VMK الجلسة؛ يرمي SESSION_CLOSED بعد الإغلاق. على المستدعي مسح الناتج بعد الاستعمال. */
internal fun VaultSession.purposeKey(purpose: String): ByteArray = withVmk { PurposeKeys.derive(it, purpose) }
