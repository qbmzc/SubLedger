package com.subledger.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opt-in sync between the user's devices through their own WebDAV server (settings in
 * SharedPreferences {@code sync}, not in backups). {@link SyncEngine} does the work on one
 * background thread; every write here happens on the main thread, like the screens' own, so the two
 * never overwrite each other. Runs when the app opens and when a changed ledger is left.
 */
final class CloudSync {
    static final String DEFAULT_FOLDER = "SubLedger";
    private static final String PREFS = "sync";
    private static final long MINUTE = 60_000;
    /** How often opening the home screen looks for changes from other devices. */
    private static final long PULL_EVERY = 5 * MINUTE;
    private static final long RETRY_AFTER = MINUTE;
    /** The home screen reports a failing sync after this long. */
    private static final int NUDGE_DAYS = 3;
    private static final long DAY = 24 * 60 * MINUTE;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean QUEUED = new AtomicBoolean();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** The screen in front, told when a sync ends. Main thread only. */
    private static WeakReference<LedgerActivity> front = new WeakReference<>(null);

    static final class Config {
        final boolean enabled;
        final String address, folder, user, password;

        Config(boolean enabled, String address, String folder, String user, String password) {
            this.enabled = enabled;
            this.address = address.trim();
            this.folder = folder.trim();
            this.user = user.trim();
            this.password = password;
        }

        boolean complete() {
            return !address.isEmpty() && !folder.isEmpty() && !user.isEmpty() && !password.isEmpty();
        }

        /** The same ledger in the cloud, so what was synced before still counts. */
        boolean sameTarget(Config other) {
            return address.equals(other.address) && folder.equals(other.folder) && user.equals(other.user);
        }

        String host() {
            try {
                String host = new URI(address).getHost();
                return host == null ? address : host;
            } catch (java.net.URISyntaxException ex) {
                return address;
            }
        }

        WebDav open() {
            return new WebDav(address, folder, user, password);
        }
    }

    interface Done {
        /** Called on the main thread; {@code error} is null on success. */
        void finished(String error);
    }

    private CloudSync() {
    }

    // --- Settings -----------------------------------------------------------------------------

    static Config load(Context context) {
        SharedPreferences prefs = prefs(context);
        return new Config(prefs.getBoolean("enabled", false), prefs.getString("address", ""),
                prefs.getString("folder", DEFAULT_FOLDER), prefs.getString("user", ""),
                prefs.getString("password", ""));
    }

    /** Main thread only. Another server, account or folder starts over with a first sync. */
    static void save(Context context, Config config) {
        SharedPreferences.Editor changes = prefs(context).edit()
                .putBoolean("enabled", config.enabled)
                .putString("address", config.address)
                .putString("folder", config.folder)
                .putString("user", config.user)
                .putString("password", config.password)
                .remove("error").remove("triedAt");
        if (!config.sameTarget(load(context))) {
            new LedgerStore(context).forgetSync();
            changes.remove("uploaded").remove("lastAt").remove("lastRevision");
        }
        changes.commit();
    }

    /** When the last sync succeeded, epoch millis, or 0. */
    static long lastAt(Context context) {
        return prefs(context).getLong("lastAt", 0);
    }

    /** Why the last sync failed, or null. */
    static String error(Context context) {
        return prefs(context).getString("error", null);
    }

    /** True when the ledger recently reached the cloud, so it no longer exists only on this phone. */
    static boolean healthy(Context context) {
        return load(context).enabled && System.currentTimeMillis() - lastAt(context) < AutoBackup.NUDGE_DAYS * DAY;
    }

