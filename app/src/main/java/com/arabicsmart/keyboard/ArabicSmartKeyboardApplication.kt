package com.arabicsmart.keyboard

import android.app.Application
import com.arabicsmart.keyboard.clip.ClipDraftCoordinator
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipPaths
import java.io.File
import com.arabicsmart.keyboard.clip.EncryptedClipDraftStore
import com.arabicsmart.keyboard.vault.VaultManager

/**
 * جذر تركيب وحيد على مستوى العملية؛ يسجل بروتوكول تحضير القفل قبل تشغيل أي مسار حافظة.
 */
class ArabicSmartKeyboardApplication : Application() {
    lateinit var vaultManager: VaultManager
        private set
    lateinit var clipManager: ClipManager
        private set
    lateinit var draftCoordinator: ClipDraftCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        vaultManager = VaultManager.get(this)
        clipManager = ClipManager.get(this)
        val clipRoot = ClipPaths.root(this)
        File(clipRoot, "drafts").mkdirs()
        draftCoordinator = ClipDraftCoordinator(
            clipManager,
            EncryptedClipDraftStore(clipRoot),
            vaultManager
        )
        vaultManager.registerLockPreparation(draftCoordinator)
        clipManager.registerDraftMaintenanceGate(draftCoordinator)
        vaultManager.addLockListener { draftCoordinator.onVaultLocked() }
        vaultManager.addStateListener {
            if (vaultManager.currentSession() != null) {
                draftCoordinator.onVaultUnlocked()
            }
        }
        if (vaultManager.currentSession() != null) {
            draftCoordinator.onVaultUnlocked()
        }
    }
}
