package com.arabicsmart.keyboard.clip

import java.lang.ref.WeakReference

/** شاشة تعديل قادرة على استقبال طلب فتح عنصر مباشرة (داخل العملية نفسها). */
interface EditRequestTarget {
    /** حية وظاهرة الآن (غير منتهية ولا مدمَّرة، وفي حالة onResume)؛ وإلا يُطلق النظام شاشة جديدة. */
    fun canReceiveNow(): Boolean

    fun onOpenRequest(id: Long)
}

/**
 * قناة تسليم مباشرة بين الخدمة وشاشة التعديل. الخدمة والشاشة في عملية واحدة، فلا نعتمد على
 * سلوك النظام في إعادة استخدام المهمة (قد يُحضر المهمة للأمام دون تسليم أي Intent جديد).
 * تُستعمل من الخيط الرئيسي فقط، وبمرجع ضعيف كي لا تُسرَّب الشاشة.
 */
object ClipEditHost {

    private var ref: WeakReference<EditRequestTarget>? = null

    fun register(target: EditRequestTarget) {
        ref = WeakReference(target)
    }

    /** لا يُلغى إلا تسجيل الشاشة نفسها؛ شاشة أحدث سُجّلت قبل تدمير القديمة تبقى مسجّلة. */
    fun unregister(target: EditRequestTarget) {
        if (ref?.get() === target) {
            ref = null
        }
    }

    /** يعيد true إن وُجدت شاشة حية وظاهرة استلمت الطلب. */
    fun deliver(id: Long): Boolean {
        val target = ref?.get()

        if (target == null || !target.canReceiveNow()) {
            return false
        }

        target.onOpenRequest(id)
        return true
    }

    /**
     * مساران بديلان لا يجتمعان: إن استلمت شاشة حية الطلب فلا إطلاق (يُعالج داخلها بحوار التأكيد)،
     * وإلا يُنفَّذ [launch] لفتح شاشة جديدة للعنصر.
     */
    fun open(id: Long, launch: () -> Unit) {
        if (!deliver(id)) {
            launch()
        }
    }
}
