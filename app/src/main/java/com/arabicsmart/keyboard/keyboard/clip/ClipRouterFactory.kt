package com.arabicsmart.keyboard.clip

import android.content.Context
import android.os.SystemClock
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultAccessTokenRejectedException
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.io.File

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

    fun create(
        context: Context,
        onVaultStateChanged: () -> Unit = {},
        onVaultLocked: () -> Unit = {}
    ): ClipOperationRouter {
        val app = context.applicationContext
        val root = ClipPaths.root(app)

        root.mkdirs()

        val storage = SqliteClipStorage(ClipPaths.dbFile(app))
        val bodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val hasher = ClipHasher(ClipHashKey.load(root))
        val clock: () -> Long = { System.currentTimeMillis() }
        val vault = VaultManager.get(app)
        val accessClock: () -> Long = { SystemClock.elapsedRealtime() }
        val authority = ClipAccessAuthority(accessClock, VaultManagerClipAccessGuard(vault), storage)
        val shareFiles = ShareFiles(File(app.cacheDir, ShareFiles.DIR_NAME), clock)
        if (vault.exists() && vault.currentSession() == null) {
            // بعد موت العملية تبدأ الخزنة مقفلة؛ لا نُبقي ملفات مشاركة صريحة من جلسة سابقة.
            shareFiles.deleteAll()
        }
        ClipVaultLifecycleBinding(
            registerLock = vault::addLockListener,
            registerState = vault::addStateListener,
            authority = authority,
            onVaultLocked = {
                // تُسحب ملفات المشاركة المؤقتة حتى لو كانت شاشة المشاركة/خدمة IME قد أُغلقت.
                shareFiles.deleteAll()
                onVaultLocked()
            },
            onStateChanged = onVaultStateChanged
        ).attach()
        val hash: (String) -> String = { text -> hasher.hash(text) }

        val legacy = ClipRepository(storage, bodies, hash, clock, authority, enc)
        val secure = SecureClipRepository(storage, storage, bodies, enc, authority, hash, clock)

        return ClipOperationRouter(storage, legacy, secure, bodies, VaultClipGate(vault), authority)
    }
}

/** محوّل صغير يربط سلطة المقاطع ببوابة الجلسة الذرية في VaultManager. */
internal class VaultManagerClipAccessGuard(
    private val vault: VaultManager
) : ClipVaultAccessGuard {

    override fun capture(session: VaultSession?) = try {
        vault.captureClipAccessToken(session)
    } catch (error: VaultAccessTokenRejectedException) {
        throw ClipAccessDeniedException(
            ClipAccessDeniedException.Reason.NO_SESSION,
            "vault session is no longer current"
        )
    }

    override fun matches(token: VaultSessionAccessToken): Boolean? =
        vault.matchesClipAccessToken(token)

    override fun <T> withCurrent(
        token: VaultSessionAccessToken,
        requireOpenSession: Boolean,
        block: () -> T
    ): T = try {
        vault.withClipAccessToken(token, requireOpenSession, block)
    } catch (error: VaultAccessTokenRejectedException) {
        throw ClipAccessDeniedException(
            ClipAccessDeniedException.Reason.NO_SESSION,
            "vault session is no longer current"
        )
    }
}
