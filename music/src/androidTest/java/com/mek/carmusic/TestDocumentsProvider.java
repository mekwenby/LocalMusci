package com.mek.carmusic;

import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-APK-only read-only SAF provider. Its own process needs only Android and Java APIs. */
public final class TestDocumentsProvider extends DocumentsProvider {
    public static final String AUTHORITY = "com.mek.carmusic.test.documents";
    private final Set<String> disconnected = ConcurrentHashMap.newKeySet();
    private volatile String failingDirectory;
    private volatile String delayedDirectory;
    private volatile boolean delayActive;
    private volatile String delayedDocument;
    private final AtomicInteger documentDelayCount = new AtomicInteger();

    private File base() { return new File(getContext().getFilesDir(), "music-provider"); }
    @Override public boolean onCreate() { resetFiles(); return true; }

    private static void deleteRecursive(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursive(child);
        if (file.exists() && !file.delete()) throw new IllegalStateException("Cannot reset fixture " + file);
    }
    private static void copy(InputStream input, File target) throws IOException {
        try (FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }
    private void resetFiles() {
        File base = base(); deleteRecursive(base); base.mkdirs();
        disconnected.clear(); failingDirectory = null; delayedDirectory = null; delayedDocument = null;
        File primary = new File(base, "primary/Music"); primary.mkdirs();
        File child = new File(primary, "子目录"); child.mkdirs();
        File usb = new File(base, "USB/Music"); usb.mkdirs();
        try {
            String[] names = getContext().getAssets().list("music-fixtures");
            if (names == null) return;
            for (String name : names) {
                if (name.equals("broken.mp3") || name.equals("cover.png") || name.equals("fixtures.json")) continue;
                File target = name.startsWith("晚风") ? new File(child, name)
                    : name.startsWith("微光") || name.startsWith("沿途") ? new File(primary, name) : new File(usb, name);
                try (InputStream input = getContext().getAssets().open("music-fixtures/" + name)) { copy(input, target); }
            }
        } catch (IOException e) { throw new IllegalStateException("Cannot copy audio fixtures", e); }
    }
    private File file(String id) throws FileNotFoundException {
        int colon = id.indexOf(':');
        String volume = colon < 0 ? id : id.substring(0, colon);
        String path = colon < 0 ? "" : id.substring(colon + 1);
        if ((!volume.equals("primary") && !volume.equals("USB")) || disconnected.contains(volume)) throw new FileNotFoundException("模拟来源断开");
        try {
            File root = new File(base(), volume).getCanonicalFile();
            File candidate = new File(root, path).getCanonicalFile();
            if (!candidate.getPath().startsWith(root.getPath() + File.separator) || !candidate.exists()) throw new FileNotFoundException(id);
            return candidate;
        } catch (IOException e) { throw new FileNotFoundException(id); }
    }
    private static String type(File file) {
        if (file.isDirectory()) return DocumentsContract.Document.MIME_TYPE_DIR;
        String name = file.getName(); int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "mp3": return "audio/mpeg"; case "flac": return "audio/flac";
            case "m4a": return "audio/mp4"; case "ogg": return "audio/ogg";
            case "wav": return "audio/wav"; case "aac": return "audio/aac";
            case "lrc": return "text/plain"; case "png": return "image/png";
            default: return "application/octet-stream";
        }
    }
    private static String[] columns(String[] projection) {
        return projection != null ? projection : new String[] {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_FLAGS };
    }
    private static void row(MatrixCursor cursor, String id, File file) {
        MatrixCursor.RowBuilder builder = cursor.newRow();
        for (String column : cursor.getColumnNames()) {
            Object value;
            switch (column) {
                case DocumentsContract.Document.COLUMN_DOCUMENT_ID: value = id; break;
                case DocumentsContract.Document.COLUMN_DISPLAY_NAME: value = file.getName(); break;
                case DocumentsContract.Document.COLUMN_MIME_TYPE: value = type(file); break;
                case DocumentsContract.Document.COLUMN_SIZE: value = file.isFile() ? file.length() : 0L; break;
                case DocumentsContract.Document.COLUMN_LAST_MODIFIED: value = file.lastModified(); break;
                case DocumentsContract.Document.COLUMN_FLAGS: value = 0; break;
                default: value = null;
            }
            builder.add(column, value);
        }
    }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : new String[] {
            DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.COLUMN_MIME_TYPES });
        for (String volume : new String[] { "primary", "USB" }) {
            if (disconnected.contains(volume)) continue;
            MatrixCursor.RowBuilder builder = cursor.newRow();
            for (String column : cursor.getColumnNames()) {
                Object value;
                switch (column) {
                    case DocumentsContract.Root.COLUMN_ROOT_ID: value = volume; break;
                    case DocumentsContract.Root.COLUMN_DOCUMENT_ID: value = volume + ":Music"; break;
                    case DocumentsContract.Root.COLUMN_TITLE: value = volume.equals("primary") ? "测试内置" : "测试U盘"; break;
                    case DocumentsContract.Root.COLUMN_FLAGS: value = DocumentsContract.Root.FLAG_LOCAL_ONLY | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD; break;
                    case DocumentsContract.Root.COLUMN_MIME_TYPES: value = "audio/*\ntext/plain"; break;
                    default: value = null;
                }
                builder.add(column, value);
            }
        }
        return cursor;
    }
    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        if (documentId.equals(delayedDocument)) {
            documentDelayCount.incrementAndGet();
            try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { documentDelayCount.decrementAndGet(); }
        }
        MatrixCursor cursor = new MatrixCursor(columns(projection)); row(cursor, documentId, file(documentId)); return cursor;
    }
    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) throws FileNotFoundException {
        if (parentDocumentId.equals(failingDirectory)) throw new FileNotFoundException("模拟目录枚举中断");
        if (parentDocumentId.equals(delayedDirectory)) {
            delayActive = true;
            try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { delayActive = false; }
        }
        File[] children = file(parentDocumentId).listFiles();
        MatrixCursor cursor = new MatrixCursor(columns(projection));
        if (children != null) {
            Arrays.sort(children, Comparator.comparing(File::getName));
            for (File child : children) row(cursor, parentDocumentId + "/" + child.getName(), child);
        }
        return cursor;
    }
    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal) throws FileNotFoundException {
        if (!mode.equals("r")) throw new SecurityException("测试来源只读");
        if (signal != null) signal.throwIfCanceled();
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public boolean isChildDocument(String parentDocumentId, String documentId) { return documentId.startsWith(parentDocumentId + "/"); }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        String id = arg != null ? arg : "primary:Music";
        String volume = id.substring(0, id.indexOf(':') < 0 ? id.length() : id.indexOf(':'));
        try {
            switch (method) {
                case "grant": {
                    Uri uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, id);
                    String target = extras != null ? extras.getString("package", "com.mek.carmusic") : "com.mek.carmusic";
                    getContext().grantUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                    Bundle result = new Bundle(); result.putString("treeUri", uri.toString()); return result;
                }
                case "disconnect": disconnected.add(volume); return Bundle.EMPTY;
                case "reconnect": disconnected.remove(volume); return Bundle.EMPTY;
                case "failEnumeration": failingDirectory = arg; return Bundle.EMPTY;
                case "delayEnumeration": delayedDirectory = arg; return Bundle.EMPTY;
                case "queryDelayActive": { Bundle result = new Bundle(); result.putBoolean("active", delayActive); return result; }
                case "delayDocument": delayedDocument = arg; return Bundle.EMPTY;
                case "queryDocumentDelayCount": { Bundle result = new Bundle(); result.putInt("count", documentDelayCount.get()); return result; }
                case "addBroken": {
                    try (InputStream input = getContext().getAssets().open("music-fixtures/broken.mp3")) { copy(input, new File(base(), "USB/Music/broken.mp3")); }
                    return Bundle.EMPTY;
                }
                case "addDuplicate": {
                    try (InputStream input = new FileInputStream(new File(base(), "primary/Music/子目录/晚风.mp3"))) { copy(input, new File(base(), "USB/Music/晚风.mp3")); }
                    return Bundle.EMPTY;
                }
                case "delete": deleteRecursive(file(id)); return Bundle.EMPTY;
                case "reset": resetFiles(); return Bundle.EMPTY;
                default: return super.call(method, arg, extras);
            }
        } catch (IOException e) { throw new IllegalStateException("Fixture control failed", e); }
    }
}
