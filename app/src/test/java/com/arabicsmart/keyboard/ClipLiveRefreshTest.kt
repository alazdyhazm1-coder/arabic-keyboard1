package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.CaptureFlow
import com.arabicsmart.keyboard.clip.CaptureGate
import com.arabicsmart.keyboard.clip.CaptureSettings
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipPolicy
import com.arabicsmart.keyboard.clip.ClipOptionsSession
import com.arabicsmart.keyboard.clip.ClipRead
import com.arabicsmart.keyboard.clip.ClipSource
import com.arabicsmart.keyboard.clip.OneShot
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.ClipShareMessages
import com.arabicsmart.keyboard.ime.ImeWindowSecurityPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R9: التحديث الفوري للقائمة بعد الالتقاط، وتأكيد المشاركة في شاشة مستقلة.
 *
 * الجزء الأول (CaptureFlow وClipPolicy وOneShot): اختبارات منطق وحدات حقيقية على JVM.
 * الجزء الأخير: فحوص نصية للمصدر فقط؛ لا تثبت المظهر ولا سلوك Android (إخفاء الواجهة القديمة،
 * ظهور نافذة اختيار التطبيق، إعادة التحميل الفعلية للقائمة)، وهذه تُتحقق على الهاتف.
 */
class ClipLiveRefreshTest {

    private class LiveSettings : CaptureSettings {
        override var enabled = true
        override var lastClipTimestamp = 0L
        override var lastSkippedTimestamp = 0L
    }

    private class LiveSource : ClipSource {
        var timestamp = 100L
        var text: CharSequence? = "نص جديد"

        override fun descriptionTimestamp(): Long = timestamp

        override fun readClip(): ClipRead? = ClipRead(timestamp, false, false, text)
    }

    private class Rig {
        val settings = LiveSettings()
        val source = LiveSource()
        val events = ArrayList<String>()
        var changed = 0
        var result: SaveResult? = SaveResult.Saved(1L)
        var hold = false
        var pending: ((SaveResult?) -> Unit)? = null

        val flow = CaptureFlow(
            settings,
            source,
            { CaptureGate.Action.CAPTURE },
            { _, done ->
                events.add("save-started")

                if (hold) {
                    pending = done
                } else {
                    events.add("save-finished")
                    done(result)
                }
            },
            { _, _ -> events.add("status") },
            {
                changed += 1
                events.add("changed")
            }
        )
    }

    // ---- التقاط ← إشعار ----

    @Test
    fun savedClipNotifiesOnceAfterStorageCompletes() {
        val r = Rig()
        r.hold = true

        r.flow.check()

        // أثناء التخزين: لا إشعار بعد.
        assertEquals(0, r.changed)

        r.events.add("save-finished")
        r.pending!!.invoke(SaveResult.Saved(1L))

        assertEquals(1, r.changed)
        assertEquals(listOf("save-started", "save-finished", "changed"), r.events)
    }

    @Test
    fun duplicateResultAlsoNotifiesBecauseTheOrderMayChange() {
        val r = Rig()
        r.result = SaveResult.Duplicate(7L)

        r.flow.check()

        assertEquals(1, r.changed)
    }

    @Test
    fun rejectedFailedOrMissingResultNeverNotifiesAsASuccessfulSave() {
        val results = listOf<SaveResult?>(
            SaveResult.Rejected(ClipLimits.Violation.TOO_LONG),
            SaveResult.Rejected(ClipLimits.Violation.STORAGE_FULL),
            SaveResult.Failed,
            null
        )

        for (result in results) {
            val r = Rig()
            r.result = result

            r.flow.check()

            assertEquals(result.toString(), 0, r.changed)
        }
    }

    @Test
    fun rejectedClipStillReportsItsStatusButNotAListChange() {
        val r = Rig()
        r.result = SaveResult.Rejected(ClipLimits.Violation.TOO_LONG)

        r.flow.check()

        assertEquals(0, r.changed)
        assertTrue(r.events.contains("status"))
    }

    @Test
    fun sameClipIsNotSavedNorNotifiedTwice() {
        val r = Rig()

        r.flow.check()
        r.flow.check()

        assertEquals(1, r.events.count { it == "save-started" })
        assertEquals(1, r.changed)
    }

    @Test
    fun aNewClipNotifiesAgain() {
        val r = Rig()

        r.flow.check()
        r.source.timestamp = 200L
        r.flow.check()

        assertEquals(2, r.changed)
    }

