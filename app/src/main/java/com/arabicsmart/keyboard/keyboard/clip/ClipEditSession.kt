package com.arabicsmart.keyboard.clip

/** منفّذ الحفظ: مستقل عن عمر شاشة التعديل (لا يلتقط Activity). */
fun interface SaveRunner {
    fun run(clipId: Long, text: String, done: (UpdateResult?) -> Unit)
}

/**
 * جلسة تعديل تعيش عبر تغييرات الإعدادات (تُحفظ بـonRetainNonConfigurationInstance). تملك حالة
 * «جارٍ الحفظ» ونتيجته، فلا تضيع النتيجة عند تدوير الشاشة أثناء الحفظ، ولا يُسمح بحفظين
 * متعارضين. تُستدعى دوالها من الخيط الرئيسي فقط (نتيجة ClipManager تصل عليه).
 */
class ClipEditSession(val clipId: Long) {

    /** آخر حالة محتفظ بها عند إعادة الإنشاء (للنص الجاري تعديله). */
    var snapshot: EditSnapshot? = null

    var saving: Boolean = false
        private set

    private var pending: UpdateResult? = null
    private var hasPending = false
    private var listener: ((UpdateResult?) -> Unit)? = null

    /** يربط واجهة (Activity) بالجلسة؛ إن وصلت نتيجة أثناء غيابها تُسلَّم فورًا مرة واحدة. */
    fun attach(newListener: (UpdateResult?) -> Unit) {
        listener = newListener

        if (hasPending) {
            val result = pending
            pending = null
            hasPending = false

            newListener(result)
        }
    }

    fun detach() {
        listener = null
    }

    /** يبدأ الحفظ؛ false إن كان حفظ جاريًا (لا تكرار ولا تحديثات متعارضة). */
    fun save(text: String, runner: SaveRunner): Boolean {
        if (saving) {
            return false
        }

        saving = true

        runner.run(clipId, text) { result ->
            saving = false

            val current = listener

            if (current != null) {
                current(result)
            } else {
                pending = result
                hasPending = true
            }
        }

        return true
    }
}

/**
 * الحفظ الفعلي: كتابة عبر المستودع على خيط الحافظة المشترك، ثم حذف المسودة وإبلاغ المراقبين عند
 * النجاح. لا علاقة له بالواجهة ولا بالخدمة، فيكتمل حتى لو أُعيد إنشاء الشاشة أثناءه.
 */
class ClipEditSaver(
    private val manager: ClipManager,
    private val drafts: ClipDraftStore
) : SaveRunner {

    override fun run(clipId: Long, text: String, done: (UpdateResult?) -> Unit) {
        manager.run<UpdateResult>({ repo ->
            val result = repo.updateText(clipId, text)

            if (result is UpdateResult.Updated || result is UpdateResult.MergedInto) {
                drafts.delete(clipId)
            }

            result
        }) { result ->
            if (result is UpdateResult.Updated || result is UpdateResult.MergedInto) {
                manager.notifyChanged()
            }

            done(result)
        }
    }
}
