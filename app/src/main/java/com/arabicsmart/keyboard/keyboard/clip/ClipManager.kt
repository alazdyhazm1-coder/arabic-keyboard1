package com.arabicsmart.keyboard.clip

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class ClipPinAction { LOCK, UNLOCK }

sealed class ClipPinResult {
    object Success : ClipPinResult()
    object NotApplicable : ClipPinResult()
    data class AccessDenied(val reason: ClipAccessDeniedException.Reason) : ClipPinResult()
    data class VaultFailure(val error: VaultError, val retryAfterMillis: Long) : ClipPinResult()
    object Failed : ClipPinResult()
}

/**
 * نقطة الدخول إلى الحافظة: خيط خلفي واحد لكل عمليات القاعدة والملفات،
 * ونتائجها تعود إلى الخيط الرئيسي. نسخة واحدة لكل العملية (تشاركها الخدمة وشاشة الإعدادات).
 * كل العمليات تمر عبر [ClipOperations] (منفّذ التوجيه)؛ لا يصل أحد من خارجه إلى ClipRepository ولا SecureClipRepository.
 */
class ClipManager private constructor(context: Context) {

    /** منشئ حقن معزول لاختبارات androidTest؛ لا يلمس singleton الإنتاج. */
    internal constructor(context: Context, injectedOperations: ClipOperations) : this(context) {
        ops = injectedOperations
        authorizedOps = injectedOperations as? ClipAuthorizedOperations
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        val thread = Thread(runnable, "clip-io")
        thread.isDaemon = true
        thread
    }

    // يُلمس من خيط الحافظة فقط. منفّذ التوجيه هو المسار الوحيد إلى المستودعات (8.2-B2-2).
    @Volatile private var ops: ClipOperations? = null
    @Volatile private var authorizedOps: ClipAuthorizedOperations? = null

    /** حاجز ذاكرة مشترك مع منسق تدوير PIN وسلطة المقاطع. */
    internal val rotationGate = ClipDekRotationGate()

    val settings = ClipSettings(File(ClipPaths.root(appContext), "settings.properties"))
    val pinPolicyStore = ClipboardPinPolicyStore(File(ClipPaths.root(appContext), "pin-policy.properties"))

    // مراقبو تغيّر بيانات الحافظة (تُستدعى على الخيط الرئيسي).
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()
    private val vaultLockListeners = CopyOnWriteArrayList<() -> Unit>()
    private val notifyPending = AtomicBoolean(false)

    // منسق واحد فوق منفذ clip-io الموجود؛ callbacks المتقاربة تُدمج ولا تنشئ منفذًا موازيًا.
    private val maintenanceQueued = AtomicBoolean(false)
    private val maintenanceRequested = AtomicBoolean(false)
    private val initialStartRequested = AtomicBoolean(false)
    private val initialCleanupPending = AtomicBoolean(false)
    @Volatile private var draftMaintenanceGate: ClipDraftMaintenanceGate? = null

