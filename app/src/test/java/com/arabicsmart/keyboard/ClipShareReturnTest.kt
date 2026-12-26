package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ShareFlow
import com.arabicsmart.keyboard.clip.ShareReturn
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    // ================= العودة إلى قائمة الحافظة فقط =================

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
    fun returnFlowConsumesOnlyAFieldBoundListSignal() {
        val service = read("ime/ArabicImeService.kt")
        val returnBlock = section(service, "val returnToList =", "val activePinPanel = vaultPinPanel")
        val launch = section(service, "private fun launchShare(", "private fun abortShare(")
        val signal = read("clip/ShareReturn.kt")

        assertTrue(returnBlock.contains("shareReturn.consume(key, SystemClock.elapsedRealtime())"))
        assertTrue(returnBlock.contains("if (returnToList)"))
        assertTrue(returnBlock.contains("showClipList()"))
        assertFalse(returnBlock.contains("ViewerState"))
        assertFalse(returnBlock.contains("ShareSource"))
        assertTrue(launch.contains("shareReturn.begin(key, SystemClock.elapsedRealtime())"))
        val declaration = signal.indexOf("class ShareReturn")
        assertTrue(declaration >= 0)
        val implementation = signal.substring(declaration)
        assertFalse(implementation.contains("ViewerState"))
        assertFalse(implementation.contains("ShareSource"))
        assertFalse(implementation.contains("clipId"))
        assertFalse(implementation.contains("history"))
        assertFalse(implementation.contains("scrollY"))
    }

    @Test
    fun shareCoverRemainsUntilLaunchOrFailureAndClosePanelsResetsFlow() {
        val service = read("ime/ArabicImeService.kt")
        val request = section(service, "private fun requestShare(", "private fun startShare(")
        val start = section(service, "private fun startShare(", "private fun launchShare(")
        val launch = section(service, "private fun launchShare(", "private fun abortShare(")
        val close = section(service, "private fun closeClipPanels()", "private fun pasteClip(")

        assertTrue(request.contains("view.showExclusive(panel.view)"))
        assertTrue(request.contains("syncClipboardWindowSecurity()"))
        assertTrue(start.contains("shareFlow.readyToLaunch(ticket)"))
        assertTrue(launch.contains("ClipShareDelivery.deliver("))
        assertTrue(launch.contains("shareEngine.markLaunched(prepared)"))
        assertTrue(close.contains("shareFlow.reset()"))
        assertTrue(close.contains("shareEngine.cancel()"))
        assertTrue(close.contains("keyboardView?.closePanel()"))
    }

    @Test
    fun confirmationUsesShareSpecificMessagesAndRetainsSecurityWarning() {
        val panel = read("clip/ShareConfirmPanel.kt")
        val messages = read("clip/ClipShareMessages.kt")

        assertTrue(panel.contains("ClipShareMessages.SHARE_WARNING"))
        assertTrue(panel.contains("ClipShareMessages.PREPARING_SHARE"))
        assertTrue(panel.contains("buttonsRow.visibility = View.GONE"))
        assertFalse(panel.contains("ViewerMessages"))
        assertTrue(messages.contains("لا تمتد حماية الخزنة"))
        assertTrue(messages.contains("قد يحتفظ التطبيق المستقبِل"))
    }

    @Test
    fun noViewerStateOrViewerReturnSourceRemainsInShareFlow() {
        val service = read("ime/ArabicImeService.kt")
        val panel = read("clip/ClipboardPanel.kt")
        val returnSource = read("clip/ShareReturn.kt")
        assertFalse(service.contains("ViewerState"))
        assertFalse(service.contains("ShareSource.VIEWER"))
        assertFalse(panel.contains("ViewerState"))
        assertFalse(returnSource.contains("ShareSource"))
    }

    @Test
    fun sourceNoLoggingWasAddedInShareFlow() {
        for (path in listOf("clip/ShareFlow.kt", "clip/ClipShareEngine.kt", "clip/ShareConfirmPanel.kt")) {
            assertFalse(path, Regex("\\bLog\\.").containsMatchIn(read(path)))
        }
    }
}
