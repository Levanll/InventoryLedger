package cn.levanll.inventory.qa;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Standalone test APK provider; no target or Kotlin runtime dependency. */
public final class RecoveryQaDocumentsProvider extends DocumentsProvider {
    private static final String GOOD_ROOT = "qa-good-root", DENIED_ROOT = "qa-denied-root";
    private static final String GOOD_TITLE = "QA Recovery Good", DENIED_TITLE = "QA Recovery Denied";
    private static final String GOOD_DOC = "qa-good-document", DENIED_DOC = "qa-denied-document";
    private static final String CREATES = "qa_creates", WRITES = "qa_writes", READS = "qa_reads", READ_OK = "qa_read_ok";
    private static final String NAME = "inventoryledger-recovery-v1.json", JSON = "application/json";
    private static final String[] ROOTS = {GOOD_ROOT, DENIED_ROOT};
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_ICON};
    private static final String[] DOC_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
    private boolean ready;

    @Override public boolean onCreate() {
        Context c = getContext();
        ready = c != null && "cn.levanll.inventory.next.test".equals(c.getPackageName())
            && (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
            && Build.VERSION.SDK_INT == 34 && "ranchu".equals(Build.HARDWARE)
            && "sdk_gphone64_x86_64".equals(Build.MODEL)
            && "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys".equals(Build.FINGERPRINT);
        if (ready) discovery("started");
        return ready;
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("qa_provider_guard");
    }
    private Context ownedContext() {
        Context c = getContext();
        require(ready && c != null);
        return c;
    }
    private static String id(String root) throws FileNotFoundException {
        if (GOOD_ROOT.equals(root)) return GOOD_DOC;
        if (DENIED_ROOT.equals(root)) return DENIED_DOC;
        throw new FileNotFoundException("qa_root");
    }
    private static String title(String root) throws FileNotFoundException {
        if (GOOD_ROOT.equals(root)) return GOOD_TITLE;
        if (DENIED_ROOT.equals(root)) return DENIED_TITLE;
        throw new FileNotFoundException("qa_root");
    }
    private File file(String docId) throws FileNotFoundException {
        final String name;
        if (GOOD_DOC.equals(docId)) name = "good.json";
        else if (DENIED_DOC.equals(docId)) name = "denied.json";
        else throw new FileNotFoundException("qa_doc");
        try {
            File folder = ownedContext().getDir("qa-recovery-documents", Context.MODE_PRIVATE).getCanonicalFile();
            File f = new File(folder, name);
            require(folder.equals(f.getCanonicalFile().getParentFile()));
            return f;
        } catch (IOException failure) {
            throw new FileNotFoundException("qa_path");
        }
    }
    // Optional fixed counts, no caller/document data; failure leaves discovery unchanged.
    private void discovery(String key) {
        require("started".equals(key) || "roots_requested".equals(key) || "roots_returned".equals(key));
        try {
            SharedPreferences state = ownedContext().getSharedPreferences("qa-recovery-discovery", Context.MODE_PRIVATE);
            int old = state.getInt(key, 0);
            if (old >= 0 && old <= 9999) state.edit().putInt(key, old + 1).commit();
        } catch (Exception ignored) { }
    }
    private SharedPreferences prefs() {
        return ownedContext().getSharedPreferences("qa-recovery-receipts", Context.MODE_PRIVATE);
    }
    private static String counterKey(String docId, String key) {
        return new StringBuilder().append(docId).append(":").append(key).toString();
    }
    private int count(String docId, String key) {
        return prefs().getInt(counterKey(docId, key), 0);
    }
    private void increment(String docId, String key) {
        require(prefs().edit().putInt(counterKey(docId, key), count(docId, key) + 1).commit());
    }
    @Override public synchronized Cursor queryRoots(String[] projection) throws FileNotFoundException {
        require(ready);
        discovery("roots_requested");
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        for (String root : ROOTS) {
            MatrixCursor.RowBuilder row = c.newRow();
            for (String col : c.getColumnNames()) {
                Object value = null;
                if (Root.COLUMN_ROOT_ID.equals(col) || Root.COLUMN_DOCUMENT_ID.equals(col)) value = root;
                else if (Root.COLUMN_TITLE.equals(col)) value = title(root);
                else if (Root.COLUMN_FLAGS.equals(col)) value = Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE;
                else if (Root.COLUMN_MIME_TYPES.equals(col)) value = JSON;
                else if (Root.COLUMN_AVAILABLE_BYTES.equals(col)) value = 16L * 1024L * 1024L;
                else if (Root.COLUMN_ICON.equals(col)) value = android.R.drawable.ic_menu_save;
                row.add(value);
            }
        }
        discovery("roots_returned");
        return c;
    }
    @Override public synchronized Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        append(c, documentId);
        return c;
    }
    @Override public synchronized Cursor queryChildDocuments(String parentDocumentId, String[] projection,
            String sortOrder) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        String child = id(parentDocumentId);
        if (file(child).exists()) append(c, child);
        return c;
    }
    private void append(MatrixCursor c, String docId) throws FileNotFoundException {
        require(ready);
        boolean isRoot = GOOD_ROOT.equals(docId) || DENIED_ROOT.equals(docId);
        File f = isRoot ? null : file(docId);
        if (f != null && !f.isFile()) throw new FileNotFoundException("qa_missing");
        MatrixCursor.RowBuilder row = c.newRow();
        for (String col : c.getColumnNames()) {
            Object value = null;
            if (Document.COLUMN_DOCUMENT_ID.equals(col)) value = docId;
            else if (Document.COLUMN_DISPLAY_NAME.equals(col)) value = isRoot ? title(docId) : NAME;
            else if (Document.COLUMN_MIME_TYPE.equals(col)) value = isRoot ? Document.MIME_TYPE_DIR : JSON;
            else if (Document.COLUMN_FLAGS.equals(col)) value = isRoot ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
            else if (Document.COLUMN_SIZE.equals(col)) value = f == null ? null : Long.valueOf(f.length());
            else if (Document.COLUMN_LAST_MODIFIED.equals(col)) value = f == null ? null : Long.valueOf(f.lastModified());
            else if (CREATES.equals(col) || WRITES.equals(col) || READS.equals(col) || READ_OK.equals(col))
                value = isRoot ? null : Integer.valueOf(count(docId, col));
            row.add(value);
        }
    }
    @Override public synchronized String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        if (!JSON.equals(mimeType) || !NAME.equals(displayName)) throw new FileNotFoundException("qa_name");
        String doc = id(parentDocumentId);
        require(count(doc, CREATES) == 0);
        try {
            require(file(doc).createNewFile());
        } catch (IOException failure) {
            throw new FileNotFoundException("qa_create");
        }
        increment(doc, CREATES);
        return doc;
    }
    private ParcelFileDescriptor openCounted(File f, int mode, String doc, String counter) throws FileNotFoundException {
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, mode);
        try {
            increment(doc, counter);
            return fd;
        } catch (RuntimeException failure) {
            try { fd.close(); } catch (IOException ignored) { }
            throw failure;
        }
    }
    @Override public synchronized ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File f = file(documentId);
        if (!f.isFile() || count(documentId, CREATES) != 1) throw new FileNotFoundException("qa_missing");
        if (signal != null) signal.throwIfCanceled();
        if ("w".equals(mode) || "wt".equals(mode)) {
            require(count(documentId, WRITES) == 0);
            return openCounted(f, ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE, documentId, WRITES);
        }
        if ("r".equals(mode)) {
            increment(documentId, READS);
            if (DENIED_DOC.equals(documentId)) throw new FileNotFoundException("qa_denied_read");
            require(count(documentId, WRITES) == 1 && count(documentId, READ_OK) < 2);
            return openCounted(f, ParcelFileDescriptor.MODE_READ_ONLY, documentId, READ_OK);
        }
        throw new FileNotFoundException("qa_mode");
    }
}
