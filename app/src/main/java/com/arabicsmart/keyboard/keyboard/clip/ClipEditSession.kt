package com.arabicsmart.keyboard.clip

import java.util.UUID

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

    /** ثابت طوال جلسة التحرير، ويظل نفسه عبر onRetainNonConfigurationInstance. */
    val sessionId: String = UUID.randomUUID().toString()

    /** حماية مسودة المحرر مستقلة عن كون جسم المقطع ACTIVE مشفرًا. */
    var protectedDraftSession: Boolean = false

    /** آخر generation استُعيد من النسخة المشفرة، ويُستخدم كبداية للجيل التالي. */
    var draftGeneration: Long = 0L

    /** آخر حالة محتفظ بها عند إعادة الإنشاء (للنص الجاري تعديله). */
    var snapshot: EditSnapshot? = null

    /** هل الهدف الحالي مقطع ACTIVE؟ تحفظ هذه المعلومة عبر تدوير الشاشة لإبطال النص عند قفل الخزنة. */
    var encryptedClip: Boolean = false

    var saving: Boolean = false
        private set

    /** هدف انتقال معلّق ينتظر قرار المستخدم (يبقى عبر التدوير). */
    var pendingSwitch: PendingSwitch? = null

    /** مسودة أقدم من هذه الجلسة كانت على القرص عند التحميل (تُحفظ عند «تجاهل التعديلات»). */
    var olderDraft: EditSnapshot? = null

    /** هل كتبت هذه الجلسة مسودة (حفظ تلقائي عند الإيقاف) فوق ما كان على القرص؟ */
    var sessionWroteDraft: Boolean = false

    /** رُفض طلب انتقال أثناء حفظ مستقل جارٍ: عند نجاحه يبقى A متاحًا لإعادة الطلب. */
    var switchRejectedDuringSave: Boolean = false

    /** هدف الانتقال إن كان الحفظ الجاري/الأخير جزءًا من معاملة حفظ-وانتقال، وإلا NO_ID. */
    var saveTarget: Long = ClipEditLogic.NO_ID
        private set

    /** النص الذي بدأ حفظه آخر مرة (يصبح الأصل الجديد عند النجاح). */
    var saveText: String = ""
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

    /** يمحو كل نسخ النص/المسودات المحتفظ بها في الذاكرة عند قفل الخزنة. */
    fun clearSensitiveState() {
        snapshot = null
        olderDraft = null
        saveText = ""
        pendingSwitch = null
        sessionWroteDraft = false
        switchRejectedDuringSave = false
        saveTarget = ClipEditLogic.NO_ID
        pending = null
        hasPending = false
        encryptedClip = false
        protectedDraftSession = false
        draftGeneration = 0L
    }

    /** يبدأ الحفظ؛ false إن كان حفظ جاريًا (لا تكرار ولا تحديثات متعارضة). */
    fun save(text: String, runner: SaveRunner, switchTarget: Long = ClipEditLogic.NO_ID): Boolean {
        if (saving) {
            return false
        }

        saving = true
        saveText = text
        saveTarget = switchTarget
        switchRejectedDuringSave = false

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
            val result = if (ClipEditLogic.isNewClip(clipId)) {
                // مقطع جديد: لا صف سابق؛ الحفظ عبر save() ويسجل EDIT. Duplicate لا ينشئ نسخة.
                ClipEditLogic.updateResultOf(repo.saveFromEditor(text))
            } else {
                repo.updateText(clipId, text)
            }

            if (ClipSwitchLogic.draftObsoleteAfter(result)) {
                drafts.delete(clipId)
            }

            result
        }) { result ->
            if (ClipSwitchLogic.draftObsoleteAfter(result)) {
                manager.notifyChanged()
            }

            done(result)
        }
    }
}
