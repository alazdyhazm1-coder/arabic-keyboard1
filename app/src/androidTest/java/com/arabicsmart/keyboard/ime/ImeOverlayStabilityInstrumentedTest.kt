package com.arabicsmart.keyboard.ime

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arabicsmart.keyboard.settings.SettingsActivity
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipboardPanel
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeySizes
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.KeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImeOverlayStabilityInstrumentedTest {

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

    private fun measureAndLayout(root: View, width: Int = 480, height: Int = 800) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, width, height)
    }

    @Test
    fun fixedImeTreeSurvivesRepeatedPinTransitionsAndStaleCloseCallbacks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val inputRoot = FrameLayout(context)
            val overlayHost = FrameLayout(context).apply {
                isClickable = false
                isFocusable = false
            }
            val overlayLayer = FrameLayout(context).apply { visibility = View.INVISIBLE }
            overlayHost.addView(
                overlayLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            val keyboard = KeyboardView(context, NoopKeyboardListener(), overlayHost)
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

            val manager = ClipManager.get(context)
            manager.start()
            val clipboard = ClipboardPanel(
                context,
                { KeyboardTheme.DEFAULT },
                manager,
                object : ClipboardPanel.Callbacks {
                    override fun onBack() = Unit
                    override fun onNewClip() = Unit
                    override fun onPaste(id: Long) = Unit
                    override fun onEdit(id: Long) = Unit
                    override fun onShare(id: Long) = Unit
                    override fun onLock(id: Long) = Unit
                    override fun onUnlock(id: Long) = Unit
                },
                overlayHost,
                overlayLayer
            )
            keyboard.showPanel(clipboard.view)
            measureAndLayout(inputRoot)

            val fixedRootChildCount = inputRoot.childCount
            assertEquals(inputRoot.measuredWidth, keyboard.measuredWidth)
            assertEquals(inputRoot.measuredHeight, keyboard.measuredHeight)
            val originalKeyboard = inputRoot.getChildAt(0)
            val originalHost = inputRoot.getChildAt(1)
            val originalLayerParent = overlayLayer.parent
            assertEquals(2, fixedRootChildCount)
            assertSame(keyboard, clipboard.view.parent)
            assertSame(inputRoot, keyboard.parent)
            assertSame(inputRoot, overlayHost.parent)
            assertSame(overlayHost, originalLayerParent)

            val actionSequence = listOf("LOCK", "UNLOCK", "LOCK", "UNLOCK", "LOCK", "UNLOCK")
            repeat(50) { cycle ->
                val action = actionSequence[cycle % actionSequence.size]
                overlayLayer.removeAllViews()
                val actionBar = LinearLayout(context).apply {
                    contentDescription = action
                    isClickable = true
                    addView(View(context), LinearLayout.LayoutParams(0, 48, 1f))
                }
                overlayLayer.addView(
                    actionBar,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48)
                )
                overlayLayer.visibility = View.VISIBLE
                measureAndLayout(inputRoot)

                val pinScreen = FrameLayout(context)
                keyboard.showExclusive(pinScreen)
                measureAndLayout(inputRoot)
                assertEquals(fixedRootChildCount, inputRoot.childCount)
                assertSame(originalKeyboard, inputRoot.getChildAt(0))
                assertSame(originalHost, inputRoot.getChildAt(1))
                assertSame(inputRoot, keyboard.parent)
                assertSame(inputRoot, overlayHost.parent)
                assertSame(originalLayerParent, overlayLayer.parent)
                assertTrue(keyboard.isExclusiveShowing(pinScreen))
                assertEquals(View.GONE, overlayHost.visibility)
                assertFalse(overlayLayer.isShown)
                assertEquals(action, actionBar.contentDescription)

                val staleScreen = FrameLayout(context)
                assertFalse(keyboard.closeExclusive(staleScreen))
                assertTrue(keyboard.isExclusiveShowing(pinScreen))
                measureAndLayout(inputRoot)

                assertTrue(keyboard.closeExclusive(pinScreen))
                assertFalse(keyboard.isExclusiveOpen())
                assertEquals(View.VISIBLE, overlayHost.visibility)
                assertSame(clipboard.view, keyboard.getChildAt(keyboard.indexOfChild(clipboard.view)))
                assertSame(originalLayerParent, overlayLayer.parent)
                assertEquals(fixedRootChildCount, inputRoot.childCount)
                measureAndLayout(inputRoot)

                overlayLayer.visibility = View.INVISIBLE
                overlayLayer.removeAllViews()
                assertSame(inputRoot, keyboard.parent)
                assertSame(inputRoot, overlayHost.parent)
                assertSame(overlayHost, overlayLayer.parent)
            }

            val oldPin = FrameLayout(context)
            keyboard.showExclusive(oldPin)
            measureAndLayout(inputRoot)
            val newPin = FrameLayout(context)
            keyboard.showExclusive(newPin)
            measureAndLayout(inputRoot)
            assertFalse(keyboard.closeExclusive(oldPin))
            assertTrue(keyboard.isExclusiveShowing(newPin))
            assertEquals(View.GONE, overlayHost.visibility)
            assertTrue(keyboard.closeExclusive(newPin))
            measureAndLayout(inputRoot)
            assertEquals(View.VISIBLE, overlayHost.visibility)

            overlayHost.visibility = View.INVISIBLE
            val hiddenHostPin = FrameLayout(context)
            keyboard.showExclusive(hiddenHostPin)
            assertTrue(keyboard.closeExclusive(hiddenHostPin))
            assertEquals(View.INVISIBLE, overlayHost.visibility)
            overlayHost.visibility = View.VISIBLE
            measureAndLayout(inputRoot)

            clipboard.dispose()
            keyboard.closePanel()
            measureAndLayout(inputRoot)
            assertEquals(fixedRootChildCount, inputRoot.childCount)
            assertSame(inputRoot, overlayHost.parent)
            assertSame(overlayHost, overlayLayer.parent)
        }
        instrumentation.waitForIdleSync()
    }

    /**
     * Exercises the policy helper against a SettingsActivity-owned Window.
     * It does not exercise the actual InputMethodService Window or prove Recents rendering.
     */
    @Test
    fun policyHelperAppliesDebugAndReleaseFlagsToProvidedAndroidWindow() {
        val scenario = ActivityScenario.launch(SettingsActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val window = activity.window

                // Debug clipboard list: capture is allowed.
                assertFalse(ImeWindowSecurityPolicy.applyToWindow(
                    window, true, true, false, allowClipboardCapture = true
                ))
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)

                // Debug exclusive PIN/share and other sensitive panels remain secure.
                assertTrue(ImeWindowSecurityPolicy.applyToWindow(
                    window, true, true, true, allowClipboardCapture = true
                ))
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertTrue(ImeWindowSecurityPolicy.applyToWindow(
                    window, false, true, false, allowClipboardCapture = true
                ))
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

                // Release clipboard surfaces remain secure.
                assertTrue(ImeWindowSecurityPolicy.applyToWindow(
                    window, true, true, false, allowClipboardCapture = false
                ))
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

                // No sensitive panel or exclusive surface: remove the flag.
                assertFalse(ImeWindowSecurityPolicy.applyToWindow(
                    window, false, false, false, allowClipboardCapture = false
                ))
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            }
        } finally {
            scenario.close()
        }
    }

}
