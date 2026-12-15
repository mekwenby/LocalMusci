package com.mek.carmusic;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** Test-APK-only owner bridge. No Kotlin or target-APK runtime dependency in its separate process. */
public final class TestFixtureControlProvider extends ContentProvider {
    public static final String AUTHORITY = "com.mek.carmusic.test.controls";
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context app = getContext();
        int caller = Binder.getCallingUid();
        int targetUid;
        try { targetUid = app.getPackageManager().getPackageUid("com.mek.carmusic", 0); }
        catch (PackageManager.NameNotFoundException e) { targetUid = -1; }
        if (caller != app.getApplicationInfo().uid && caller != targetUid) throw new SecurityException("Only the music test target may control fixtures");
        long token = Binder.clearCallingIdentity();
        try {
            return app.getContentResolver().call(Uri.parse("content://" + TestDocumentsProvider.AUTHORITY), method, arg, extras);
        } finally { Binder.restoreCallingIdentity(token); }
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Control calls only"); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("Control calls only"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("Control calls only"); }
}