    /** What the home screen should say about a sync that keeps failing, or null. */
    static String nudge(Context context) {
        String error = error(context);
        if (error == null || !load(context).enabled) {
            return null;
        }
        long last = lastAt(context);
        long days = (System.currentTimeMillis() - last) / DAY;
        return last == 0 ? "云同步还没有成功：" + error
                : days >= NUDGE_DAYS ? "云同步已 " + days + " 天没有成功：" + error : null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // --- Running ------------------------------------------------------------------------------

    static void attach(LedgerActivity screen) {
        front = new WeakReference<>(screen);
    }

    static void detach(LedgerActivity screen) {
        if (front.get() == screen) {
            front.clear();
        }
    }

    /**
     * Syncs in the background if this device has changes to send or, with {@code pull}, if it has
     * not looked for others' changes for a while.
     */
    static void runIfDue(Context context, boolean pull) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = prefs(app);
        if (!load(app).enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean changed = new LedgerStore(app).revision() != prefs.getLong("lastRevision", -1);
        boolean stale = pull && !within(now, prefs.getLong("lastAt", 0), PULL_EVERY);
        if (!changed && !stale || within(now, prefs.getLong("triedAt", 0), RETRY_AFTER)
                || !QUEUED.compareAndSet(false, true)) {
            return;
        }
        WORKER.execute(() -> {
            QUEUED.set(false);
            finish(app, sync(app), null);
        });
    }

    /** False also for a time in the future (the clock was changed). */
    private static boolean within(long now, long then, long span) {
        return now >= then && now - then < span;
    }

    static void runNow(Context context, Done done) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> finish(app, sync(app), done));
    }

    private static void finish(Context app, String error, Done done) {
        MAIN.post(() -> {
            if (done != null) {
                done.finished(error);
            }
            LedgerActivity screen = front.get();
            if (screen != null && !screen.isFinishing() && !screen.isDestroyed()) {
                screen.onSynced();
            }
        });
    }

    /** Returns an error message, or null. */
    private static String sync(Context app) {
        Config config = load(app);
        if (!config.enabled) {
            return null;
        }
        Device device = new Device(app, config);
        String error;
        try {
            SyncEngine.run(config.open(), device);
            error = null;
        } catch (Switched ex) {
            return null;
        } catch (IOException ex) {
            error = message(ex);
        } catch (RuntimeException ex) {
            error = ex.getMessage() == null ? "同步失败" : ex.getMessage();
        }
        String result = error;
        try {
            device.onMain(() -> {
                SharedPreferences.Editor changes = prefs(app).edit();
                if (result == null) {
                    changes.putLong("lastAt", System.currentTimeMillis())
                            .putLong("lastRevision", device.applied).remove("error").remove("triedAt");
                } else {
                    changes.putString("error", result).putLong("triedAt", System.currentTimeMillis());
                }
                changes.apply();
                return null;
            });
        } catch (IOException ex) {
            return null;
        }
        return result;
    }

    /** Our own messages as they are; the system's network errors in plain words. */
    static String message(IOException ex) {
        if (ex instanceof javax.net.ssl.SSLException) {
            return "无法建立安全连接，请检查地址和服务器证书（不支持自签名证书）";
        }
        return ex.getClass() == IOException.class && ex.getMessage() != null
                && ex.getMessage().codePoints().anyMatch(c -> c >= 0x4E00 && c <= 0x9FFF)
                ? ex.getMessage() : "连接不上服务器，请检查网络和地址";
    }

    /** The user turned sync off or chose another server while it ran. */
    private static final class Switched extends IOException {
    }

    private static final class Device implements SyncEngine.Local {
        private final Context app;
        private final Config config;
        private final LedgerStore store;
        /** The ledger revision that the last {@link #apply} left. */
        private long applied = -1;

        Device(Context app, Config config) {
            this.app = app;
            this.config = config;
            store = new LedgerStore(app);
        }

        /** Runs a write on the main thread, unless the settings changed since this sync began. */
        private <T> T onMain(Callable<T> write) throws IOException {
            FutureTask<T> task = new FutureTask<>(() -> {
                Config now = CloudSync.load(app);
                if (!now.enabled || !now.sameTarget(config)) {
                    throw new Switched();
                }
                return write.call();
            });
            MAIN.post(task);
            try {
                return task.get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("同步被中断");
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof IOException) {
                    throw (IOException) cause;
                }
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                throw new IOException("同步失败");
            }
        }

        @Override
        public long revision() {
            return store.revision();
        }

        @Override
        public Ledger load() {
            return store.load();
        }

        @Override
        public String base() {
            return store.syncBase();
        }

        @Override
        public String pending() {
            return store.syncPending();
        }

        @Override
        public Set<String> uploaded() {
            return new HashSet<>(prefs(app).getStringSet("uploaded", new HashSet<>()));
        }

        @Override
        public void addUploaded(String name) throws IOException {
            onMain(() -> {
                Set<String> names = uploaded();
                names.add(name);
                prefs(app).edit().putStringSet("uploaded", names).apply();
                return null;
            });
        }

        @Override
        public Ledger recordDue(Ledger ledger) {
            return ledger.recordDue(new RateStore(app).load(), LocalDate.now());
        }

        @Override
        public File folder() {
            return AttachmentStore.folder(app);
        }

        @Override
        public File staging() {
            File folder = new File(app.getCacheDir(), "sync");
            folder.mkdirs();
            return folder;
        }

        @Override
        public boolean apply(long revision, Ledger ledger, String base) throws IOException {
            return onMain(() -> {
                if (store.revision() != revision) {
                    return false;
                }
                Ledger before = store.load();
                String[] staged = staging().list();
                boolean files = staged != null && staged.length > 0;
                if (files || !LedgerStore.encode(before).equals(LedgerStore.encode(ledger))) {
                    AttachmentStore.moveFrom(app, staging());
                    clearReceipts(before, ledger);
                    store.saveSynced(ledger, base);
                    applied = store.revision();
                    AttachmentStore.prune(app, ledger);
                    RenewalReminder.refresh(app);
                } else {
                    store.markSync(base, null);
                    applied = revision;
                }
                return true;
            });
        }

        /** Reminders already shown for a renewal that another device changed or removed. */
        private void clearReceipts(Ledger before, Ledger after) {
            for (Subscription entry : before.subscriptions) {
                Subscription next = after.subscription(entry.id);
                if (next == null || !next.anchor.equals(entry.anchor) || next.cycle != entry.cycle
                        || next.every != entry.every || next.mode != entry.mode || next.trial != entry.trial
                        || next.reminderDays != entry.reminderDays) {
                    RenewalReminder.clearReceipt(app, entry.id);
                }
            }
        }

        @Override
        public void mark(String base, String pending) throws IOException {
            onMain(() -> {
                store.markSync(base, pending);
                if (pending == null) {
                    prefs(app).edit().remove("uploaded").apply();
                }
                return null;
            });
        }
    }
}
