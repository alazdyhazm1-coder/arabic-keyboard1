package com.arabicsmart.keyboard.clip;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Test-APK-only IPC channel. The target instrumentation process may call this exported provider,
 * but the provider accepts calls only from its own UID or the explicitly named target application UID.
 */
public class ShareUriTestReportProvider extends ContentProvider {

    public static final String METHOD_RESET = "reset";
    public static final String METHOD_READ_ACTIVE = "read-active";
    public static final String METHOD_PUBLISH = "publish";
    public static final String METHOD_TAKE = "take";

    private static final String TARGET_PACKAGE = "com.arabicsmart.keyboard";
    private static final long REPORT_TIMEOUT_MS = 15_000L;

    private static final Object LOCK = new Object();
    private static Bundle latestReport;
    private static CountDownLatch reportReady = new CountDownLatch(1);

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        enforceTestCaller();

        if (METHOD_RESET.equals(method)) {
            ShareUriRecipientActivity.resetActiveForTest();
            synchronized (LOCK) {
                latestReport = null;
                reportReady = new CountDownLatch(1);
            }
            Bundle result = new Bundle();
            result.putBoolean("reset", true);
            return result;
        }

        if (METHOD_READ_ACTIVE.equals(method)) {
            ShareUriRecipientActivity.readActiveNow();
            Bundle result = new Bundle();
            result.putBoolean("read_requested", true);
            return result;
        }

        if (METHOD_PUBLISH.equals(method)) {
            synchronized (LOCK) {
                latestReport = extras == null ? new Bundle() : new Bundle(extras);
                reportReady.countDown();
            }
            Bundle result = new Bundle();
            result.putBoolean("published", true);
            return result;
        }

        if (METHOD_TAKE.equals(method)) {
            CountDownLatch latch;
            synchronized (LOCK) {
                latch = reportReady;
            }
            try {
                if (!latch.await(REPORT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    return null;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                        "Interrupted while waiting for share URI report", interrupted);
            }
            synchronized (LOCK) {
                Bundle result = latestReport == null ? null : new Bundle(latestReport);
                latestReport = null;
                reportReady = new CountDownLatch(1);
                return result;
            }
        }

        return super.call(method, arg, extras);
    }

    private void enforceTestCaller() {
        int callerUid = Binder.getCallingUid();
        int localUid = getContext() != null
                ? getContext().getApplicationInfo().uid
                : Process.myUid();

        Integer targetUid = null;
        if (getContext() != null) {
            try {
                ApplicationInfo targetInfo = getContext().getPackageManager()
                        .getApplicationInfo(TARGET_PACKAGE, 0);
                targetUid = targetInfo.uid;
            } catch (Exception ignored) {
                // A missing production package is not an authorized caller.
            }
        }

        if (callerUid != localUid && (targetUid == null || callerUid != targetUid)) {
            throw new SecurityException(
                    "share URI test report provider rejects this caller");
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
