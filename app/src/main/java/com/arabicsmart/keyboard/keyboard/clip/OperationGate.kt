package com.arabicsmart.keyboard.clip

/** علم إلغاء تعاوني: يكتبه الخيط الرئيسي ويقرؤه خيط الحافظة بين دفعات القراءة. */
class CancelToken {

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() {
        isCancelled = true
    }
}

/**
 * بوابة أجيال للعمليات غير المتزامنة: كل [begin] يلغي العملية السابقة ويبدأ جيلًا جديدًا،
 * ولا تُنشر نتيجة إلا إذا كانت تذكرتها هي الحالية. تُستدعى دوالها من الخيط الرئيسي فقط.
 */
class OperationGate {

    class Ticket(val generation: Int, val token: CancelToken)

    private var generation = 0
    private var active: CancelToken? = null

    fun begin(): Ticket {
        active?.cancel()
        generation++

        val token = CancelToken()
        active = token

        return Ticket(generation, token)
    }

    /** يلغي كل شيء ويُبطل أي نتيجة قادمة (عند إغلاق العارض). */
    fun cancelAll() {
        active?.cancel()
        active = null
        generation++
    }

    fun isCurrent(ticket: Ticket): Boolean =
        ticket.generation == generation && !ticket.token.isCancelled
}
