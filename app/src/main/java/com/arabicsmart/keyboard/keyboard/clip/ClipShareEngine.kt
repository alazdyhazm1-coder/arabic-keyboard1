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
        class Ready(val intent: Intent) : Result()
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
    private val shareFiles = ShareFiles(File(context.cacheDir, ShareFiles.DIR_NAME)) {
        System.currentTimeMillis()
    }
    private val vaultLockListener: () -> Unit = { onVaultLocked() }

    init {
        manager.addVaultLockListener(vaultLockListener)
    }

    /** يجهّز مشاركة المقطع [clipId]؛ تجهيز جديد يُبطل السابق، و[cancel] يُبطل النتيجة القادمة. */
    fun prepare(clipId: Long, onResult: (Result) -> Unit) {
        val ticket = gate.begin()

        manager.run<Prep>({ repo -> prepareJob(repo, clipId, ticket.token) }) { prep ->
            if (gate.isCurrent(ticket)) {
                onResult(toResult(prep))
            }
        }
    }

    fun cancel() {
        gate.cancelAll()
    }

    /** يبطل أي تجهيز جارٍ ويحذف ملفات المشاركة المؤقتة عند قفل الخزنة. */
    fun onVaultLocked() {
        gate.cancelAll()
    }

    fun dispose() {
        manager.removeVaultLockListener(vaultLockListener)
        gate.cancelAll()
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
            intent != null -> Result.Ready(intent)
            prep is Prep.Missing -> Result.Missing
            else -> Result.Failed
        }
    }
}
