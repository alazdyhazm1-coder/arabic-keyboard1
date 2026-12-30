package com.arabicsmart.keyboard.ime

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipBodyFiles
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.clip.ClipDekRecoveryKeyProvider
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOperationRouter
import com.arabicsmart.keyboard.clip.ClipPinAction
import com.arabicsmart.keyboard.clip.ClipPinResult
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.EncryptedBodyFiles
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.SecureClipRepository
import com.arabicsmart.keyboard.clip.SqliteClipStorage
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.clip.VaultClipGate
import com.arabicsmart.keyboard.clip.VaultManagerClipAccessGuard
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeySizes
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.KeyboardView
import com.arabicsmart.keyboard.clip.ClipboardPanel
import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.DeviceKeyProvider
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.HmacKey
import com.arabicsmart.keyboard.vault.SystemWallClock
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPinPanel
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * تكامل واجهة PIN الفعلية مع ClipManager/Router وSQLite والتشفير.
 * لا يشغّل ArabicImeService ولا يدّعي اختبار دورة حياة InputMethodService.
 */
class PinIntegrationHostActivity : Activity() {
    lateinit var inputRoot: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inputRoot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        setContentView(
            inputRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }
}

private const val TEST_PIN = "864209"
private const val WRONG_PIN = "111111"
private const val TEST_BODY =
    "PIN-INTEGRATION-PRIVATE-BODY::" +
        "This deliberately long fixture text verifies encrypted storage, hidden previews, " +
        "and exact body recovery across multiple permanent lock transitions."
private const val TIMEOUT_SECONDS = 30L

private fun awaitVaultOutcome(operation: ((VaultOutcome) -> Unit) -> Unit): VaultOutcome {
    val result = AtomicReference<VaultOutcome>()
    val latch = CountDownLatch(1)
    operation {
        result.set(it)
        latch.countDown()
    }
    check(latch.await(30L, TimeUnit.SECONDS))
    return checkNotNull(result.get())
}

@RunWith(AndroidJUnit4::class)
class ClipPinIntegrationInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun realClipboardAndPinUiRunThreeEncryptedLockUnlockCycles() {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.context, PinIntegrationHostActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as PinIntegrationHostActivity

        val fixtureRoot = File(
            activity.cacheDir,
            "clip-pin-integration-" + UUID.randomUUID().toString()
        ).apply {
            check(mkdirs())
        }
        val fixture = Fixture.create(activity, fixtureRoot)
        val saved = awaitManager(fixture.manager) { it.saveFromEditor(TEST_BODY) }
        assertTrue(saved is SaveResult.Saved)
        val clipId = (saved as SaveResult.Saved).id
        val initialMeta = fixture.storage.getIncludingHidden(clipId)
        assertNotNull(initialMeta)
        assertEquals(StorageState.ACTIVE, initialMeta!!.storageState)
        assertEquals(BodyFormat.ENCRYPTED_V1, initialMeta.formatVersion)
        assertFalse(initialMeta.locked)
        assertEncryptedBody(fixture, initialMeta)

        val driverRef = AtomicReference<PinUiDriver>()
        val uiRef = AtomicReference<UiTree>()

