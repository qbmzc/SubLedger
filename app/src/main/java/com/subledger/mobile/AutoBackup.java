package com.subledger.mobile;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automatic backups into a folder the user picked through the Storage Access Framework. One ZIP
 * per day ({@code 订阅账本-自动备份-<date>.zip}, the same format as a manual export), rewritten
 * while the day lasts; the newest {@link #KEEP} are kept and older ones deleted. Only files with
 * that exact name pattern are ever touched. The app itself uploads nothing: the backup leaves
 * the device only if the user picks a folder that another app syncs.
 */
final class AutoBackup {
    static final int KEEP = 7;
    /** Without a working automatic backup, the home screen asks for one after this many days. */
    static final int NUDGE_DAYS = 30;
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static final String PREFS = "backup";
    private static final String TREE = "tree";
    private static final String LAST_AT = "lastAt";
    private static final String LAST_REVISION = "lastRevision";
    private static final String ERROR = "error";
    private static final String SNOOZE = "snoozeUntil";

    private static final String PREFIX = "订阅账本-自动备份-";
    private static final Pattern NAME = Pattern.compile(Pattern.quote(PREFIX) + "(\\d{4}-\\d{2}-\\d{2})\\.zip");

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    /** True while a change-triggered backup is queued, so a burst of triggers runs it once. */
    private static final AtomicBoolean QUEUED = new AtomicBoolean();

    interface Done {
        /** Called on a background thread; {@code error} is null on success. */
        void finished(String error);
    }

    private AutoBackup() {
    }

    // --- Settings -----------------------------------------------------------------------------

    /** The chosen folder while the app still holds write access to it, else null. */
    static Uri folder(Context context) {
        String saved = prefs(context).getString(TREE, null);
        if (saved == null) {
            return null;
        }
        Uri tree = Uri.parse(saved);
        for (UriPermission permission : context.getContentResolver().getPersistedUriPermissions()) {
            if (permission.getUri().equals(tree) && permission.isWritePermission()) {
                return tree;
            }
        }
        return null;
    }

    /** True when a folder was chosen, even if access to it has since been lost. */
    static boolean configured(Context context) {
        return prefs(context).contains(TREE);
    }

    /** Keeps write access to {@code tree} across restarts and backs up there from now on. */
    static void setFolder(Context context, Uri tree) {
        ContentResolver resolver = context.getContentResolver();
        resolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        String old = prefs(context).getString(TREE, null);
        if (old != null && !old.equals(tree.toString())) {
            release(context, Uri.parse(old));
        }
        prefs(context).edit().putString(TREE, tree.toString())
                .remove(LAST_REVISION).remove(ERROR).apply();
    }

    /** Stops automatic backups; files already in the folder stay there. */
    static void turnOff(Context context) {
        String old = prefs(context).getString(TREE, null);
        if (old != null) {
            release(context, Uri.parse(old));
        }
        prefs(context).edit().remove(TREE).remove(LAST_REVISION).remove(ERROR).apply();
    }

    private static void release(Context context, Uri tree) {
        try {
            context.getContentResolver().releasePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Already gone.
        }
    }

    /** The chosen folder's name for display, e.g. "Download"; null when none is chosen. */
    static String folderName(Context context) {
        String saved = prefs(context).getString(TREE, null);
        if (saved == null) {
            return null;
        }
        Uri tree = Uri.parse(saved);
        try {
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor cursor = context.getContentResolver().query(root,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                    return cursor.getString(0);
                }
            }
        } catch (RuntimeException ignored) {
            // Access lost or the provider is gone; fall back to the id.
        }
        String id = DocumentsContract.getTreeDocumentId(tree);
        int colon = id.lastIndexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        return path.isEmpty() ? "所选文件夹" : path;
    }

    /** When the last backup (automatic or exported by hand) succeeded, epoch millis, or 0. */
    static long lastAt(Context context) {
        return prefs(context).getLong(LAST_AT, 0);
    }

    /** Why the last automatic backup failed, or null. */
    static String error(Context context) {
        return prefs(context).getString(ERROR, null);
    }

    /** Records a backup the user exported by hand. */
    static void exported(Context context) {
        prefs(context).edit().putLong(LAST_AT, System.currentTimeMillis()).apply();
    }

    static void snooze(Context context) {
        prefs(context).edit().putLong(SNOOZE, System.currentTimeMillis() + NUDGE_DAYS * DAY).apply();
    }

    /**
     * What the home screen should say about backups, or null when all is well: the automatic
     * backup is failing, or there is none, nothing was exported for {@link #NUDGE_DAYS} days and
     * {@link CloudSync} does not keep a copy either.
     */
    static String nudge(Context context, Ledger ledger) {
        if (ledger.subscriptions.isEmpty() && ledger.wallets.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (configured(context)) {
            return folder(context) == null ? "自动备份已失效：无法访问备份文件夹，请重新选择"
                    : error(context) == null ? null : "自动备份失败：" + error(context);
        }
        if (now < prefs(context).getLong(SNOOZE, 0) || CloudSync.healthy(context)) {
            return null;
        }
        long last = lastAt(context);
        if (last == 0) {
            return "还没有备份。数据只存在本机，卸载应用或换手机会全部丢失";
        }
        long days = (now - last) / DAY;
        return days >= NUDGE_DAYS ? "已有 " + days + " 天没有备份，建议开启自动备份" : null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // --- Running ------------------------------------------------------------------------------

    /** Backs up in the background if a folder is set and the ledger changed since the last backup. */
    static void runIfChanged(Context context) {
        Context app = context.getApplicationContext();
        if (folder(app) == null
                || new LedgerStore(app).revision() == prefs(app).getLong(LAST_REVISION, -1)
                || !QUEUED.compareAndSet(false, true)) {
            return;
        }
        WORKER.execute(() -> {
            QUEUED.set(false);
            if (new LedgerStore(app).revision() != prefs(app).getLong(LAST_REVISION, -1)) {
                write(app);
            }
        });
    }

    /** Backs up now, whether or not anything changed. */
    static void runNow(Context context, Done done) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> done.finished(write(app)));
    }

    /** Writes today's backup and deletes the oldest ones. Returns an error message, or null. */
    private static String write(Context app) {
        Uri tree = folder(app);
        if (tree == null) {
            return fail(app, "无法访问备份文件夹，请重新选择");
        }
        LedgerStore store = new LedgerStore(app);
        long revision = store.revision();
        Ledger snapshot;
        String json;
        try {
            snapshot = store.load();
            json = LedgerStore.encode(snapshot);
        } catch (Exception ex) {
            return fail(app, "无法读取账本");
        }
        ContentResolver resolver = app.getContentResolver();
        String name = PREFIX + LocalDate.now() + ".zip";
        try {
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            Map<String, String> existing = children(resolver, tree, rootId);
            String id = existing.get(name);
            Uri target = id != null ? DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    : DocumentsContract.createDocument(resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, rootId), "application/zip", name);
            if (target == null) {
                throw new IOException("createDocument");
            }
            try (OutputStream out = open(resolver, target)) {
                BackupZip.write(out, json, AttachmentStore.folder(app), snapshot.fileNames());
            }
            existing.put(name, DocumentsContract.getDocumentId(target));
            deleteOld(resolver, tree, existing);
        } catch (Exception ex) {
            // IOException, or SecurityException when the folder was removed or access revoked.
            return fail(app, "无法写入备份文件夹，请检查文件夹是否还在，或重新选择");
        }
        prefs(app).edit().putLong(LAST_AT, System.currentTimeMillis())
                .putLong(LAST_REVISION, revision).remove(ERROR).apply();
        return null;
    }

    private static String fail(Context app, String error) {
        prefs(app).edit().putString(ERROR, error).apply();
        return error;
    }

    /** Truncating write; providers without "wt" get "w" (a new file, so nothing to truncate). */
    private static OutputStream open(ContentResolver resolver, Uri target) throws IOException {
        OutputStream out;
        try {
            out = resolver.openOutputStream(target, "wt");
        } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException ex) {
            out = null;
        }
        if (out == null) {
            out = resolver.openOutputStream(target, "w");
        }
        if (out == null) {
            throw new IOException("openOutputStream");
        }
        return out;
    }

    /** Display name → document id of the folder's files. */
    private static Map<String, String> children(ContentResolver resolver, Uri tree, String rootId) {
        Map<String, String> names = new HashMap<>();
        Uri list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId);
        try (Cursor cursor = resolver.query(list, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (cursor != null && cursor.moveToNext()) {
                if (cursor.getString(1) != null) {
                    names.put(cursor.getString(1), cursor.getString(0));
                }
            }
        }
        return names;
    }

    /** Deletes our own daily backups beyond the newest {@link #KEEP}. Failures are ignored. */
    private static void deleteOld(ContentResolver resolver, Uri tree, Map<String, String> files) {
        List<String> dated = new ArrayList<>();
        for (String name : files.keySet()) {
            Matcher matcher = NAME.matcher(name);
            if (matcher.matches()) {
                dated.add(name);
            }
        }
        // The date in the name sorts as text.
        Collections.sort(dated, Collections.reverseOrder());
        for (int i = KEEP; i < dated.size(); i++) {
            String id = files.get(dated.get(i));
            try {
                DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id));
            } catch (Exception ignored) {
                // Read-only provider or already gone: keep it.
            }
        }
    }
}
