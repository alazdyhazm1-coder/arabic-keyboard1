package com.arabicsmart.keyboard.clip

import android.content.Context
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultSession

/** بوابة الخزنة الفعلية: [VaultManager.exists] لبدء التشفير و[VaultManager.currentSession] للجلسة المفتوحة فقط. */
internal class VaultClipGate(private val vault: VaultManager) : ClipVaultGate {

    override fun encryptionStarted(): Boolean = vault.exists()

    override fun session(): VaultSession? = vault.currentSession()
}

/**
 * جذر التركيب الوحيد لمستودعات الحافظة: يبني التخزين (SQLite واحد) وملفات الأجسام القديمة والمشفرة والتفويض
 * ومنفّذ التوجيه، ولا يمرر إلى خارجه إلا [ClipOperations]. قاعدة واحدة ومجلد واحد؛ لا مسارات موازية.
 */
internal object ClipRouterFactory {

    fun create(context: Context, onVaultStateChanged: () -> Unit = {}): ClipOperations {
        val app = context.applicationContext
        val root = ClipPaths.root(app)

        root.mkdirs()

        val storage = SqliteClipStorage(ClipPaths.dbFile(app))
        val bodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val hasher = ClipHasher(ClipHashKey.load(root))
        val authority = ClipAccessAuthority { System.currentTimeMillis() }
        val vault = VaultManager.get(app)
        ClipVaultLifecycleBinding(
            registerLock = vault::addLockListener,
            registerState = vault::addStateListener,
            authority = authority,
            onStateChanged = onVaultStateChanged
        ).attach()
        val hash: (String) -> String = { text -> hasher.hash(text) }
        val clock: () -> Long = { System.currentTimeMillis() }

        val legacy = ClipRepository(storage, bodies, hash, clock, authority, enc)
        val secure = SecureClipRepository(storage, storage, bodies, enc, authority, hash, clock)

        return ClipOperationRouter(storage, legacy, secure, bodies, VaultClipGate(vault))
    }
}
