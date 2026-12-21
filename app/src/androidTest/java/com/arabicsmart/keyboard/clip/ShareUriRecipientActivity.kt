package com.arabicsmart.keyboard.clip

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import java.security.MessageDigest

/**
 * Recipient hosted by the instrumentation APK, not by the production application.
 * The test can keep this Activity alive until after ClipShareEngine cancellation, then
 * ask the recipient process to open the granted URI.
 */
class ShareUriRecipientActivity : Activity() {

    private var reported = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeInstance = this
        if (!intent.getBooleanExtra(EXTRA_DEFER_READ, false)) {
            readIncomingShare()
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    private fun readIncomingShare() {
        if (reported) return
        reported = true

        val report = Bundle()
        val streamUri = intent.extras?.get(Intent.EXTRA_STREAM) as? Uri
        val clipUri = intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        val expectedPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
        val expectedUid = intent.getIntExtra(EXTRA_TARGET_UID, -1)

        report.putString(REPORT_PACKAGE, packageName)
        report.putInt(REPORT_UID, applicationInfo.uid)
        report.putBoolean(REPORT_DIFFERENT_PACKAGE, packageName != expectedPackage)
        report.putBoolean(
            REPORT_DIFFERENT_UID,
            expectedUid >= 0 && applicationInfo.uid != expectedUid && Process.myUid() != expectedUid
        )
        report.putBoolean(REPORT_CONTENT_URI, streamUri?.scheme == "content")
        report.putBoolean(REPORT_EXTRA_CLIP_MATCH, streamUri != null && streamUri == clipUri)
        report.putBoolean(
            REPORT_INTENT_READ_GRANTED,
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        )
        report.putBoolean(
            REPORT_NO_WRITE_OR_PERSISTABLE_FLAGS,
            intent.flags and (
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                ) == 0
        )

        val bytes = try {
            requireNotNull(streamUri) { "EXTRA_STREAM missing" }
            contentResolver.openInputStream(streamUri)?.use { it.readBytes() }
                ?: throw IllegalStateException("ContentResolver returned no stream")
        } catch (error: Exception) {
            report.putString(REPORT_READ_ERROR, error.javaClass.simpleName + ": " + error.message)
            null
        }

        report.putBoolean(REPORT_READ_SUCCEEDED, bytes != null)
        if (bytes != null) {
            report.putLong(REPORT_BYTE_COUNT, bytes.size.toLong())
            report.putString(
                REPORT_SHA256,
                MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            )
        }

        report.putBoolean(REPORT_WRITE_REJECTED, streamUri != null && rejectsWrite(streamUri))
        report.putBoolean(
            REPORT_PERSISTABLE_REJECTED,
            streamUri != null && rejectsPersistableGrant(streamUri)
        )

        val reportUri = Uri.parse("content://$packageName.share-uri-test-report")
        contentResolver.call(reportUri, ShareUriTestReportProvider.METHOD_PUBLISH, null, report)
        runOnUiThread { finish() }
    }

    private fun rejectsWrite(uri: Uri): Boolean = try {
        contentResolver.openFileDescriptor(uri, "w")?.use { }
        false
    } catch (_: Exception) {
        true
    }

    private fun rejectsPersistableGrant(uri: Uri): Boolean = try {
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        contentResolver.releasePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        false
    } catch (_: Exception) {
        true
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "com.arabicsmart.keyboard.test.TARGET_PACKAGE"
        const val EXTRA_TARGET_UID = "com.arabicsmart.keyboard.test.TARGET_UID"
        const val EXTRA_DEFER_READ = "com.arabicsmart.keyboard.test.DEFER_READ"

        const val REPORT_PACKAGE = "recipient_package"
        const val REPORT_UID = "recipient_uid"
        const val REPORT_DIFFERENT_PACKAGE = "different_package"
        const val REPORT_DIFFERENT_UID = "different_uid"
        const val REPORT_CONTENT_URI = "content_uri"
        const val REPORT_EXTRA_CLIP_MATCH = "extra_clip_match"
        const val REPORT_INTENT_READ_GRANTED = "intent_read_granted"
        const val REPORT_NO_WRITE_OR_PERSISTABLE_FLAGS = "no_write_or_persistable_flags"
        const val REPORT_READ_SUCCEEDED = "read_succeeded"
        const val REPORT_READ_ERROR = "read_error"
        const val REPORT_BYTE_COUNT = "byte_count"
        const val REPORT_SHA256 = "sha256"
        const val REPORT_WRITE_REJECTED = "write_rejected"
        const val REPORT_PERSISTABLE_REJECTED = "persistable_rejected"

        @Volatile
        private var activeInstance: ShareUriRecipientActivity? = null

        internal fun readActiveNow() {
            val active = activeInstance
                ?: throw IllegalStateException("recipient Activity is not active")
            active.reported = false
            active.readIncomingShare()
        }
    }
}
