package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 8.2-B2-2 — حدود الربط (فحوص نصية على الكود بعد إزالة التعليقات): لا مسارات جانبية تتجاوز الموجّه. */
class ClipRoutingStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(root + path).readText(Charsets.UTF_8)

    private fun code(path: String): String = stripComments(read(path))

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var depth = 0

        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'

            if (depth > 0) {
                if (c == '/' && next == '*') {
                    depth++
                    i += 2
                } else if (c == '*' && next == '/') {
                    depth--
                    i += 2
                } else {
                    i++
                }
            } else if (c == '/' && next == '*') {
                depth = 1
                i += 2
            } else if (c == '/' && next == '/') {
                while (i < source.length && source[i] != '\n') i++
            } else if (c == '"' || c == '\'') {
                out.append(c)
                i++
                while (i < source.length && source[i] != c) {
                    if (source[i] == '\\' && i + 1 < source.length) {
                        out.append(source[i])
                        i++
                    }
                    out.append(source[i])
                    i++
                }
                if (i < source.length) {
                    out.append(c)
                    i++
                }
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private val repositoryNames = listOf("ClipRepository", "SecureClipRepository", "ClipBodyFiles", "EncryptedBodyFiles")

    @Test
    fun noActivityServiceOrPanelTouchesARepositoryDirectly() {
        val callers = listOf(
            "ime/ArabicImeService.kt",
            "settings/ClipEditActivity.kt",
            "settings/SettingsActivity.kt",
            "settings/ProtectionActivity.kt",
            "clip/ClipboardPanel.kt",
            "clip/ClipShareEngine.kt",
            "clip/ClipEditSession.kt",
            "clip/ClipCapture.kt",
            "clip/CaptureFlow.kt",
            "clip/ClipManager.kt"
        )
        for (path in callers) {
            val text = code(path)
            for (name in repositoryNames) assertFalse("$path references $name", text.contains(name))
        }
    }

    @Test
    fun theManagerRunsEveryOperationThroughTheRouterOnItsSingleExecutor() {
        val manager = code("clip/ClipManager.kt")
        assertTrue(manager.contains("fun <T> run(work: (ClipOperations) -> T"))
        assertTrue(manager.contains("fun <T> runWithDenial("))
        assertTrue(manager.contains("onVaultStateChanged = {"))
        assertTrue(manager.contains("requestMaintenance()"))
        assertTrue(manager.contains("fun addVaultLockListener(listener: () -> Unit)"))
        assertEquals(1, Regex("Executors\\.newSingleThreadExecutor").findAll(manager).count())
        assertTrue(manager.contains("ClipMigrationBatchRunner.run(current)"))
        assertTrue(manager.contains("maintenanceQueued"))
        assertFalse(manager.contains("SqliteClipStorage"))
        assertFalse(manager.contains("VaultManager"))
        assertFalse(manager.contains("Log."))
        val run = manager.substring(manager.indexOf("fun <T> run("), manager.indexOf("fun recordAction"))
        assertTrue(run.contains("executor.execute"))
        assertTrue(run.indexOf("executor.execute") < run.indexOf("operations()"))
    }

    @Test
    fun theRouterIsBuiltOnlyInTheFactoryAndItsInputsAreTheSingleDatabase() {
        val factory = code("clip/ClipRouterFactory.kt")
        assertTrue(factory.contains("ClipOperationRouter("))
        assertEquals(1, Regex("SqliteClipStorage\\(").findAll(factory).count())
        assertTrue(factory.contains("vault.exists()"))
        assertTrue(factory.contains("vault.currentSession()"))
        for (path in listOf("ime/ArabicImeService.kt", "settings/ClipEditActivity.kt", "clip/ClipManager.kt", "clip/ClipboardPanel.kt")) {
            assertFalse(path, code(path).contains("ClipOperationRouter("))
        }
    }

    @Test
    fun theRouterDecidesFromStorageStateAndTheVaultNotFromThePinToggle() {
        val router = code("clip/ClipOperationRouter.kt")
        assertTrue(router.contains("gate.encryptionStarted()"))
        assertTrue(router.contains("gate.session()"))
        assertFalse(router.contains("ClipSettings"))
        assertFalse(router.contains("settings."))
        assertFalse(router.contains("Log."))
        assertTrue(router.contains("secure.createClip("))
        assertTrue(router.contains("secure.migrateOne("))
        assertTrue(router.contains("StorageState.PENDING"))
    }

    @Test
    fun legacyRepositoryAllowsOnlyLegacyBodiesAndRejectsEncryptedOrPendingRows() {
        val repo = code("clip/ClipRepository.kt")
        val updateStart = repo.indexOf("fun updateText")
        assertTrue("updateText must exist", updateStart >= 0)
        val updateEnd = repo.indexOf("\n    fun ", updateStart + 1).let { if (it < 0) repo.length else it }
        val updateBody = repo.substring(updateStart, updateEnd)
        assertTrue("updateText must reject ACTIVE rows", updateBody.contains("isEncrypted(meta)"))

        for (fn in listOf("fun readText", "fun openBody")) {
            val start = repo.indexOf(fn)
            assertTrue("$fn must exist", start >= 0)
            val end = repo.indexOf("\n    fun ", start + fn.length).let { if (it < 0) repo.length else it }
            val body = repo.substring(start, end)
            assertTrue("$fn must allow only LEGACY_PLAINTEXT", body.contains("meta.storageState != StorageState.LEGACY_PLAINTEXT"))
            assertTrue("$fn must explicitly reject PENDING", body.contains("StorageState.PENDING"))
        }
    }

    @Test
    fun nothingForbiddenWasAddedByThisBatch() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertFalse(manifest.contains("INTERNET"))
        assertFalse(manifest.contains("READ_MEDIA"))
        assertFalse(manifest.contains("READ_EXTERNAL_STORAGE"))
        for (path in listOf("clip/ClipOperationRouter.kt", "clip/ClipOperations.kt", "clip/ClipRouterFactory.kt", "clip/SecureClipRepository.kt")) {
            val text = code(path)
            assertFalse(path, text.contains("MediaStore"))
            assertFalse(path, text.contains("ContentObserver"))
            assertFalse(path, text.contains("primaryClip"))
            assertFalse(path, text.contains("ClipboardManager"))
            assertFalse(path, Regex("\\bLog\\.").containsMatchIn(text))
        }
    }
    @Test
    fun clipGenerationBoundaryOwnsStateAndBodySourceMutations() {
        val authority = code("clip/ClipAccessAuthority.kt")
        val legacy = code("clip/ClipRepository.kt")
        val secure = code("clip/SecureClipRepository.kt")
        val reconcile = code("clip/ClipReconcileExecutor.kt")
        val sqlite = code("clip/SqliteClipStorage.kt")
        val rows = code("clip/SecureRowStorage.kt")

        assertTrue(authority.contains("clipGenerations"))
        assertTrue(authority.contains("BigInteger"))
        assertTrue(authority.contains("withStorageMutation"))
        assertTrue(authority.contains("metadataLookup?.invoke(clipId)"))
        assertTrue(authority.contains("issued.clipGeneration != generationOf(clipId)"))

        assertTrue(legacy.contains("storage.insert(row)"))
        assertTrue(legacy.contains("changed(inserted)"))
        assertTrue(legacy.contains("storage.updateContent(id, update)"))
        assertTrue(legacy.contains("for (snapshot in storage.all())"))
        assertTrue(legacy.contains("fun clearAll()"))

        assertTrue(secure.contains("fun clearAll(session: VaultSession? = null)"))
        assertTrue(secure.contains("for (snapshot in storage.all())"))
        assertTrue(secure.contains("matchesPending"))
        assertTrue(secure.contains("pending.fileIdHex != fileIdHex(fileId)"))
        assertTrue(secure.contains("current.bodyFile != sourceName"))
        assertTrue(secure.contains("rows.reserveCreate"))
        assertTrue(secure.contains("rows.activateCreate"))
        assertTrue(secure.contains("rows.beginMigration"))
        assertTrue(secure.contains("rows.activateMigration"))
        assertTrue(secure.contains("rows.abortMigration"))
        assertTrue(secure.contains("rows.replaceActiveContent"))
        assertFalse(secure.contains("authority.revoke("))

        assertTrue(reconcile.contains("authority.withStorageMutation"))
        assertTrue(reconcile.contains("expectedRows"))
        assertFalse(sqlite.contains("setLockedAndWrap"))
        assertFalse(rows.contains("setLockedAndWrap"))
    }

    @Test
    fun optionsCardReadsOpenBodyOnlyThroughTheExistingAuthorizedManagerRoute() {
        val panel = code("clip/ClipboardPanel.kt")
        val manager = code("clip/ClipManager.kt")
        val router = code("clip/ClipOperationRouter.kt")
        val publicOperations = code("clip/ClipOperations.kt")
        val shareEngine = code("clip/ClipShareEngine.kt")

        assertTrue(panel.contains("CompactPreview.buildLockedCardPreview("))
        assertTrue(panel.contains("private fun openCard(id: Long)"))
        assertFalse(panel.contains("private fun openOptions(id: Long)"))
        val cardStart = panel.indexOf("private fun openCard(id: Long)")
        val cardEnd = panel.indexOf("private fun showLockedPreviewLimit()", cardStart)
        assertTrue(cardStart >= 0 && cardEnd > cardStart)
        val card = panel.substring(cardStart, cardEnd)
        assertTrue(card.contains("refreshOptionsBody(current)"))

        val loadStart = panel.indexOf("private fun loadUnlockedOptionsText(")
        val guardStart = panel.indexOf("private fun isCurrentOptionsTextRequest(", loadStart)
        assertTrue(loadStart >= 0 && guardStart > loadStart)
        val load = panel.substring(loadStart, guardStart)
        assertTrue(load.contains("manager.run({ operations ->"))
        assertTrue(load.indexOf("operations.meta(id)") < load.indexOf("operations.readText(id)"))
        assertTrue(load.indexOf("operations.readText(id)") < load.lastIndexOf("operations.meta(id)"))

        val lockedStart = panel.indexOf("private fun applyLockedOptionsPreview(")
        val lockedEnd = panel.indexOf("private fun loadUnlockedOptionsText(", lockedStart)
        assertTrue(lockedStart >= 0 && lockedEnd > lockedStart)
        val lockedPreview = panel.substring(lockedStart, lockedEnd)
        assertFalse(lockedPreview.contains("readText("))
        assertFalse(lockedPreview.contains("openBody("))

        val refreshStart = panel.indexOf("private fun refreshOptionsBody(")
        val refreshEnd = panel.indexOf("private fun optionButton(", refreshStart)
        assertTrue(refreshStart >= 0 && refreshEnd > refreshStart)
        val refresh = panel.substring(refreshStart, refreshEnd)
        assertTrue(refresh.indexOf("if (meta.locked)") < refresh.indexOf("loadUnlockedOptionsText(meta)"))

        assertFalse(panel.contains("ClipAccessOperation.PUBLISH_TEXT"))
        assertFalse(panel.contains("issueClipOperation"))
        assertFalse(panel.contains("openBody("))
        assertFalse(panel.contains("ClipViewerPanel"))
        assertTrue(manager.contains("ClipAuthorizedOperations"))
        assertTrue(router.contains("ClipAuthorizedOperations"))
        assertTrue(router.contains("val session = if (gate.encryptionStarted())"))
        assertTrue(router.contains("gate.session() ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)"))
        assertTrue(router.contains("secure.clearAll(session)"))
        assertTrue(shareEngine.contains("manager.issueClipOperation(clipId, ClipAccessOperation.SHARE)"))
        assertFalse(publicOperations.contains("ClipOperationContext"))
        assertFalse(publicOperations.contains("ClipAuthorizedOperations"))
    }

    @Test
    fun operationTicketsStayOpaqueAndTheRouterDelegatesToTheSecureRepository() {
        val context = code("clip/ClipAuthorizedOperations.kt")
        val secure = code("clip/SecureClipRepository.kt")
        val router = code("clip/ClipOperationRouter.kt")
        val factory = code("clip/ClipRouterFactory.kt")
        val reconcile = code("clip/ClipReconcileExecutor.kt")

        assertTrue(context.contains("private val ticket: ClipAccessTicket"))
        assertFalse(context.contains("internal val ticket"))
        assertTrue(secure.contains("authority.issueTicket(clipId, operation, session)"))
        assertTrue(secure.contains("context.withAuthorizedEffect(authority, clipId, operation, block)"))
        assertTrue(router.contains("val session = if (gate.encryptionStarted())"))
        assertTrue(router.contains("secure.beginAuthorizedOperation(clipId, operation, session)"))
        assertTrue(router.contains("secure.withAuthorizedEffect(context, clipId, operation, block)"))
        assertFalse(router.contains("ClipAccessAuthority"))
        assertTrue(factory.contains("ClipOperationRouter(storage, legacy, secure, bodies, VaultClipGate(vault))"))
        assertTrue(reconcile.contains("authority: ClipAccessAuthority,"))
        assertTrue(reconcile.contains("expectedRows: Map<Long, ClipMeta>"))
        assertFalse(reconcile.contains("authority != null"))
        assertFalse(reconcile.contains("storage.inTransaction"))
    }


    @Test
    fun pasteRevalidatesTheOriginalTicketAtEachCommitTextBoundary() {
        val service = code("ime/ArabicImeService.kt")
        val paster = code("clip/ClipPaster.kt")
        val committer = code("clip/ChunkCommitter.kt")
        val paste = service.substring(
            service.indexOf("private fun pasteClip"),
            service.indexOf("override fun onStopPasteClick")
        )
        assertTrue(paste.contains("issueClipOperation(id, ClipAccessOperation.PASTE)"))
        assertTrue(paste.indexOf("issueClipOperation") < paste.indexOf("work = { it.readText(id) }"))
        assertTrue(paste.contains("authorization.context"))
        assertTrue(paster.contains("ChunkCommitter.commit(ic, chunk) { commit ->"))
        assertTrue(paster.contains("ClipAccessOperation.PASTE"))
        assertTrue(committer.contains("accepted = authorizeCommit {"))
        assertTrue(committer.contains("commitAttempted = true"))
    }

    @Test
    fun shareRevalidatesTheOriginalTicketAtTheFinalStartActivityBoundary() {
        val service = code("ime/ArabicImeService.kt")
        val engine = code("clip/ClipShareEngine.kt")
        val share = service.substring(
            service.indexOf("private fun startShare"),
            service.indexOf("private fun abortShare")
        )
        assertTrue(engine.contains("manager.issueClipOperation(clipId, ClipAccessOperation.SHARE)"))
        assertTrue(engine.contains("Result.Ready(intent, context, file)"))
        assertTrue(engine.contains("pendingFiles"))
        assertTrue(engine.contains("fun discard(result: Result.Ready)"))
        assertTrue(engine.contains("fun onVaultLocked()"))
        assertTrue(share.contains("ClipShareDelivery.deliver("))
        assertTrue(share.contains("clipManager.withAuthorizedEffect(context, id, operation, effect)"))
        assertTrue(share.contains("startActivity(prepared.intent)"))
        assertTrue(share.contains("shareEngine.discard(prepared)"))
        assertTrue(share.contains("shareEngine.markLaunched(prepared)"))

        val request = service.substring(
            service.indexOf("private fun requestShare"),
            service.indexOf("private fun startShare")
        )
        assertTrue(request.contains("ShareConfirmPanel("))
        assertTrue(request.contains("override fun onProceed()"))
        assertTrue(request.contains("startShare(id)"))
        assertTrue(request.contains("override fun onCancel()"))
        assertTrue(request.contains("shareFlow.cancel()"))

        val delivery = engine.substring(engine.indexOf("internal object ClipShareDelivery"))
        val effectStart = delivery.indexOf("withAuthorizedEffect(context, clipId, ClipAccessOperation.SHARE)")
        val start = delivery.indexOf("startActivity()", effectStart)
        val launched = delivery.indexOf("launched = true", start)
        val launchGuard = delivery.indexOf("if (!launched) return false", launched)
        val record = delivery.indexOf("recordShare()", launchGuard)
        assertTrue(effectStart >= 0)
        assertTrue(start > effectStart)
        assertTrue(launched > start)
        assertTrue(launchGuard > launched)
        assertTrue(record > launchGuard)

        val failedDelivery = share.indexOf("if (!launched)")
        val discardAfterFailure = share.indexOf("shareEngine.discard(prepared)", failedDelivery)
        val abortAfterFailure = share.indexOf("abortShare(ticket, ClipShareMessages.SHARE_FAILED)", failedDelivery)
        assertTrue(failedDelivery >= 0)
        assertTrue(discardAfterFailure > failedDelivery)
        assertTrue(abortAfterFailure > discardAfterFailure)
    }

}