        instrumentation.runOnMainSync {
            val inputRoot = activity.inputRoot
            val overlayHost = FrameLayout(activity).apply {
                isClickable = false
                isFocusable = false
                visibility = View.VISIBLE
            }
            val overlayLayer = FrameLayout(activity).apply {
                visibility = View.INVISIBLE
            }
            overlayHost.addView(
                overlayLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val keyboard = KeyboardView(activity, NoopKeyboardListener(), overlayHost)
            inputRoot.addView(
                keyboard,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            inputRoot.addView(
                overlayHost,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val clipboard = ClipboardPanel(
                activity,
                { KeyboardTheme.DEFAULT },
                fixture.manager,
                object : ClipboardPanel.Callbacks {
                    override fun onBack() = Unit
                    override fun onNewClip() = Unit
                    override fun onPaste(id: Long) = Unit
                    override fun onEdit(id: Long) = Unit
                    override fun onShare(id: Long) = Unit
                    override fun onLock(id: Long) {
                        driverRef.get().open(id, ClipPinAction.LOCK)
                    }
                    override fun onUnlock(id: Long) {
                        driverRef.get().open(id, ClipPinAction.UNLOCK)
                    }
                },
                overlayHost,
                overlayLayer
            )
            keyboard.showPanel(clipboard.view)

            val driver = PinUiDriver(
                activity,
                instrumentation,
                fixture,
                keyboard,
                clipboard
            )
            driverRef.set(driver)
            uiRef.set(
                UiTree(
                    inputRoot,
                    keyboard,
                    overlayHost,
                    overlayLayer,
                    clipboard,
                    inputRoot.getChildAt(0),
                    inputRoot.getChildAt(1),
                    overlayHost.visibility,
                    activity
                )
            )
        }

        val ui = uiRef.get()
        val driver = driverRef.get()
        assertNotNull(ui)
        assertNotNull(driver)

        try {
            awaitPanelRefresh(fixture.manager)
            repeatLayout(ui!!.inputRoot)
            assertInputTreeStable(ui)
            val listRowRef = AtomicReference<View>()
            instrumentation.runOnMainSync {
                listRowRef.set(findLongClickableWithDescendantTag(ui.clipboard.view, clipId))
                assertNotNull(listRowRef.get())
                assertTrue(listRowRef.get().performLongClick())
            }
            repeatLayout(ui.inputRoot)
            val originalOptionsTokenRef = AtomicReference<Long?>()
            instrumentation.runOnMainSync {
                originalOptionsTokenRef.set(ui.clipboard.optionsSessionTokenForPin(clipId))
            }
            val originalOptionsToken = originalOptionsTokenRef.get()
            assertNotNull(originalOptionsToken)

            for (cycle in 0 until 3) {
                clickLockOption(ui, driver, clipId, locked = false)

                if (cycle == 0) {
                    val beforeWrongLock = fixture.storage.getIncludingHidden(clipId)!!
                    val beforeWrongLockFile = encryptedFile(fixture, beforeWrongLock).readBytes()
                    val wrongLock = driver.enterPin(WRONG_PIN)
                    assertWrongPin(wrongLock)
                    assertTrue(driver.isPinStillShowing())
                    assertEquals(beforeWrongLock, fixture.storage.getIncludingHidden(clipId))
                    assertArrayEquals(
                        beforeWrongLockFile,
                        encryptedFile(fixture, beforeWrongLock).readBytes()
                    )
                    assertEquals(false, fixture.storage.getIncludingHidden(clipId)!!.locked)
                    assertPinOverlayState(ui, driver)
                }

                val locked = driver.enterPin(TEST_PIN)
                assertPinSuccess(locked)
                awaitPanelRefresh(fixture.manager)
                repeatLayout(ui.inputRoot)
                assertInputTreeStable(ui)
                val lockedToken = AtomicReference<Long?>()
                instrumentation.runOnMainSync {
                    lockedToken.set(ui.clipboard.optionsSessionTokenForPin(clipId))
                }
                assertEquals(originalOptionsToken, lockedToken.get())
                assertLockedStateAndUi(fixture, ui, clipId)
                assertEncryptedBody(fixture, fixture.storage.getIncludingHidden(clipId)!!)
                assertBodyReadDenied(fixture.manager, clipId)

                clickLockOption(ui, driver, clipId, locked = true)

                if (cycle == 0) {
                    val beforeWrongUnlock = fixture.storage.getIncludingHidden(clipId)!!
                    val beforeWrongUnlockFile = encryptedFile(fixture, beforeWrongUnlock).readBytes()
                    val wrongUnlock = driver.enterPin(WRONG_PIN)
                    assertWrongPin(wrongUnlock)
                    assertTrue(driver.isPinStillShowing())
                    assertEquals(beforeWrongUnlock, fixture.storage.getIncludingHidden(clipId))
                    assertArrayEquals(
                        beforeWrongUnlockFile,
                        encryptedFile(fixture, beforeWrongUnlock).readBytes()
                    )
                    assertEquals(true, fixture.storage.getIncludingHidden(clipId)!!.locked)
                    assertPinOverlayState(ui, driver)
                }

                val unlocked = driver.enterPin(TEST_PIN)
                assertPinSuccess(unlocked)
                awaitPanelRefresh(fixture.manager)
                repeatLayout(ui.inputRoot)
                assertInputTreeStable(ui)
                val unlockedToken = AtomicReference<Long?>()
                instrumentation.runOnMainSync {
                    unlockedToken.set(ui.clipboard.optionsSessionTokenForPin(clipId))
                }
                assertEquals(originalOptionsToken, unlockedToken.get())

                val openedMeta = fixture.storage.getIncludingHidden(clipId)!!
                assertEquals(StorageState.ACTIVE, openedMeta.storageState)
                assertEquals(BodyFormat.ENCRYPTED_V1, openedMeta.formatVersion)
                assertFalse(openedMeta.locked)
                assertEncryptedBody(fixture, openedMeta)
                val reopenedText = awaitManager(fixture.manager) {
                    it.readText(clipId)
                        ?: throw AssertionError("Expected clip body after successful unlock")
                }
                assertEquals(TEST_BODY, reopenedText)
            }
        } finally {
            instrumentation.runOnMainSync {
                driverRef.get()?.dispose()
                val tree = uiRef.get()
                if (tree != null) {
                    tree.clipboard.dispose()
                    if (tree.keyboard.isExclusiveOpen()) {
                        tree.keyboard.closeExclusive()
                    }
                    tree.keyboard.closePanel()
                    tree.activityFinish()
                } else {
                    activity.finish()
                }
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun clickLockOption(ui: UiTree, driver: PinUiDriver, clipId: Long, locked: Boolean) {
        val description = if (locked) "فتح قفل المقطع" else "قفل المقطع"
        instrumentation.runOnMainSync {
            val action = findByContentDescription(ui.overlayLayer, description)
            assertNotNull(action)
            assertTrue(action!!.performClick())
            assertTrue(driver.isPinPanelAttached())
            assertTrue(ui.keyboard.isExclusiveShowing(driver.currentPanelView()!!))
        }
        assertPinOverlayState(ui, driver)
        val sessionCurrent = AtomicBoolean(false)
        instrumentation.runOnMainSync {
            sessionCurrent.set(ui.clipboard.isOptionsSessionCurrent(clipId, driver.optionsToken()!!))
        }
        assertTrue(sessionCurrent.get())
    }

    private fun assertWrongPin(attempt: PinAttempt) {
        assertTrue(
            attempt.result is ClipPinResult.VaultFailure &&
                (attempt.result as ClipPinResult.VaultFailure).error == VaultError.WRONG_PIN
        )
        assertTrue(attempt.submittedPinCleared)
        assertTrue(attempt.panelDigitsCleared)
        assertTrue(attempt.callbackOnMain)
        assertFalse(attempt.closedExclusiveView)
        assertTrue(attempt.optionsSessionPreserved)
    }

    private fun assertPinSuccess(attempt: PinAttempt) {
        assertSame(ClipPinResult.Success, attempt.result)
        assertTrue(attempt.submittedPinCleared)
        assertTrue(attempt.panelDigitsCleared)
        assertTrue(attempt.callbackOnMain)
        assertTrue(attempt.closedExclusiveView)
        assertTrue(attempt.optionsSessionPreserved)
    }

    private fun assertPinOverlayState(ui: UiTree, driver: PinUiDriver) {
        instrumentation.runOnMainSync {
            assertTrue(driver.isPinPanelAttached())
            assertTrue(ui.keyboard.isExclusiveShowing(driver.currentPanelView()!!))
            assertEquals(View.GONE, ui.overlayHost.visibility)
            assertSame(ui.inputRoot, ui.keyboard.parent)
            assertSame(ui.inputRoot, ui.overlayHost.parent)
            assertSame(ui.overlayHost, ui.overlayLayer.parent)
            assertEquals(2, ui.inputRoot.childCount)
            assertSame(ui.originalKeyboardChild, ui.inputRoot.getChildAt(0))
            assertSame(ui.originalOverlayChild, ui.inputRoot.getChildAt(1))
        }
        repeatLayout(ui.inputRoot)
    }

    private fun assertInputTreeStable(ui: UiTree) {
        instrumentation.runOnMainSync {
            assertEquals(2, ui.inputRoot.childCount)
            assertSame(ui.originalKeyboardChild, ui.inputRoot.getChildAt(0))
            assertSame(ui.originalOverlayChild, ui.inputRoot.getChildAt(1))
            assertSame(ui.inputRoot, ui.keyboard.parent)
            assertSame(ui.inputRoot, ui.overlayHost.parent)
            assertSame(ui.overlayHost, ui.overlayLayer.parent)
            assertEquals(ui.originalHostVisibility, ui.overlayHost.visibility)
            assertFalse(ui.keyboard.isExclusiveOpen())
        }
        repeatLayout(ui.inputRoot)
    }

    private fun assertLockedStateAndUi(fixture: Fixture, ui: UiTree, clipId: Long) {
        val meta = fixture.storage.getIncludingHidden(clipId)!!
        assertEquals(StorageState.ACTIVE, meta.storageState)
        assertEquals(BodyFormat.ENCRYPTED_V1, meta.formatVersion)
        assertTrue(meta.locked)
        val snapshot = awaitManager(fixture.manager) { it.snapshot() }
        val visible = snapshot.items.firstOrNull { it.id == clipId }
        assertNotNull(visible)
        assertTrue(visible!!.locked)
        assertFalse(visible.preview.contains(TEST_BODY))
        instrumentation.runOnMainSync {
            val rowText = ui.clipboard.view.findViewWithTag<View>(clipId)
            assertNotNull(rowText)
            assertTrue(rowText!!.isShown)
            assertFalse(containsFullBodyText(ui.clipboard.view))
            assertFalse(containsFullBodyText(ui.overlayLayer))
        }
    }

    private fun assertBodyReadDenied(manager: ClipManager, clipId: Long) {
        val denial = AtomicReference<com.arabicsmart.keyboard.clip.ClipAccessDeniedException.Reason?>()
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        manager.runWithDenial(
            { it.readText(clipId) },
            { denial.set(it) },
            {
                result.set(it)
                latch.countDown()
            }
        )
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertNull(result.get())
        assertNotNull(denial.get())
    }

    private fun assertEncryptedBody(fixture: Fixture, meta: ClipMeta) {
        val bytes = encryptedFile(fixture, meta).readBytes()
        assertFalse(containsBytes(bytes, TEST_BODY.toByteArray(Charsets.UTF_8)))
    }

    private fun encryptedFile(fixture: Fixture, meta: ClipMeta): File =
        File(File(fixture.clipRoot, "enc"), meta.bodyFile)

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..(haystack.size - needle.size)) {
            var match = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }

    private fun containsFullBodyText(view: View): Boolean {
        if (view is TextView && view.text?.toString()?.contains(TEST_BODY) == true) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (containsFullBodyText(view.getChildAt(index))) return true
            }
        }
        return false
    }

    private fun findLongClickableWithDescendantTag(root: View, tag: Long): View? {
        if (root.isLongClickable && containsTag(root, tag)) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                val match = findLongClickableWithDescendantTag(root.getChildAt(index), tag)
                if (match != null) return match
            }
        }
        return null
    }

