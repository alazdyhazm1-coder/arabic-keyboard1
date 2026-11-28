package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ShareFlow
import com.arabicsmart.keyboard.clip.ShareReturn
import com.arabicsmart.keyboard.clip.ShareSource
import com.arabicsmart.keyboard.clip.ViewerState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R10: الشاشة الحاجبة تبقى أثناء التجهيز، والعودة من المشاركة تلقائية بلا بطاقة استئناف.
 *
 * اختبارات منطق وحدات (JVM): [ShareFlow] (متى تظهر الشاشة الحاجبة ومتى يُسمح بالتجهيز والإطلاق
 * والعودة) و[ShareReturn] (تسليم حالة العودة بشروطها). لا تثبت المظهر ولا سلوك Android الفعلي
 * (ظهور الواجهة القديمة لحظيًا، نافذة اختيار التطبيق، إعادة الواجهة بموضعها)؛ هذه تُتحقق على الهاتف.
 * الفحوص النصية في الأسفل لا تثبت صحة العودة المرئية.
 */
class ClipShareReturnTest {

    // ================= الشاشة الحاجبة أثناء التجهيز (ShareFlow) =================

    @Test
    fun proceedKeepsTheCoverUpThroughPreparationAndLaunch() {
        val flow = ShareFlow()

        assertFalse(flow.coversKeyboard)
        assertTrue(flow.begin())
        assertTrue(flow.coversKeyboard)

        val ticket = flow.proceed()

        // أثناء التجهيز: الحاجب باقٍ، فلا تظهر الواجهة القديمة.
        assertEquals(ShareFlow.Phase.PREPARING, flow.phase)
        assertTrue(flow.coversKeyboard)

        assertTrue(flow.launched(ticket))

        // بعد الإطلاق وحتى العودة: الحاجب باقٍ.
        assertEquals(ShareFlow.Phase.LAUNCHED, flow.phase)
        assertTrue(flow.coversKeyboard)
    }

    @Test
    fun launchIsOnlyAllowedAfterProceedWithAValidTicket() {
        val flow = ShareFlow()

        flow.begin()

        // قبل «متابعة»: لا إطلاق ولا نتيجة تجهيز صالحة.
        assertFalse(flow.readyToLaunch(0))
        assertFalse(flow.launched(0))

        val ticket = flow.proceed()

        assertTrue(flow.readyToLaunch(ticket))
        assertFalse(flow.readyToLaunch(ticket + 1))
        assertFalse(flow.launched(ticket + 1))
        assertTrue(flow.launched(ticket))
    }

    @Test
    fun cancellingTheConfirmationSendsNothingAndRestoresThePreviousUi() {
        val flow = ShareFlow()

        flow.begin()

        assertTrue(flow.cancel())
        assertFalse(flow.coversKeyboard)
        assertEquals(ShareFlow.Phase.IDLE, flow.phase)

        // لا مسار يسمح بالمتابعة أو الإطلاق بعد الإلغاء.
        assertEquals(ShareFlow.NONE, flow.proceed())
        assertFalse(flow.launched(1))
        assertFalse(flow.readyToLaunch(1))
    }

    @Test
    fun cancelIsIgnoredOnceThePreparationStarted() {
        val flow = ShareFlow()

        flow.begin()
        flow.proceed()

        assertFalse(flow.cancel())
        assertTrue(flow.coversKeyboard)
    }

    @Test
    fun preparationFailureRemovesTheCoverAndInvalidatesLateResults() {
        val flow = ShareFlow()

        flow.begin()
        val ticket = flow.proceed()

        assertTrue(flow.failed(ticket))
        assertFalse(flow.coversKeyboard)
        assertEquals(ShareFlow.Phase.IDLE, flow.phase)

        // نتيجة تجهيز متأخرة بعد الفشل لا تُطلق شيئًا.
        assertFalse(flow.readyToLaunch(ticket))
        assertFalse(flow.launched(ticket))
        // ولا تترك شاشة التأكيد معلقة: مشاركة جديدة ممكنة.
        assertTrue(flow.begin())
    }