    fun addChangeListener(listener: () -> Unit) {
        changeListeners.add(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners.remove(listener)
    }

    /** مراقبو قفل الخزنة: لإبطال أي نصوص/عمليات معلقة في الواجهات قبل إعادة تحميل القائمة. */
    fun addVaultLockListener(listener: () -> Unit) {
        vaultLockListeners.add(listener)
    }

    fun removeVaultLockListener(listener: () -> Unit) {
        vaultLockListeners.remove(listener)
    }

    private fun notifyVaultLocked() {
        val dispatch = {
            for (listener in vaultLockListeners) {
                try {
                    listener()
                } catch (e: Exception) {
                    // فشل مستمع واحد لا يمنع بقية الواجهات من إبطال محتواها.
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch()
        } else {
            main.post { dispatch() }
        }
    }

    // مراقبو رفض الوصول (تُستدعى على الخيط الرئيسي): خزنة مقفلة أو بلا جلسة أو مقطع بلا تصريح.
    private val denialListeners = CopyOnWriteArrayList<(ClipAccessDeniedException.Reason) -> Unit>()

    fun addDenialListener(listener: (ClipAccessDeniedException.Reason) -> Unit) {
        denialListeners.add(listener)
    }

    fun removeDenialListener(listener: (ClipAccessDeniedException.Reason) -> Unit) {
        denialListeners.remove(listener)
    }

    /**
     * يُبلِّغ المراقبين بأن بيانات الحافظة تغيّرت من خارج لوحتها (مثل شاشة التعديل المستقلة).
     * تنشر على الخيط الرئيسي؛ لا يستدعي أي خدمة مباشرة، فتعمل الشاشة دون خدمة لوحة المفاتيح.
     */
    fun notifyChanged() {
        // دمج الإشعارات المتقاربة: ما دام إشعار سابق لم يُنفَّذ بعد، فهو سيقرأ أحدث حالة على أي حال.
        if (!notifyPending.compareAndSet(false, true)) {
            return
        }

        main.post {
            notifyPending.set(false)

            for (listener in changeListeners) {
                listener()
            }
        }
    }

    private fun operations(): ClipOperations {
        ops?.let { return it }

        val created = ClipRouterFactory.create(
            appContext,
            onVaultStateChanged = {
                notifyChanged()
                requestMaintenance()
            },
            onVaultLocked = ::notifyVaultLocked,
            rotationGate = rotationGate
        )

        // يحتفظ مدير الحافظة بالموجّه نفسه عبر العقد العام والعقد الداخلي.
        authorizedOps = created
        ops = created

        return created
    }

    /** Issue authorization on clip-io before the caller starts reading protected content. */
    internal fun issueClipOperation(
        clipId: Long,
        operation: ClipAccessOperation,
        done: (ClipOperationStart) -> Unit
    ) {
        executor.execute {
            val result = try {
                operations()
                authorizedOps?.beginAuthorizedOperation(clipId, operation)
                    ?: ClipOperationStart.Denied(ClipAccessDeniedException.Reason.NOT_READY)
            } catch (error: ClipAccessDeniedException) {
                ClipOperationStart.Denied(error.reason)
            } catch (error: Exception) {
                ClipOperationStart.Denied(ClipAccessDeniedException.Reason.NOT_READY)
            }
            main.post { done(result) }
        }
    }

    /** Main-thread effects are checked only against in-memory authority state; no SQLite/IO occurs here. */
    internal fun <T> withAuthorizedEffect(
        context: ClipOperationContext,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T {
        val authorized = authorizedOps
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        return authorized.withAuthorizedEffect(context, clipId, operation, block)
    }

    /** يحقن بوابة جاهزية مسودات التحرير دون ربط ClipManager بمدير الخزنة. */
    fun registerDraftMaintenanceGate(gate: ClipDraftMaintenanceGate) {
        draftMaintenanceGate = gate
        requestMaintenance()
    }

    /** يطلب إعادة تقييم التنظيف بعد اكتمال/تعثر ترحيل المسودات. */
    internal fun onDraftMigrationStateChanged() {
        requestMaintenance()
    }

    /** يبدأ المصالحة الآمنة، ثم الترحيل فقط إن كانت الخزنة مفتوحة بجلسة صالحة. */
    fun start() {
        if (initialStartRequested.compareAndSet(false, true)) {
            initialCleanupPending.set(true)
        }
        requestMaintenance()
    }

    /**
     * يجمع طلبات البدء وفتح/قفل الخزنة في مهمة واحدة على executor الحافظة الموجود.
     * لا تُحفظ الجلسة ولا قائمة معرّفات بين المهمات أو عمليات تشغيل التطبيق.
     */
    private fun requestMaintenance() {
        maintenanceRequested.set(true)
        if (!maintenanceQueued.compareAndSet(false, true)) {
            return
        }

        executor.execute {
            try {
                while (maintenanceRequested.getAndSet(false)) {
                    val current = operations()
                    val reconciled = try {
                        // مع الخزنة المفتوحة تنفذ هذه الخطوة deep reconcile قبل أي ترحيل.
                        current.reconcile()
                        true
                    } catch (e: Exception) {
                        false
                    }

                    if (!reconciled) {
                        // فشل المصالحة يمنع بدء ترحيل جديد في هذا المرور.
                        continue
                    }

                    // لا نستهلك الطلب ولا ننظف ملفات legacy قبل اكتمال ترحيل مسودات المحرر.
                    val cleanupAllowed = draftMaintenanceGate?.canCleanOrphanDrafts() == true
                    if (cleanupAllowed && initialCleanupPending.compareAndSet(true, false)) {
                        try {
                            cleanOrphanDrafts(current.rowIds())
                            backfillPreviewTails()
                        } catch (e: Exception) {
                            // إبقاء الطلب معلقًا لتتم إعادة المحاولة بعد معالجة الخطأ.
                            initialCleanupPending.set(true)
                        }
                    }

                    if (current.migrationSessionOpen()) {
                        val report = ClipMigrationBatchRunner.run(current)
                        if (report.migratedCount > 0) {
                            notifyChanged()
                        }
                    }
                }
            } catch (e: Exception) {
                // رفض مغلق: لا يُستكمل الترحيل بعد خطأ غير متوقع في المنسق.
            } finally {
                maintenanceQueued.set(false)
                // يغلق السباق بين وصول callback وانتهاء المهمة الحالية.
                if (maintenanceRequested.get()) {
                    requestMaintenance()
                }
            }
        }
    }

    /** يضيف كتابة المسودة إلى طابور clip-io نفسه. */
    internal fun executeDraftIo(block: () -> Unit) { executor.execute(block) }

    /** مخزن المسودات القديم، للاستخدام في الترحيل فقط. */
    fun draftStore(): ClipDraftStore = ClipDraftStore(File(ClipPaths.root(appContext), "drafts"))

    /**
     * حذف المسودات اليتيمة لمقاطع لم يعد لها صف (مهلة سماح لجلسة حية)، دون المساس بمسودة NEW_CLIP.
     * فشل ملف واحد لا يوقف البقية.
     */
    private fun cleanOrphanDrafts(rowIds: Set<Long>) {
        val dir = File(ClipPaths.root(appContext), "drafts")
        val listed = dir.listFiles() ?: return

        val files = listed.filter { it.isFile }.map { ClipDraftCleaner.DraftFile(it.name, it.lastModified()) }

        for (name in ClipDraftCleaner.plan(files, rowIds, System.currentTimeMillis())) {
            try {
                File(dir, name).delete()
            } catch (e: Exception) {
                // يُعاد في المصالحة التالية.
            }
        }
    }

    /** حذف غير المثبتة ذريًا ثم تنظيف أجسامها ومسوداتها؛ المثبتات ومسوداتها لا تُمس. */
    fun deleteUnpinned(done: (Int?) -> Unit) {
        run<Int>({ repo -> cleanDrafts(repo.deleteUnpinnedIds()) }, done)
    }

    /** حذف المحدد ذريًا ثم تنظيف أجسامه ومسوداته. */
    fun deleteSelected(ids: List<Long>, done: (Int?) -> Unit) {
        run<Int>({ repo -> cleanDrafts(repo.deleteManyIds(ids)) }, done)
    }

    private fun cleanDrafts(deleted: List<Long>): Int {
        val store = draftStore()

        for (id in deleted) {
            store.delete(id)
        }

        return deleted.size
    }

    /**
     * ملء ذيل المعاينة للمقاطع القديمة على خيط الحافظة نفسه (دفعات 20 صفًا)، ثم إشعار مجمع واحد
     * إن عُولج شيء. فشل أي دفعة يوقف المهمة بلا إعادة محاولة محمومة (تُستأنف عند التشغيل التالي).
     */
    private fun backfillPreviewTails() {
        var processed = 0

        try {
            val operations = operations()

            while (true) {
                val n = operations.backfillPreviewTails()

                if (n <= 0) {
                    break
                }

                processed += n
            }
        } catch (e: Exception) {
            // لا تسجيل.
        }

        if (processed > 0) {
            notifyChanged()
        }
    }

    /**
     * ينفذ [work] في خيط الحافظة ثم يستدعي [done] في الخيط الرئيسي.
     * [done] تتلقى null إن فشلت العملية بخطأ.
     */
    fun <T> run(work: (ClipOperations) -> T, done: (T?) -> Unit) =
        runWithDenial(work, {}, done)

    /** نسخة تسمح للمستدعي بمعالجة الرفض الأمني دون الخلط بينه وبين غياب المقطع أو فشل العملية. */
    fun <T> runWithDenial(
        work: (ClipOperations) -> T,
        onDenied: (ClipAccessDeniedException.Reason) -> Unit,
        done: (T?) -> Unit
    ) {
        executor.execute {
            var denial: ClipAccessDeniedException.Reason? = null

            val result: T? = try {
                work(operations())
            } catch (e: ClipAccessDeniedException) {
                // رفض مغلق: لا تسريب، ويظل السبب متميزًا عن «المقطع غير موجود».
                denial = e.reason
                null
            } catch (e: VaultException) {
                if (e.error == VaultError.SESSION_CLOSED) {
                    denial = ClipAccessDeniedException.Reason.NO_SESSION
                }
                null
            } catch (e: Exception) {
                null
            }

            val reason = denial

            main.post {
                if (reason != null) {
                    for (listener in denialListeners) {
                        try {
                            listener(reason)
                        } catch (e: Exception) {
                            // فشل مراقب واحد لا يمنع بقية المراقبين أو callback العملية.
                        }
                    }
                    try {
                        onDenied(reason)
                    } catch (e: Exception) {
                        // callback الرفض لا يغيّر نتيجة العملية ولا يمنع استدعاء done.
                    }
                }

                done(result)
            }
        }
    }

    /**
     * تنفيذ القفل/الفتح الفردي على منفذ clip-io نفسه. لا تُخفى أخطاء PIN أو الرفض،
     * ويُمسح PIN حتى إن فشل إنشاء ClipOperations قبل دخول الموجّه.
     */
    fun runPinOperation(
        clipId: Long,
        action: ClipPinAction,
        pin: CharArray,
        done: (ClipPinResult) -> Unit
    ) {
        try {
            executor.execute {
                val result = try {
                    val current = operations()
                    val succeeded = when (action) {
                        ClipPinAction.LOCK -> current.lockClip(clipId, pin)
                        ClipPinAction.UNLOCK -> current.unlockClip(clipId, pin)
                    }
                    if (succeeded) ClipPinResult.Success else ClipPinResult.NotApplicable
                } catch (error: ClipAccessDeniedException) {
                    ClipPinResult.AccessDenied(error.reason)
                } catch (error: VaultException) {
                    if (error.error == VaultError.SESSION_CLOSED) {
                        ClipPinResult.AccessDenied(ClipAccessDeniedException.Reason.NO_SESSION)
                    } else {
                        ClipPinResult.VaultFailure(error.error, error.retryAfterMillis)
                    }
                } catch (_: Exception) {
                    ClipPinResult.Failed
                } finally {
                    pin.fill('\u0000')
                }

                main.post {
                    if (result === ClipPinResult.Success) {
                        notifyChanged()
                    }
                    done(result)
                }
            }
        } catch (_: Exception) {
            pin.fill('\u0000')
            main.post { done(ClipPinResult.Failed) }
        }
    }

    /**
     * يسجل آخر إجراء ناجح لمقطع في خيط الحافظة، ثم إشعار واحد إن نجح التسجيل.
     * يُستدعى بعد نجاح العملية الفعلية فقط.
     */
    fun recordAction(id: Long, action: Int) {
        run({ it.recordAction(id, action) }) { ok ->
            if (ok == true) {
                notifyChanged()
            }
        }
    }

    companion object {
        @Volatile
        private var instance: ClipManager? = null

        fun get(context: Context): ClipManager {
            val existing = instance

            if (existing != null) {
                return existing
            }

            return synchronized(this) {
                instance ?: ClipManager(context).also { instance = it }
            }
        }
    }
}
