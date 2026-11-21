package com.arabicsmart.keyboard.clip

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/**
 * نقطة الدخول إلى الحافظة: خيط خلفي واحد لكل عمليات القاعدة والملفات،
 * ونتائجها تعود إلى الخيط الرئيسي. نسخة واحدة لكل العملية (تشاركها الخدمة وشاشة الإعدادات).
 */
class ClipManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        val thread = Thread(runnable, "clip-io")
        thread.isDaemon = true
        thread
    }

    // يُلمس من خيط الحافظة فقط.
    private var repo: ClipRepository? = null

    val settings = ClipSettings(File(ClipPaths.root(appContext), "settings.properties"))

    private fun repository(): ClipRepository {
        repo?.let { return it }

        val root = ClipPaths.root(appContext)
        root.mkdirs()

        val storage = SqliteClipStorage(ClipPaths.dbFile(appContext))
        val bodies = ClipBodyFiles(root)
        val hasher = ClipHasher(ClipHashKey.load(root))

        val created = ClipRepository(
            storage,
            bodies,
            { text -> hasher.hash(text) },
            { System.currentTimeMillis() }
        )

        repo = created

        return created
    }

    /** يُنشئ القاعدة إن لزم ويصالح الملفات اليتيمة (في الخلفية). */
    fun start() {
        executor.execute {
            try {
                repository().reconcile()
            } catch (e: Exception) {
                // لا تسجيل: يُعاد المحاولة عند أول عملية.
            }
        }
    }

    /**
     * ينفذ [work] في خيط الحافظة ثم يستدعي [done] في الخيط الرئيسي.
     * [done] تتلقى null إن فشلت العملية بخطأ.
     */
    fun <T> run(work: (ClipRepository) -> T, done: (T?) -> Unit) {
        executor.execute {
            val result: T? = try {
                work(repository())
            } catch (e: Exception) {
                null
            }

            main.post { done(result) }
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