    @Test
    fun launchFailureAfterTheLaunchMarkAlsoRestoresThePreviousUi() {
        val flow = ShareFlow()

        flow.begin()
        val ticket = flow.proceed()
        flow.launched(ticket)

        assertTrue(flow.failed(ticket))
        assertFalse(flow.coversKeyboard)
    }

    @Test
    fun pressingProceedOrRequestingRepeatedlyDoesNotStartTwice() {
        val flow = ShareFlow()

        assertTrue(flow.begin())
        assertFalse(flow.begin())

        val ticket = flow.proceed()

        assertNotEquals(ShareFlow.NONE, ticket)
        assertEquals(ShareFlow.NONE, flow.proceed())
        assertFalse(flow.begin())

        assertTrue(flow.launched(ticket))
        assertFalse(flow.launched(ticket))
        assertEquals(ShareFlow.NONE, flow.proceed())
    }

    @Test
    fun returnFromShareIsAllowedOnceAndOnlyAfterARealLaunch() {
        val flow = ShareFlow()

        flow.begin()
        assertFalse(flow.returned())

        val ticket = flow.proceed()
        assertFalse(flow.returned())

        flow.launched(ticket)

        assertTrue(flow.returned())
        assertFalse(flow.coversKeyboard)
        assertFalse(flow.returned())
    }

    @Test
    fun resetInvalidatesEverythingForANewInputSession() {
        val flow = ShareFlow()

        flow.begin()
        val ticket = flow.proceed()

        flow.reset()

        assertFalse(flow.coversKeyboard)
        assertFalse(flow.readyToLaunch(ticket))
        assertFalse(flow.launched(ticket))
        assertFalse(flow.failed(ticket))
        assertFalse(flow.returned())
    }

    // ================= حالة العودة (ShareReturn + ViewerState) =================

    private val ttl = 600_000L

    @Test
    fun listShareReturnsAListStateOnceForTheSameField() {
        val r = ShareReturn(ttl)

        r.begin("pkg:1:1", ViewerState.fromList(9L), 1000L)

        val restored = r.consume("pkg:1:1", 2000L)!!

        assertEquals(ShareSource.LIST, restored.source)
        assertEquals(9L, restored.clipId)
        assertNull(r.consume("pkg:1:1", 3000L))
    }

    @Test
    fun viewerShareReturnsClipBatchHistoryAndScrollAutomatically() {
        val r = ShareReturn(ttl)
        val state = ViewerState(5L, 1234L, listOf(0L, 600L), 77, 5000L, 90)

        r.begin("pkg:1:1", state, 1000L)

        val restored = r.consume("pkg:1:1", 2000L)!!

        assertEquals(ShareSource.VIEWER, restored.source)
        assertEquals(5L, restored.clipId)
        assertEquals(1234L, restored.batchStart)
        assertEquals(listOf(0L, 600L), restored.history)
        assertEquals(77, restored.scrollY)
    }

    @Test
    fun changedAppOrFieldNeverRestoresAnOldUi() {
        val list = ShareReturn(ttl)
        list.begin("a.b:1:1", ViewerState.fromList(1L), 1000L)
        assertNull(list.consume("c.d:1:1", 2000L))
        assertNull(list.consume("a.b:1:1", 2500L))

        val viewer = ShareReturn(ttl)
        viewer.begin("pkg:1:1", ViewerState(1L, 0L, emptyList(), 0, 10L, 1), 1000L)
        assertNull(viewer.consume("pkg:2:1", 2000L))
        assertNull(viewer.consume("pkg:1:1", 3000L))
    }

    @Test
    fun expiredOrCancelledListStateIsNotRestored() {
        val expired = ShareReturn(ttl)
        expired.begin("pkg:1:1", ViewerState.fromList(1L), 1000L)
        assertNull(expired.consume("pkg:1:1", 1000L + ttl + 1))

        val cancelled = ShareReturn(ttl)
        cancelled.begin("pkg:1:1", ViewerState.fromList(1L), 1000L)
        cancelled.cancel()
        assertNull(cancelled.consume("pkg:1:1", 2000L))
    }

    @Test
    fun defaultStateSourceIsViewerSoExistingCallersKeepTheirMeaning() {
        assertEquals(ShareSource.VIEWER, ViewerState(1L, 0L, emptyList(), 0, 0L, 0).source)
        assertEquals(ShareSource.LIST, ViewerState.fromList(1L).source)
    }

