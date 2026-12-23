package com.arabicsmart.keyboard

import android.app.Application
import com.arabicsmart.keyboard.clip.ClipDraftCoordinator
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.ClipDekPinRotationCoordinator
import com.arabicsmart.keyboard.clip.SqliteClipStorage
import java.io.File
import com.arabicsmart.keyboard.clip.EncryptedClipDraftStore
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.KeystoreClipDekRecoveryKey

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
        val recoveryKey = KeystoreClipDekRecoveryKey()
        vaultManager.registerPinRotationCoordinator(
            ClipDekPinRotationCoordinator(
                storageProvider = { SqliteClipStorage(ClipPaths.dbFile(this)) },
                gate = clipManager.rotationGate,
                recoveryRewrap = { envelope, newPinWrapKey, vaultId, clipId ->
                    recoveryKey.rewrapPinFromRecovery(envelope, newPinWrapKey, vaultId, clipId)
                }
            )
        )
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
