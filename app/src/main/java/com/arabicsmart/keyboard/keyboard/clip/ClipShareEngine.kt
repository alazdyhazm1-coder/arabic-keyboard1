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
        class Ready internal constructor(
            val intent: Intent,
            internal val context: ClipOperationContext,
            internal val temporaryFile: File?
        ) : Result()
        object Missing : Result()
        object Failed : Result()
    }

    private sealed class Prep {
        class Text(val text: String) : Prep()
        class SharedFile(val file: File) : Prep()
        object Missing : Prep()
        object Failed : Prep()
    }

    private val gate = OperationGate()
    private val shareDirectory = File(context.cacheDir, ShareFiles.DIR_NAME)
    private val shareFiles = ShareFiles(shareDirectory) { System.currentTimeMillis() }
    private val pendingFiles = PendingShareFileOwnership()
    private val vaultLockListener: () -> Unit = { onVaultLocked() }

    init {
        manager.addVaultLockListener(vaultLockListener)
    }

    /** Issue SHARE before opening/reading the body; retain the original context through delivery. */
    fun prepare(clipId: Long, onResult: (Result) -> Unit) {
        discardPendingFiles()
        val ticket = gate.begin()

        manager.issueClipOperation(clipId, ClipAccessOperation.SHARE) { authorization ->
            if (!gate.isCurrent(ticket)) return@issueClipOperation

            when (authorization) {
                is ClipOperationStart.Issued -> {
                    manager.run<Prep>({ repo -> prepareJob(repo, clipId, ticket.token) }) { prep ->
                        if (!gate.isCurrent(ticket)) {
                            discardPreparedFile(prep)
                            return@run
                        }
                        onResult(toResult(prep, authorization.context))
                    }
                }
                is ClipOperationStart.Denied -> onResult(Result.Failed)
                ClipOperationStart.NotFound -> onResult(Result.Missing)
            }
        }
    }

    /** Remove an unlaunched file when its result becomes stale or final authorization fails. */
    fun discard(result: Result.Ready) {
        val file = result.temporaryFile ?: return
        if (pendingFiles.takeForDiscard(file)) {
            enqueueFileDeletion(listOf(file))
        }
    }

    /** Successful launch transfers file ownership to the recipient/provider. */
    fun markLaunched(result: Result.Ready) {
        result.temporaryFile?.let(pendingFiles::markLaunched)
    }

    fun cancel() {
        gate.cancelAll()
        discardPendingFiles()
    }

    /** Lock cancels active preparation and discards only files not handed off to a recipient. */
    fun onVaultLocked() {
        cancel()
    }

    fun dispose() {
        manager.removeVaultLockListener(vaultLockListener)
        cancel()
    }

    private fun prepareJob(repo: ClipOperations, clipId: Long, token: CancelToken): Prep {
        shareFiles.cleanup()

        val source = repo.openBody(clipId) ?: return Prep.Missing

        return try {
            when (val capped = ClipTextReader.readCapped(source, CopyPolicy.MAX) { token.isCancelled }) {
                is CappedText.Text -> Prep.Text(capped.text)
                is CappedText.Cancelled -> Prep.Failed

                is CappedText.TooLong -> {
                    val file = shareFiles.createFrom(source) { token.isCancelled }

                    if (file == null) Prep.Failed else Prep.SharedFile(file)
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

    private fun toResult(prep: Prep?, context: ClipOperationContext): Result {
        val intent: Intent? = try {
            when (prep) {
                is Prep.Text -> ShareIntents.textShare(ViewerMessages.CHOOSER_TITLE, prep.text)
                is Prep.SharedFile -> ShareIntents.fileShare(this.context, ViewerMessages.CHOOSER_TITLE, prep.file)
                else -> null
            }
        } catch (e: Exception) {
            null
        }

        if (intent != null) {
            val file = (prep as? Prep.SharedFile)?.file
            if (file != null) pendingFiles.track(file)
            return Result.Ready(intent, context, file)
        }

        discardPreparedFile(prep)
        return if (prep is Prep.Missing) Result.Missing else Result.Failed
    }

    private fun discardPreparedFile(prep: Prep?) {
        val file = (prep as? Prep.SharedFile)?.file ?: return
        enqueueFileDeletion(listOf(file))
    }

    private fun discardPendingFiles() {
        enqueueFileDeletion(pendingFiles.drainForDiscard())
    }

    private fun enqueueFileDeletion(files: List<File>) {
        if (files.isEmpty()) return
        manager.run({ files.forEach(::deletePreparedFile) }, {})
    }

    private fun deletePreparedFile(file: File) {
        try {
            if (ClipPaths.isInside(shareDirectory, file) && file.isFile) file.delete()
        } catch (e: Exception) {
            // A later cache cleanup may retry.
        }
    }
}


/** Tracks only prepared files whose ownership has not yet been handed to another app. */
internal class PendingShareFileOwnership {
    private val pending = LinkedHashSet<File>()

    @Synchronized
    fun track(file: File) {
        pending.add(file)
    }

    /** Transfer ownership on successful startActivity; later lock cleanup must not delete it. */
    @Synchronized
    fun markLaunched(file: File) {
        pending.remove(file)
    }

    /** Remove one unlaunched file for explicit discard. False means it is not ours to delete. */
    @Synchronized
    fun takeForDiscard(file: File): Boolean = pending.remove(file)

    /** Atomically take all unlaunched files for cancellation/lock cleanup. */
    @Synchronized
    fun drainForDiscard(): List<File> =
        pending.toList().also { pending.clear() }
}

/** Test seam for the final share handoff; UI state remains owned by ShareFlow. */
internal object ClipShareDelivery {
    fun deliver(
        context: ClipOperationContext,
        clipId: Long,
        withAuthorizedEffect: (
            ClipOperationContext,
            Long,
            ClipAccessOperation,
            () -> Unit
        ) -> Unit,
        startActivity: () -> Unit,
        recordShare: () -> Unit
    ): Boolean {
        var launched = false
        try {
            withAuthorizedEffect(context, clipId, ClipAccessOperation.SHARE) {
                startActivity()
                launched = true
            }
        } catch (error: Exception) {
            return false
        }

        if (!launched) return false

        try {
            recordShare()
        } catch (_: Exception) {
            // تم إطلاق تطبيق الاستقبال بالفعل؛ فشل التسجيل لا يلغي التسليم ولا يجيز حذف ملفه.
        }

        return true
    }
}