    // ================= فحوص نصية للمصدر (لا تثبت صحة العودة المرئية) =================

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(root + path).readText(Charsets.UTF_8)

    private fun section(src: String, from: String, to: String): String {
        val start = src.indexOf(from)
        val end = src.indexOf(to, start + from.length)

        assertTrue("$from missing", start >= 0)
        assertTrue("$to missing", end > start)

        return src.substring(start, end)
    }

    @Test
    fun resumeCardAndItsPlumbingWereRemoved() {
        val panel = read("clip/ClipboardPanel.kt")
        val messages = read("clip/ViewerMessages.kt")
        val service = read("ime/ArabicImeService.kt")

        assertFalse(panel.contains("buildResumeCard"))
        assertFalse(panel.contains("resumePending"))
        assertFalse(panel.contains("resumeCard"))
        assertFalse(panel.contains("fun onResume"))
        assertFalse(panel.contains("متابعة العرض"))
        assertFalse(panel.contains("\"تجاهل\""))
        assertFalse(messages.contains("RESUME_PROMPT"))
        assertFalse(service.contains("fun onResume(state: ViewerState)"))
        assertFalse(service.contains("showClipList(restoreState)"))
        assertFalse(service.contains("showClipList(resume"))
    }

    @Test
    fun sourceReturnIsAutomaticAndGuardedByTheFieldEvidence() {
        val service = read("ime/ArabicImeService.kt")
        val start = section(service, "override fun onStartInputView", "/** الأقواس تعمل فقط")

        assertTrue(start.contains("shareReturn.consume(key, SystemClock.elapsedRealtime())"))
        // الاستعادة السليمة: إغلاق الحاجب فقط (القائمة أو العارض محفوظان خلفه بحالتهما).
        assertTrue(start.contains("keyboardView?.isExclusiveOpen() == true && shareFlow.returned()"))
        assertTrue(start.contains("keyboardView?.closeExclusive()"))
        // وإلا (نافذة أُعيد إنشاؤها أو سياق مختلف): تنظيف كامل ثم إعادة بناء من الحالة فقط إن سُلِّمت.
        assertTrue(start.contains("closeClipPanels()"))
        assertTrue(start.contains("ShareSource.LIST -> showClipList()"))
        assertTrue(start.contains("ShareSource.VIEWER -> openViewer(returnState.clipId, returnState)"))
    }

    @Test
    fun sourceCoverStaysUntilLaunchOrFailureAndClosePanelsResetsTheFlow() {
        val service = read("ime/ArabicImeService.kt")
        val flow = section(service, "private fun startShare", "private fun openViewer")
        val close = section(service, "private fun closeClipPanels", "private fun disposeViewer")

        // الحاجب لا يُغلق في مسار «متابعة» الناجح: الإغلاق الوحيد داخل abortShare.
        assertEquals(1, Regex("closeExclusive\\(\\)").findAll(flow).count())
        assertTrue(section(service, "private fun abortShare", "private fun openViewer").contains("closeExclusive()"))
        assertTrue(flow.contains("shareFlow.readyToLaunch(ticket)"))
        assertTrue(flow.contains("shareFlow.launched(ticket)"))
        assertTrue(close.contains("shareFlow.reset()"))
        assertTrue(close.contains("shareEngine.cancel()"))
    }

    @Test
    fun sourceConfirmPanelShowsPreparationInsteadOfClosing() {
        val panel = read("clip/ShareConfirmPanel.kt")

        assertTrue(panel.contains("ViewerMessages.PREPARING_SHARE"))
        assertTrue(panel.contains("buttonsRow.visibility = View.GONE"))
        assertFalse(panel.contains("closeExclusive"))
    }

    @Test
    fun sourceNoLoggingWasAddedInR10() {
        for (path in listOf("clip/ShareFlow.kt", "clip/ClipShareEngine.kt", "clip/ShareConfirmPanel.kt")) {
            assertFalse(path, Regex("\\bLog\\.").containsMatchIn(read(path)))
        }
    }
}
