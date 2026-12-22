package com.arabicsmart.keyboard.clip;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;

/**
 * Recipient hosted by the instrumentation APK, not by the production application.
 * The test can keep this Activity alive until after ClipShareEngine cancellation, then
 * ask the recipient process to open the granted URI.
 */
public class ShareUriRecipientActivity extends Activity {

    public static final String EXTRA_TARGET_PACKAGE =
            "com.arabicsmart.keyboard.test.TARGET_PACKAGE";
    public static final String EXTRA_TARGET_UID =
            "com.arabicsmart.keyboard.test.TARGET_UID";
    public static final String EXTRA_DEFER_READ =
            "com.arabicsmart.keyboard.test.DEFER_READ";

    public static final String REPORT_PACKAGE = "recipient_package";
    public static final String REPORT_UID = "recipient_uid";
    public static final String REPORT_DIFFERENT_PACKAGE = "different_package";
    public static final String REPORT_DIFFERENT_UID = "different_uid";
    public static final String REPORT_CONTENT_URI = "content_uri";
    public static final String REPORT_EXTRA_CLIP_MATCH = "extra_clip_match";
    public static final String REPORT_INTENT_READ_GRANTED = "intent_read_granted";
    public static final String REPORT_NO_WRITE_OR_PERSISTABLE_FLAGS =
            "no_write_or_persistable_flags";
    public static final String REPORT_READ_SUCCEEDED = "read_succeeded";
    public static final String REPORT_READ_ERROR = "read_error";
    public static final String REPORT_BYTE_COUNT = "byte_count";
    public static final String REPORT_SHA256 = "sha256";
    public static final String REPORT_WRITE_REJECTED = "write_rejected";
    public static final String REPORT_PERSISTABLE_REJECTED = "persistable_rejected";

    private static volatile ShareUriRecipientActivity activeInstance;

    private boolean reported;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = this;
        if (!getIntent().getBooleanExtra(EXTRA_DEFER_READ, false)) {
            readIncomingShare();
        }
    }

    @Override
    protected void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onDestroy();
    }

    /**
     * Public static entry point retained for the existing Kotlin instrumentation tests.
     */
    public static void readActiveNow() {
        ShareUriRecipientActivity active = activeInstance;
        if (active == null) {
            throw new IllegalStateException("recipient Activity is not active");
        }
        active.reported = false;
        active.readIncomingShare();
    }

    private void readIncomingShare() {
        if (reported) {
            return;
        }
        reported = true;

        Bundle report = new Bundle();
        Intent incomingIntent = getIntent();
        Object streamExtra = incomingIntent.getParcelableExtra(Intent.EXTRA_STREAM);
        Uri streamUri = streamExtra instanceof Uri ? (Uri) streamExtra : null;

        ClipData clipData = incomingIntent.getClipData();
        Uri clipUri = clipData != null && clipData.getItemCount() > 0
                ? clipData.getItemAt(0).getUri()
                : null;

        String expectedPackage = incomingIntent.getStringExtra(EXTRA_TARGET_PACKAGE);
        int expectedUid = incomingIntent.getIntExtra(EXTRA_TARGET_UID, -1);

        ApplicationInfo recipientInfo = getApplicationInfo();
        report.putString(REPORT_PACKAGE, getPackageName());
        report.putInt(REPORT_UID, recipientInfo.uid);
        report.putBoolean(REPORT_DIFFERENT_PACKAGE,
                !getPackageName().equals(expectedPackage));
        report.putBoolean(REPORT_DIFFERENT_UID,
                expectedUid >= 0
                        && recipientInfo.uid != expectedUid
                        && Process.myUid() != expectedUid);
        report.putBoolean(REPORT_CONTENT_URI,
                streamUri != null && "content".equals(streamUri.getScheme()));
        report.putBoolean(REPORT_EXTRA_CLIP_MATCH,
                streamUri != null && streamUri.equals(clipUri));
        report.putBoolean(REPORT_INTENT_READ_GRANTED,
                (incomingIntent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);

        int forbiddenFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
        report.putBoolean(REPORT_NO_WRITE_OR_PERSISTABLE_FLAGS,
                (incomingIntent.getFlags() & forbiddenFlags) == 0);

        byte[] bytes;
        try {
            if (streamUri == null) {
                throw new IllegalStateException("EXTRA_STREAM missing");
            }
            bytes = readAllBytes(streamUri);
        } catch (Exception error) {
            report.putString(REPORT_READ_ERROR,
                    error.getClass().getSimpleName() + ": " + error.getMessage());
            bytes = null;
        }

        report.putBoolean(REPORT_READ_SUCCEEDED, bytes != null);
        if (bytes != null) {
            report.putLong(REPORT_BYTE_COUNT, bytes.length);
            try {
                report.putString(REPORT_SHA256, sha256(bytes));
            } catch (Exception error) {
                throw new IllegalStateException("Unable to calculate share SHA-256", error);
            }
        }

        report.putBoolean(REPORT_WRITE_REJECTED,
                streamUri != null && rejectsWrite(streamUri));
        report.putBoolean(REPORT_PERSISTABLE_REJECTED,
                streamUri != null && rejectsPersistableGrant(streamUri));

        Uri reportUri = Uri.parse("content://" + getPackageName()
                + ".share-uri-test-report");
        getContentResolver().call(
                reportUri,
                ShareUriTestReportProvider.METHOD_PUBLISH,
                null,
                report
        );
        runOnUiThread(this::finish);
    }

    private byte[] readAllBytes(Uri uri) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) {
                throw new IllegalStateException("ContentResolver returned no stream");
            }
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] result = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int value = digest[i] & 0xff;
            result[i * 2] = hex[value >>> 4];
            result[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(result);
    }

    private boolean rejectsWrite(Uri uri) {
        try (ParcelFileDescriptor ignored =
                     getContentResolver().openFileDescriptor(uri, "w")) {
            return false;
        } catch (Exception expected) {
            return true;
        }
    }

    private boolean rejectsPersistableGrant(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            );
            getContentResolver().releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            );
            return false;
        } catch (Exception expected) {
            return true;
        }
    }
}