    @Test
    fun changesListOnlyForSavedAndDuplicate() {
        assertTrue(ClipPolicy.changesList(SaveResult.Saved(1L)))
        assertTrue(ClipPolicy.changesList(SaveResult.Duplicate(1L)))
        assertFalse(ClipPolicy.changesList(SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS)))
        assertFalse(ClipPolicy.changesList(SaveResult.Failed))
        assertFalse(ClipPolicy.changesList(null))
    }

    // ---- قرار التأكيد: مرة واحدة فقط ----

    @Test
    fun confirmDecisionFiresOnlyOnceHoweverManyTaps() {
        val once = OneShot()

        assertTrue(once.tryFire())
        assertFalse(once.tryFire())
        assertFalse(once.tryFire())
    }

    @Test
    fun cancelAfterProceedOrProceedAfterCancelDoesNothing() {
        val once = OneShot()
        var proceeds = 0
        var cancels = 0

        // تمثيل زرَّي الشاشة: يتشاركان بوابة واحدة كما في ShareConfirmPanel.
        if (once.tryFire()) proceeds += 1
        if (once.tryFire()) cancels += 1
        if (once.tryFire()) proceeds += 1

        assertEquals(1, proceeds)
        assertEquals(0, cancels)
    }

    @Test
    fun confirmButtonLabelsAreExactlyProceedAndCancel() {
        assertEquals("متابعة", ClipShareMessages.SHARE_PROCEED)
        assertEquals("إلغاء", ClipShareMessages.SHARE_CANCEL)
        assertTrue(ClipShareMessages.SHARE_WARNING.contains("سيغادر المحتوى مساحة هذا التطبيق"))
        assertTrue(ClipShareMessages.SHARE_WARNING.contains("قد يحتفظ التطبيق المستقبِل"))
    }

    // ---- فحوص نصية للمصدر (لا تثبت سلوك Android) ----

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
    fun sourceCaptureNotifiesThroughTheExistingManagerListeners() {
        val capture = read("clip/ClipCapture.kt")
        val flow = read("clip/CaptureFlow.kt")
        val manager = read("clip/ClipManager.kt")

        assertTrue(capture.contains("{ manager.notifyChanged() }"))
        assertTrue(flow.contains("if (ClipPolicy.changesList(result))"))
        // الإشعار داخل رد اكتمال الحفظ، لا قبله.
        assertTrue(section(flow, "save(value) { result ->", "private fun isHandled").contains("onChanged()"))
        // دمج الإشعارات المتقاربة في تحميل واحد.
        assertTrue(manager.contains("notifyPending.compareAndSet(false, true)"))
        assertTrue(manager.contains("notifyPending.set(false)"))
    }

    @Test
    fun sourceOpenListReloadsThroughTheListenerWithoutRebuildingThePanel() {
        val panel = read("clip/ClipboardPanel.kt")
        val reload = section(panel, "    fun reload() {", "    private fun applySnapshot")

        assertTrue(panel.contains("manager.addChangeListener(changeListener)"))
        assertTrue(panel.contains("manager.removeChangeListener(changeListener)"))
        assertFalse(reload.contains("ClipboardPanel("))
        // التمرير إلى الأعلى فقط إن كانت القائمة عند أعلاها أصلًا.
        assertTrue(reload.contains("if (atTop)"))
        assertEquals(1, Regex("setSelection\\(0\\)").findAll(reload).count())
    }

    @Test
    fun sourceSharePreparationIsCentralizedAfterViewerRemoval() {
        val viewerFile = File(root + "clip/ClipViewerPanel.kt")
        val engine = read("clip/ClipShareEngine.kt")
        val service = read("ime/ArabicImeService.kt")

        // الملف الكامل للعارض حُذف؛ لا نحاول قراءته ولا نستدعي توقيعاته القديمة.
        assertFalse("full viewer source must remain removed", viewerFile.exists())

        // إنشاء Intent النص/الملف وإنشاء ملف المشاركة تبقى في محرك التجهيز المركزي وحده.
        assertEquals(1, Regex("""ShareIntents\.textShare""").findAll(engine).count())
        assertEquals(1, Regex("""ShareIntents\.fileShare""").findAll(engine).count())
        assertEquals(1, Regex("""shareFiles\.createFrom""").findAll(engine).count())
        assertTrue(engine.contains("shareFiles.createFrom(source)"))
        assertTrue(service.contains("shareEngine.prepare(id)"))
        assertFalse(service.contains("ShareIntents."))
        assertFalse(service.contains("shareFiles.createFrom"))

        val sourceRoot = File("src/main/java")
        assertTrue("production source root missing", sourceRoot.isDirectory)
        val preparationPattern =
            Regex("""ShareIntents\.(textShare|fileShare)\s*\(|shareFiles\.createFrom\s*\(""")
        val preparationFiles = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { sourceFile ->
                preparationPattern.containsMatchIn(sourceFile.readText(Charsets.UTF_8))
            }
            .map { it.relativeTo(sourceRoot).invariantSeparatorsPath }
            .toSet()

        assertEquals(
            setOf("com/arabicsmart/keyboard/keyboard/clip/ClipShareEngine.kt"),
            preparationFiles
        )
    }

    @Test
    fun cardAndBarShareEntryPointsUseTheSameStandaloneConfirmation() {
        val clipboard = read("clip/ClipboardPanel.kt")
        val service = read("ime/ArabicImeService.kt")
        val engine = read("clip/ClipShareEngine.kt")
        val factory = read("clip/ClipRouterFactory.kt")
        val longPress = section(clipboard, "column.setOnLongClickListener {", "column.setOnClickListener")
        val moreButton = section(clipboard, "private fun moreButton(meta: ClipMeta)", "private enum class BarAction")
        val optionShare = section(clipboard, "private fun onOptionAction(action: OptionAction)", "private fun deleteFromOptions")
        val barShare = section(clipboard, "private fun onBarAction(action: BarAction)", "private fun openCard(id: Long)")
        val listEntry = section(service, "private fun showClipList()", "private fun closeClipPanels")
        val show = section(service, "private fun requestShare(id: Long)", "private fun startShare")
        val launch = section(service, "private fun launchShare", "private fun abortShare")
        val delivery = section(engine, "internal object ClipShareDelivery", "}")
        val lock = section(engine, "fun onVaultLocked()", "fun dispose()")
        val factoryLock = section(factory, "onVaultLocked = {", "onStateChanged =")

        // البطاقة الكبيرة والشريط الصغير مساران منفصلان، لكن كليهما يصل إلى callback المشاركة نفسه.
        assertTrue(longPress.contains("openCard(meta.id)"))
        assertFalse(longPress.contains("openOptions("))
        assertTrue(moreButton.contains("openOptions(meta.id, b)"))
        assertTrue(optionShare.contains("callbacks.onShare(id)"))
        assertTrue(barShare.contains("BarAction.SHARE -> { closeOptions(); callbacks.onShare(id) }"))
        assertTrue(listEntry.contains("override fun onShare(id: Long)"))
        assertTrue(listEntry.contains("requestShare(id)"))

        // واجهة الخدمة الحالية تقبل المعرّف فقط، وتعرض تأكيدًا مستقلًا قبل بدء التجهيز.
        assertEquals(1, Regex("""private fun requestShare\(id: Long\)""").findAll(service).count())
        assertFalse(service.contains("requestShare(state.clipId"))
        assertTrue(show.contains("ShareConfirmPanel("))
        assertFalse(show.contains("startActivity"))
        assertFalse(show.contains("openViewer("))
        assertTrue(show.contains("view.showExclusive(panel.view)"))
        assertEquals(1, Regex("""closeExclusive\(\)""").findAll(show).count())
        assertTrue(show.contains("if (shareFlow.cancel())"))
        assertTrue(show.contains("startShare(id)"))

        // يبقى تسليم التجهيز مركزيًا؛ لا تنشئ الخدمة Intent أو ملف مشاركة مباشرة.
        assertTrue(service.contains("shareEngine.prepare(id)"))
        assertFalse(service.contains("ShareIntents."))
        assertFalse(service.contains("shareFiles.createFrom"))

        // One final handoff in the service, and it is enclosed by the original SHARE ticket.
        assertEquals(1, Regex("""shareReturn\.begin\(""").findAll(service).count())
        assertEquals(1, Regex("""startActivity\(prepared\.intent\)""").findAll(service).count())
        assertTrue(launch.contains("ClipShareDelivery.deliver("))
        assertTrue(launch.contains("{ startActivity(prepared.intent) }"))
        assertFalse(launch.contains("startActivity(intent)"))
        assertTrue(delivery.contains("withAuthorizedEffect(context, clipId, ClipAccessOperation.SHARE)"))
        assertTrue(delivery.contains("startActivity()"))
        assertTrue(launch.contains("shareEngine.markLaunched(prepared)"))
        assertTrue(lock.contains("cancel()"))
        assertFalse("engine lock must not wipe handed-off files", lock.contains("deleteAll()"))
        assertFalse("factory live-lock callback must not wipe handed-off files", factoryLock.contains("deleteAll()"))
        assertTrue(factoryLock.contains("onVaultLocked()"))
        assertFalse("router factory must not instantiate ShareFiles for startup cleanup", factory.contains("ShareFiles("))
        assertFalse("router factory must not perform full share-file deletion", factory.contains("deleteAll()"))
        assertFalse("a closed vault does not establish that handed-off files are unowned", factory.contains("vault.exists() && vault.currentSession() == null"))
        assertTrue(engine.contains("pendingFiles.drainForDiscard()"))
    }

    @Test
    fun sourceConfirmScreenIsStandaloneAndOnlyAsksForADecision() {
        val panel = read("clip/ShareConfirmPanel.kt")

        assertTrue(panel.contains("ClipShareMessages.SHARE_WARNING"))
        assertTrue(panel.contains("ClipShareMessages.SHARE_PROCEED"))
        assertTrue(panel.contains("ClipShareMessages.SHARE_CANCEL"))
        assertTrue(panel.contains("decision.tryFire()"))
        assertFalse(panel.contains("ClipViewerPanel"))
        assertFalse(panel.contains("startActivity"))
        assertFalse(panel.contains("Intent"))
    }

    @Test
    fun sourceExclusiveLayerHidesWithoutRemovingAndRestoresAndSharesNoNewMechanism() {
        val view = read("KeyboardView.kt")
        val show = section(view, "    fun showExclusive", "    fun closeExclusive(): Boolean")
        val close = section(view, "    private fun closeExclusiveInternal(", "    fun isExclusiveShowing")

        assertTrue(show.contains("exclusiveHidden[child] = child.visibility"))
        assertTrue(show.contains("child.visibility = View.GONE"))
        assertTrue(show.contains("host.visibility = View.GONE"))
        assertFalse(show.contains("removeView("))
        assertTrue(close.contains("child.parent === this"))
        assertTrue(close.contains("previousVisibility"))
        assertTrue(close.contains("exclusiveHidden.clear()"))
    }

    @Test
    fun sourceClosingClipPanelsAlsoClosesTheConfirmation() {
        val service = read("ime/ArabicImeService.kt")
        val close = section(service, "private fun closeClipPanels", "private fun openEditScreen")

        assertTrue(close.contains("keyboardView?.closeExclusive()"))
    }

    @Test
    fun sourceNoLoggingWasAdded() {
        for (path in listOf(
            "clip/ShareConfirmPanel.kt", "clip/CaptureFlow.kt", "clip/ClipCapture.kt", "clip/ClipManager.kt"
        )) {
            assertFalse(path, Regex("\\bLog\\.").containsMatchIn(read(path)))
        }
    }
    @Test
    fun debugAllowsClipboardCaptureButReleaseAndExclusiveSurfacesRemainSecure() {
        // Debug: القائمة والبطاقة وشريط الخيارات قابلة للتصوير.
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false,
            allowClipboardCapture = true
        ))
        // Release: قائمة الحافظة محمية.
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false,
            allowClipboardCapture = false
        ))
        // تبقى شاشة PIN/المشاركة محمية في Debug لأن السطح الحصري سبب مستقل للحماية.
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = true,
            allowClipboardCapture = true
        ))
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = false, panelOpen = false, exclusiveOpen = true,
            allowClipboardCapture = true
        ))
        // اللوحات الحساسة الأخرى لا تُعامل كقائمة الحافظة حتى في Debug.
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = false, panelOpen = true, exclusiveOpen = false,
            allowClipboardCapture = true
        ))
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = false, panelOpen = false, exclusiveOpen = false,
            allowClipboardCapture = false
        ))

        val service = read("ime/ArabicImeService.kt")
        val sync = section(service, "private fun syncClipboardWindowSecurity()", "private fun closeExclusiveAndSync()")
        assertTrue(sync.contains("ImeWindowSecurityPolicy.requiresSecureFlag("))
        assertTrue(sync.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))

        val pin = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        val share = section(service, "private fun requestShare(", "private fun startShare(")
        assertTrue(pin.contains("keyboard.showExclusive(panel.view)"))
        assertTrue(pin.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("view.showExclusive(panel.view)"))
        assertTrue(share.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("view.closeExclusive()"))
    }

    @Test
    fun clipboardLegacyMigrationOnlyRunsAfterReconcileAndWithAnOpenSession() {
        val manager = read("clip/ClipManager.kt")
        val router = read("clip/ClipOperationRouter.kt")
        val maintenance = read("clip/ClipMigrationMaintenance.kt")
        val panel = read("clip/ClipboardPanel.kt")

        val start = section(manager, "fun start()", "private fun requestMaintenance()")
        val request = section(manager, "private fun requestMaintenance()", "internal fun executeDraftIo")
        val operations = section(manager, "private fun operations()", "internal fun issueClipOperation")
        val session = section(router, "override fun migrationSessionOpen()", "override fun legacyMigrationCandidates()")
        val runnerIndex = maintenance.indexOf("object ClipMigrationBatchRunner")
        assertTrue(runnerIndex >= 0)
        val runner = maintenance.substring(runnerIndex)

        assertTrue(start.contains("requestMaintenance()"))
        assertTrue(operations.contains("onVaultStateChanged = {"))
        assertTrue(operations.contains("notifyChanged()"))
        assertTrue(operations.contains("requestMaintenance()"))
        assertTrue(request.indexOf("current.reconcile()") < request.indexOf("current.migrationSessionOpen()"))
        assertTrue(request.contains("ClipMigrationBatchRunner.run(current)"))
        assertTrue(request.contains("if (report.migratedCount > 0)"))
        assertTrue(session.contains("if (!gate.encryptionStarted()) return false"))
        assertTrue(session.contains("gate.session()?.isOpen == true"))
        assertTrue(runner.contains("if (!operations.migrationSessionOpen())"))
        assertTrue(runner.contains("operations.migrateLegacyOne(id)"))
        assertFalse(panel.contains("migrateLegacyOne("))
        assertFalse(panel.contains("requestMaintenance()"))
    }


    @Test
    fun clipOptionsSessionSurvivesTemporaryHideAndShowButNotExplicitInvalidation() {
        val session = ClipOptionsSession()
        val firstToken = session.open(41L)

        // إخفاء الطبقة وإعادتها لا يستدعي close()؛ يظل الرمز والجلسة نفسهما صالحين.
        assertTrue(session.isCurrent(41L, firstToken))
        assertEquals(firstToken, session.tokenFor(41L))
        assertTrue(session.isCurrent(41L, firstToken))

        // فتح خيارات مقطع مختلف يبطل الرمز السابق.
        val secondToken = session.open(42L)
        assertFalse(session.isCurrent(41L, firstToken))
        assertTrue(session.isCurrent(42L, secondToken))

        // الإغلاق الصريح يبطل الرمز النشط (ويغطي مسار قفل الخزنة عبر closeOptions).
        session.close()
        assertFalse(session.isCurrent(42L, secondToken))
    }
    @Test
    fun clipboardRefreshRequestsCoalesceAndNewerRequestsInvalidateInFlightSnapshots() {
        val panel = read("clip/ClipboardPanel.kt")
        val reload = section(panel, "fun reload()", "private fun scheduleReload()")
        assertTrue(reload.contains("reloadRequested = true"))
        assertTrue(reload.contains("if (reloadInFlight) reloadGate.next()"))
        assertTrue(reload.contains("scheduleReload()"))

        val schedule = section(panel, "private fun scheduleReload()", "private fun applySnapshot")
        assertTrue(schedule.contains("reloadDispatchPending"))
        assertTrue(schedule.contains("reloadInFlight = true"))
        assertTrue(schedule.contains("val token = reloadGate.next()"))
        assertTrue(schedule.contains("reloadGate.isCurrent(token)"))
        assertTrue(schedule.contains("if (!disposed && reloadRequested) scheduleReload()"))
        assertTrue(panel.contains("if (!hasCurrentOptionsWindow(clipId)) return"))
    }

    @Test
    fun exclusiveOverlayHostVisibilityRestoresPriorStateOnlyForTheCurrentScreen() {
        val keyboard = read("KeyboardView.kt")
        val show = section(keyboard, "fun showExclusive(content: View)", "fun closeExclusive(): Boolean")
        val close = section(keyboard, "private fun closeExclusiveInternal(", "fun isExclusiveShowing(")
        assertTrue(show.contains("overlayVisibilityBeforeExclusive = host.visibility"))
        assertTrue(show.contains("host.visibility = View.GONE"))
        assertTrue(close.contains("if (expectedView != null && current !== expectedView) return false"))
        assertTrue(close.contains("if (child.parent === this) child.visibility = previousVisibility"))
        assertTrue(close.contains("imeOverlayHost?.visibility = previousOverlayVisibility"))
    }

}