    private fun containsTag(root: View, tag: Long): Boolean {
        if (root.tag == tag) return true
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                if (containsTag(root.getChildAt(index), tag)) return true
            }
        }
        return false
    }

    private fun findByContentDescription(root: View, description: String): View? {
        if (root.contentDescription?.toString() == description) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                val match = findByContentDescription(root.getChildAt(index), description)
                if (match != null) return match
            }
        }
        return null
    }

    private fun findDigitButton(root: View, digit: Char): View? =
        findByContentDescription(root, "رقم " + digit)

    private fun repeatLayout(root: View) {
        instrumentation.runOnMainSync {
            val width = root.width.takeIf { it > 0 } ?: root.resources.displayMetrics.widthPixels
            val height = root.height.takeIf { it > 0 } ?: root.resources.displayMetrics.heightPixels
            val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            repeat(3) {
                root.requestLayout()
                root.measure(widthSpec, heightSpec)
                root.layout(0, 0, width, height)
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun awaitPanelRefresh(manager: ClipManager) {
        instrumentation.waitForIdleSync()
        val latch = CountDownLatch(1)
        manager.run({ it.snapshot() }) { latch.countDown() }
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
    }

    private fun <T : Any> awaitManager(manager: ClipManager, work: (com.arabicsmart.keyboard.clip.ClipOperations) -> T): T {
        val result = AtomicReference<T>()
        val latch = CountDownLatch(1)
        manager.run(work) {
            if (it != null) result.set(it)
            latch.countDown()
        }
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return result.get()
    }

    private class PinUiDriver(
        private val context: Context,
        private val instrumentation: android.app.Instrumentation,
        private val fixture: Fixture,
        private val keyboard: KeyboardView,
        private val clipboard: ClipboardPanel
    ) {
        private val currentPanel = AtomicReference<VaultPinPanel>()
        private val action = AtomicReference<ClipPinAction>()
        private val expectedClipId = AtomicReference<Long>()
        private val optionsSession = AtomicReference<Long>()
        private val attemptLatch = AtomicReference<CountDownLatch>()
        private val attemptResult = AtomicReference<ClipPinResult>()
        private val submittedCleared = AtomicBoolean(false)
        private val panelDigitsCleared = AtomicBoolean(false)
        private val closedExclusiveView = AtomicBoolean(false)
        private val optionsSessionPreserved = AtomicBoolean(false)
        private val callbackOnMain = AtomicBoolean(false)

        fun open(clipId: Long, requestedAction: ClipPinAction) {
            check(Looper.myLooper() == Looper.getMainLooper())
            val token = clipboard.optionsSessionTokenForPin(clipId)
                ?: throw AssertionError("options session missing before PIN")
            val previousToken = optionsSession.get()
            if (previousToken == null) {
                optionsSession.set(token)
            } else {
                check(previousToken == token)
            }
            expectedClipId.set(clipId)
            action.set(requestedAction)

            val holder = AtomicReference<VaultPinPanel>()
            val panel = VaultPinPanel(
                context,
                { KeyboardTheme.DEFAULT },
                object : VaultPinPanel.Callbacks {
                    override fun onUnlock(pin: CharArray) {
                        val activePanel = holder.get()
                        val latch = attemptLatch.get()
                            ?: throw AssertionError("PIN attempt latch missing")
                        fixture.manager.runPinOperation(
                            expectedClipId.get(),
                            action.get(),
                            pin
                        ) { result ->
                            attemptResult.set(result)
                            submittedCleared.set(pin.all { it == '\u0000' })
                            panelDigitsCleared.set(activePanelDigitsCleared(activePanel))
                            callbackOnMain.set(Looper.myLooper() == Looper.getMainLooper())

                            if (result === ClipPinResult.Success) {
                                closedExclusiveView.set(keyboard.closeExclusive(activePanel.view))
                                activePanel.dispose()
                                val id = expectedClipId.get()
                                clipboard.refreshOptionsAfterPin(id)
                                val expected = optionsSession.get()
                                optionsSessionPreserved.set(
                                    expected != null && clipboard.isOptionsSessionCurrent(id, expected)
                                )
                            } else {
                                val pinFailure = result as? ClipPinResult.VaultFailure
                                fixture.vault.refresh { state ->
                                    if (pinFailure != null) {
                                        activePanel.showOutcome(
                                            VaultOutcome(pinFailure.error, pinFailure.retryAfterMillis, state.state)
                                        )
                                    } else {
                                        activePanel.showState(state.state)
                                    }
                                }
                                closedExclusiveView.set(false)
                                val id = expectedClipId.get()
                                val expected = optionsSession.get()
                                optionsSessionPreserved.set(
                                    expected != null && clipboard.isOptionsSessionCurrent(id, expected)
                                )
                            }
                            latch.countDown()
                        }
                    }

                    override fun onReset(pin: CharArray) {
                        pin.fill('\u0000')
                    }

                    override fun onBack() {
                        val activePanel = holder.get()
                        keyboard.closeExclusive(activePanel.view)
                        activePanel.dispose()
                    }

                    override fun onRetryWindowEnded() = Unit
                }
            )
            holder.set(panel)
            currentPanel.set(panel)
            keyboard.showExclusive(panel.view)
        }

        fun enterPin(pinText: String): PinAttempt {
            val panel = currentPanel.get()
                ?: throw AssertionError("PIN panel missing")
            val latch = CountDownLatch(1)
            attemptResult.set(null)
            submittedCleared.set(false)
            panelDigitsCleared.set(false)
            closedExclusiveView.set(false)
            optionsSessionPreserved.set(false)
            callbackOnMain.set(false)
            attemptLatch.set(latch)

            instrumentation.runOnMainSync {
                for (digit in pinText) {
                    val key = findDigitButton(panel.view, digit)
                        ?: throw AssertionError("PIN digit accessibility button missing")
                    assertTrue(key.performClick())
                }
            }

            assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val result = attemptResult.get()
                ?: throw AssertionError("PIN operation did not return a result")
            return PinAttempt(
                result,
                submittedCleared.get(),
                panelDigitsCleared.get(),
                closedExclusiveView.get(),
                optionsSessionPreserved.get(),
                callbackOnMain.get()
            )
        }

        fun isPinPanelAttached(): Boolean = currentPanel.get()?.view?.parent === keyboard

        fun isPinStillShowing(): Boolean {
            val panel = currentPanel.get() ?: return false
            val output = AtomicBoolean(false)
            instrumentation.runOnMainSync {
                output.set(keyboard.isExclusiveShowing(panel.view))
            }
            return output.get()
        }

        fun currentPanelView(): View? = currentPanel.get()?.view

        fun optionsToken(): Long? = optionsSession.get()

        fun dispose() {
            val panel = currentPanel.get() ?: return
            if (panel.view.parent === keyboard) keyboard.closeExclusive(panel.view)
            panel.dispose()
        }

        private fun activePanelDigitsCleared(panel: VaultPinPanel): Boolean = try {
            val field = VaultPinPanel::class.java.getDeclaredField("digits")
            field.isAccessible = true
            (field.get(panel) as CharArray).all { it == '\u0000' }
        } catch (_: Exception) {
            false
        }

        private fun findDigitButton(root: View, digit: Char): View? =
            findByContentDescription(root, "رقم " + digit)

        private fun findByContentDescription(root: View, description: String): View? {
            if (root.contentDescription?.toString() == description) return root
            if (root is ViewGroup) {
                for (index in 0 until root.childCount) {
                    val found = findByContentDescription(root.getChildAt(index), description)
                    if (found != null) return found
                }
            }
            return null
        }
    }

    private data class PinAttempt(
        val result: ClipPinResult,
        val submittedPinCleared: Boolean,
        val panelDigitsCleared: Boolean,
        val closedExclusiveView: Boolean,
        val optionsSessionPreserved: Boolean,
        val callbackOnMain: Boolean
    )

    private data class UiTree(
        val inputRoot: FrameLayout,
        val keyboard: KeyboardView,
        val overlayHost: FrameLayout,
        val overlayLayer: FrameLayout,
        val clipboard: ClipboardPanel,
        val originalKeyboardChild: View,
        val originalOverlayChild: View,
        val originalHostVisibility: Int,
        val activity: Activity? = null
    ) {
        fun activityFinish() {
            activity?.finish()
        }
    }

    private data class Fixture(
        val root: File,
        val clipRoot: File,
        val vault: VaultManager,
        val storage: SqliteClipStorage,
        val manager: ClipManager,
        val router: ClipOperationRouter
    ) {
        companion object {
            fun create(base: Context, root: File): Fixture {
                val vaultDir = File(root, "vault").apply { check(mkdirs()) }
                val vault = VaultManager(
                    vaultDir,
                    FileVaultStore(File(vaultDir, "vault.bin")),
                    FileAttemptStorage(File(vaultDir, "attempts.bin")),
                    TestHmacKey(VaultError.PEPPER_MISSING),
                    TestHmacKey(VaultError.KEY_MISSING),
                    TestDeviceKeyProvider(),
                    { true },
                    Executor { it.run() },
                    { runnable -> runnable.run() },
                    SystemWallClock,
                    100_000,
                    SecureRandom()
                )
                assertTrue(awaitVaultOutcome { vault.beginSetup(it) }.ok)
                assertTrue(awaitVaultOutcome { vault.completeSetup(TEST_PIN.toCharArray(), it) }.ok)
                assertTrue(vault.isUnlocked())

                val noBackup = File(root, "isolated-no-backup").apply { check(mkdirs()) }
                val isolatedContext = IsolatedStorageContext(base, noBackup)
                val clipRoot = ClipPaths.root(isolatedContext).apply { check(mkdirs()) }
                val storage = SqliteClipStorage(File(clipRoot, "clips.sqlite"))
                val legacyBodies = ClipBodyFiles(clipRoot)
                val encryptedBodies = EncryptedBodyFiles(clipRoot)
                val hash: (String) -> String = { value ->
                    MessageDigest.getInstance("SHA-256")
                        .digest(value.toByteArray(Charsets.UTF_8))
                        .joinToString("") { byte ->
                            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
                        }
                }
                val authority = ClipAccessAuthority(
                    { SystemClock.elapsedRealtime() },
                    VaultManagerClipAccessGuard(vault),
                    storage,
                    storage::get,
                    null
                )
                val legacy = ClipRepository(
                    storage,
                    legacyBodies,
                    hash,
                    { System.currentTimeMillis() },
                    authority,
                    encryptedBodies
                )
                val secure = SecureClipRepository(
                    storage,
                    storage,
                    legacyBodies,
                    encryptedBodies,
                    authority,
                    hash,
                    { System.currentTimeMillis() }
                )
                val recovery = TestDekRecoveryProvider()
                val router = ClipOperationRouter(
                    storage,
                    legacy,
                    secure,
                    legacyBodies,
                    VaultClipGate(vault),
                    recovery,
                    SecureRandom()
                )
                val manager = ClipManager(isolatedContext, router)
                val injectedOps = ClipManager::class.java.getDeclaredField("ops").apply {
                    isAccessible = true
                }.get(manager)
                val injectedAuthorizedOps = ClipManager::class.java.getDeclaredField("authorizedOps").apply {
                    isAccessible = true
                }.get(manager)
                check(injectedOps === router)
                check(injectedAuthorizedOps === router)
                return Fixture(root, clipRoot, vault, storage, manager, router)
            }
        }
    }

    private class IsolatedStorageContext(
        base: Context,
        private val isolatedNoBackupDir: File
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = isolatedNoBackupDir
    }

    private class TestHmacKey(private val missingError: VaultError) : HmacKey {
        private var material: ByteArray? = null

        @Synchronized
        override fun exists(): Boolean = material != null

        @Synchronized
        override fun create() {
            check(material == null)
            material = ByteArray(32).also { SecureRandom().nextBytes(it) }
        }

        override fun hmac(data: ByteArray): ByteArray {
            val key = synchronized(this) {
                material?.copyOf() ?: throw VaultException(missingError)
            }
            return try {
                Mac.getInstance("HmacSHA256").run {
                    init(SecretKeySpec(key, "HmacSHA256"))
                    doFinal(data)
                }
            } finally {
                key.fill(0)
            }
        }
    }

    private class TestDeviceKeyProvider : DeviceKeyProvider {
        @Volatile private var key: ByteArray? = null

        override fun exists(): Boolean = key != null

        override fun create() {
            check(key == null)
            key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        }

        override fun delete() {
            key?.fill(0)
            key = null
        }

        override fun cipher(): AesGcmEnvelopeCipher {
            val material = key ?: throw VaultException(VaultError.KEY_MISSING)
            return AesGcmEnvelopeCipher(material)
        }
    }

    private class TestDekRecoveryProvider : ClipDekRecoveryKeyProvider {
        private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").run {
            initialize(ClipDekEnvelope.RECOVERY_RSA_BITS)
            generateKeyPair()
        }
        @Volatile private var available = false

        override fun exists(): Boolean = available

        override fun create() {
            check(!available)
            available = true
        }

        override fun createEnvelope(
            dek: ByteArray,
            pinWrapKey: ByteArray,
            vaultId: ByteArray,
            clipId: Long
        ): ByteArray {
            check(available)
            val envelope = ClipDekEnvelope.create(
                dek,
                pinWrapKey,
                pair.public,
                vaultId,
                clipId
            )
            val recoveredEnvelope = ClipDekEnvelope.rewrapPinFromRecovery(
                envelope,
                pair.private,
                pinWrapKey,
                vaultId,
                clipId
            )
            val recoveredDek = ClipDekEnvelope.openForPin(
                recoveredEnvelope,
                pinWrapKey,
                vaultId,
                clipId
            )
            try {
                check(MessageDigest.isEqual(dek, recoveredDek))
            } finally {
                recoveredDek.fill(0)
            }
            return envelope
        }
    }

    private class NoopKeyboardListener : KeyboardView.Listener {
        override fun onKey(key: Key) = Unit
        override fun onBackspaceRepeat(wordMode: Boolean) = Unit
        override fun onAlternateSelected(text: String, replaceBase: Boolean) = Unit
        override fun onEnterLongPress() = Unit
        override fun onUndoClick() = Unit
        override fun onModeClick() = Unit
        override fun onStrategyClick() = Unit
        override fun onSendToggleClick() = Unit
        override fun onDirectionClick() = Unit
        override fun onPairsClick() = Unit
        override fun onCodeClick() = Unit
        override fun onClipboardClick() = Unit
        override fun onStopPasteClick() = Unit
        override fun onCursorMove(steps: Int) = Unit
        override fun onKeySizesChanged(sizes: KeySizes) = Unit
    }
}
