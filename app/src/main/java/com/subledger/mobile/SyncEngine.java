package com.subledger.mobile;

import org.json.JSONException;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * One two-way sync with a WebDAV folder holding {@code ledger.json} (the backup format) and
 * {@code attachments/<file>}: download, {@link SyncMerge}, save here, upload. Order matters: the
 * merged ledger is saved here together with the cloud's version as the new base before anything is
 * uploaded, and files are uploaded before the ledger that names them, so stopping at any point
 * loses nothing and the next sync carries on. Independent of Android apart from {@link LedgerStore}'s
 * codec, so it is tested off the device.
 */
final class SyncEngine {
    static final String LEDGER = BackupZip.LEDGER;
    static final String FOLDER = "attachments";
    private static final int ATTEMPTS = 5;

    /** This device's side. Implementations refuse writes once the sync settings changed. */
    interface Local {
        /** Changes on every save of the ledger. */
        long revision();

        Ledger load();

        /** The last ledger both sides agreed on, encoded, or null. */
        String base();

        /** A ledger whose upload was started but not confirmed, encoded, or null. */
        String pending();

        /** Files uploaded since the last finished sync, so an interrupted first sync carries on. */
        Set<String> uploaded();

        void addUploaded(String name) throws IOException;

        Ledger recordDue(Ledger ledger);

        /** Where attachment files live. */
        File folder();

        /** Where files are downloaded to; its files move into {@link #folder} in {@link #apply}. */
        File staging();

        /**
         * Saves {@code ledger} and {@code base} in one step, unless the ledger is no longer at
         * {@code revision}: then it changes nothing and returns false.
         */
        boolean apply(long revision, Ledger ledger, String base) throws IOException;

        /** Saves the bookkeeping only; a null {@code pending} also clears {@link #uploaded}. */
        void mark(String base, String pending) throws IOException;
    }

    private SyncEngine() {
    }

    /** Checks address, account and folder, creating the folder. True when the cloud has a ledger. */
    static boolean check(WebDav dav) throws IOException {
        if (dav.get(LEDGER, BackupZip.MAX_LEDGER_BYTES) != null) {
            return true;
        }
        dav.makeFolders(FOLDER);
        return false;
    }

    static void run(WebDav dav, Local local) throws IOException {
        try {
            sync(dav, local);
        } catch (JSONException ex) {
            throw new IOException("无法处理账本数据");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            // Limits of the merged ledger, or a ledger that cannot be read or saved.
            throw new IOException(ex.getMessage() == null ? "无法处理账本数据" : ex.getMessage());
        }
    }

    private static void sync(WebDav dav, Local local) throws IOException, JSONException {
        int refused = 0;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            WebDav.Content cloud = dav.get(LEDGER, BackupZip.MAX_LEDGER_BYTES);
            long revision = local.revision();
            Ledger mine = local.load();
            Ledger theirs = cloud == null ? null : decode(cloud.bytes);
            String cloudText = theirs == null ? null : LedgerStore.encode(theirs);
            Ledger merged = mine;
            if (theirs != null && !cloudText.equals(LedgerStore.encode(mine))) {
                // An upload whose confirmation got lost did arrive.
                String base = cloudText.equals(local.pending()) ? cloudText : local.base();
                merged = local.recordDue(SyncMerge.merge(base == null ? null : LedgerStore.decode(base), mine, theirs));
            }
            String text = LedgerStore.encode(merged);
            Set<String> inCloud = theirs == null ? new HashSet<>() : theirs.fileNames();
            download(dav, local, merged, inCloud);
            if (!local.apply(revision, merged, cloudText)) {
                // The user changed something meanwhile.
                continue;
            }
            if (text.equals(cloudText)) {
                local.mark(text, null);
                return;
            }

            if (cloud == null) {
                dav.makeFolders(FOLDER);
            }
            upload(dav, local, merged, inCloud);
            // Not every server honours If-Match, so look again right before writing.
            WebDav.Content now = dav.get(LEDGER, BackupZip.MAX_LEDGER_BYTES);
            if (cloud == null ? now != null : now == null || !Arrays.equals(now.bytes, cloud.bytes)) {
                continue;
            }
            local.mark(cloudText, text);
            // Refused twice although nothing changed: the server's ETags are unusable.
            boolean guarded = refused < 2;
            if (!dav.put(LEDGER, text.getBytes(StandardCharsets.UTF_8), guarded, now != null,
                    now == null ? null : now.etag)) {
                refused++;
                continue;
            }
            local.mark(text, null);
            for (String name : inCloud) {
                if (!merged.fileNames().contains(name)) {
                    try {
                        dav.delete(FOLDER + "/" + name);
                    } catch (IOException ex) {
                        // A leftover file does no harm.
                        break;
                    }
                }
            }
            return;
        }
        throw new IOException("账本正在其他地方修改，请稍后再同步");
    }

    private static Ledger decode(byte[] bytes) throws IOException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        try {
            if (new org.json.JSONObject(text).getInt("version") > LedgerStore.VERSION) {
                throw new IOException("云端账本来自更新的版本，请先更新这台设备上的应用");
            }
            return LedgerStore.decode(text);
        } catch (JSONException | RuntimeException ex) {
            throw new IOException("云端的 " + LEDGER + " 已损坏。请在网盘里恢复它的旧版本，或删除它后由本机重新上传");
        }
    }

    private static void download(WebDav dav, Local local, Ledger merged, Set<String> inCloud) throws IOException {
        for (String name : merged.fileNames()) {
            File staged = new File(local.staging(), name);
            if (inCloud.contains(name) && !new File(local.folder(), name).isFile() && !staged.isFile()) {
                // Missing in the cloud too: the record stays without its file.
                dav.get(FOLDER + "/" + name, staged, Attachment.MAX_BYTES);
            }
        }
    }

    private static void upload(WebDav dav, Local local, Ledger merged, Set<String> inCloud) throws IOException {
        Set<String> done = local.uploaded();
        for (String name : merged.fileNames()) {
            File file = new File(local.folder(), name);
            if (inCloud.contains(name) || done.contains(name) || !file.isFile()) {
                continue;
            }
            try {
                dav.put(FOLDER + "/" + name, file);
            } catch (FileNotFoundException ex) {
                // Deleted here just now; the next sync removes the record too.
                continue;
            }
            local.addUploaded(name);
        }
    }
}
