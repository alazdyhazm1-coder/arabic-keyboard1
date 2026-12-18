package com.arabicsmart.keyboard.clip

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * مسار تجهيز المشاركة الوحيد (للقائمة وللعارض معًا): نص قصير عبر EXTRA_TEXT، ونص طويل ملف UTF-8
 * عبر EXTRA_STREAM وFileProvider، مع تنظيف الملفات المؤقتة القديمة قبل كل تجهيز. لا يفتح أي
 * واجهة ولا يُطلق شيئًا: يسلّم [Result] إلى المستدعي (الخدمة) الذي يقرر الإطلاق بعد موافقة المستخدم.
 */
class ClipShareEngine(
    private val context: Context,
    private val manager: ClipManager
) {

    sealed class Result {
        class Ready(
            val intent: Intent,
            val lease: ClipAccessLease,
            val tempFile: File?
        ) : Result()
        object Missing : Result()
        object Failed : Result()
    }

    private sealed class Prep {
        class Text(val text: String, val lease: ClipAccessLease) : Prep()
        class SharedFile(val file: File, val lease: ClipAccessLease) : Prep()
        object Missing : Prep()
        object Failed : Prep()
    }

    private val gate = OperationGate()
    private val shareFiles = ShareFiles(File(context.cacheDir, ShareFiles.DIR_NAME)) {
        System.currentTimeMillis()
    }
    @Volatile private var activeClipId: Long? = null
    private val vaultLockListener: () -> Unit = { onVaultLocked() }
    private val accessRevokedListener: (Long?) -> Unit = { id ->
        if (id == null || id == activeClipId) onVaultLocked()
    }

    init {
        manager.addVaultLockListener(vaultLockListener)
        manager.addAccessRevokedListener(accessRevokedListener)
    }

    /** يجهّز مشاركة المقطع [clipId]؛ تجهيز جديد يُبطل السابق، و[cancel] يُبطل النتيجة القادمة. */
    fun prepare(clipId: Long, onResult: (Result) -> Unit) {
        activeClipId = clipId
        val ticket = gate.begin()

        manager.run<Prep>({ repo -> prepareJob(repo, clipId, ticket.token) }) { prep ->
            if (gate.isCurrent(ticket)) {
                val result = toResult(prep)
                if (result is Result.Ready) {
                    try {
                        result.lease.withAccess { }
                        onResult(result)
                    } catch (_: ClipAccessDeniedException) {
                        discard(result)
                        onResult(Result.Failed)
                    }
                } else {
                    onResult(result)
                }
            } else if (prep is Prep.SharedFile) {
                try { prep.file.delete() } catch (_: Exception) { }
            }
        }
    }

    /** يحذف ملف المشاركة الصريح إن رُفض التفويض عند حد الإطلاق. */
    fun discard(result: Result.Ready) {
        result.tempFile?.let { file ->
            try { file.delete() } catch (_: Exception) { }
        }
    }

    fun cancel() {
        gate.cancelAll()
        activeClipId = null
    }

    /** يبطل أي تجهيز جارٍ ويحذف ملفات المشاركة المؤقتة عند قفل الخزنة. */
    fun onVaultLocked() {
        gate.cancelAll()
        activeClipId = null
        shareFiles.deleteAll()
    }

    fun dispose() {
        manager.removeVaultLockListener(vaultLockListener)
        manager.removeAccessRevokedListener(accessRevokedListener)
        gate.cancelAll()
        activeClipId = null
    }

    private fun prepareJob(repo: ClipOperations, clipId: Long, token: CancelToken): Prep {
        shareFiles.cleanup()
        val lease = repo.accessLease(clipId) ?: return Prep.Missing
        val source = repo.openBody(clipId) ?: return Prep.Missing

        return try {
            when (val capped = ClipTextReader.readCapped(source, CopyPolicy.MAX) { token.isCancelled }) {
                is CappedText.Text -> Prep.Text(capped.text, lease)
                is CappedText.Cancelled -> Prep.Failed

                is CappedText.TooLong -> {
                    val file = shareFiles.createFrom(source) { token.isCancelled }

                    if (file == null) Prep.Failed else Prep.SharedFile(file, lease)
                }
            }
        } catch (e: Exception) {
            Prep.Failed
        } finally {
            try {
                source.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }

    private fun toResult(prep: Prep?): Result {
        val intent: Intent? = try {
            when (prep) {
                is Prep.Text -> ShareIntents.textShare(ViewerMessages.CHOOSER_TITLE, prep.text)
                is Prep.SharedFile -> ShareIntents.fileShare(context, ViewerMessages.CHOOSER_TITLE, prep.file)
                else -> null
            }
        } catch (e: Exception) {
            null
        }

        return when {
            intent != null && prep is Prep.Text -> Result.Ready(intent, prep.lease, null)
            intent != null && prep is Prep.SharedFile -> Result.Ready(intent, prep.lease, prep.file)
            prep is Prep.Missing -> Result.Missing
            else -> Result.Failed
        }
    }
}
