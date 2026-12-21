package com.arabicsmart.keyboard.clip

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Test-APK-only IPC channel. The target instrumentation process may call this exported provider,
 * but the provider accepts calls only from its own UID or the explicitly named target application UID.
 */
class ShareUriTestReportProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        enforceTestCaller()
        return when (method) {
            METHOD_RESET -> {
                synchronized(lock) {
                    latestReport = null
                    reportReady = CountDownLatch(1)
                }
                Bundle().apply { putBoolean("reset", true) }
            }
            METHOD_READ_ACTIVE -> {
                ShareUriRecipientActivity.readActiveNow()
                Bundle().apply { putBoolean("read_requested", true) }
            }
            METHOD_PUBLISH -> {
                synchronized(lock) {
                    latestReport = Bundle(extras ?: Bundle())
                    reportReady.countDown()
                }
                Bundle().apply { putBoolean("published", true) }
            }
            METHOD_TAKE -> {
                val latch = synchronized(lock) { reportReady }
                if (!latch.await(REPORT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return null
                synchronized(lock) {
                    val result = latestReport?.let(::Bundle)
                    latestReport = null
                    reportReady = CountDownLatch(1)
                    result
                }
            }
            else -> super.call(method, arg, extras)
        }
    }

    private fun enforceTestCaller() {
        val callerUid = Binder.getCallingUid()
        val localUid = context?.applicationInfo?.uid ?: Process.myUid()
        val targetUid = try {
            context?.packageManager?.getApplicationInfo(TARGET_PACKAGE, 0)?.uid
        } catch (_: Exception) {
            null
        }
        if (callerUid != localUid && callerUid != targetUid) {
            throw SecurityException("share URI test report provider rejects this caller")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val METHOD_RESET = "reset"
        const val METHOD_READ_ACTIVE = "read-active"
        const val METHOD_PUBLISH = "publish"
        const val METHOD_TAKE = "take"

        private const val TARGET_PACKAGE = "com.arabicsmart.keyboard"
        private const val REPORT_TIMEOUT_MS = 15_000L
        private val lock = Any()
        private var latestReport: Bundle? = null
        private var reportReady = CountDownLatch(1)
    }
}
