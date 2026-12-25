package com.subledger.mobile;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.text.InputType;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Settings: ledger shortcuts, backups, reminder health, appearance and updates. */
public final class SettingsActivity extends LedgerActivity {
    private static final int SAVE_BACKUP = 10;
    private static final int OPEN_BACKUP = 11;
    private static final int PICK_FOLDER = 14;
    private static final int MAX_BACKUP_BYTES = 8 * 1024 * 1024;
    private static final String HOME = "https://github.com/" + Updater.REPO;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA);

    @Override
    protected void onResume() {
        super.onResume();
        // Permissions and system switches may have changed while the user was in system settings.
        render();
    }

    private void render() {
        LinearLayout root = screen("设置", null, 720);

        section(root, "账本");
        LinearLayout ledgerGroup = group();
        addRow(ledgerGroup, link("余额账户", null, () -> open(WalletsActivity.class)));
        addRow(ledgerGroup, link("扣款记录", null, () -> open(HistoryActivity.class)));
        addRow(ledgerGroup, link("支出统计与汇率", null, () -> open(StatsActivity.class)));
        addRow(ledgerGroup, link("导出账单与发票", "按月挑选", this::chooseMonthToExport));
        addRow(ledgerGroup, link("导入支付宝 / 微信账单", "找出订阅", () -> open(ImportActivity.class)));
        root.addView(ledgerGroup);

        renderBackup(root);
        renderSync(root);
        renderReminders(root);
        renderRecognition(root);

        if (Palette.dynamicAvailable()) {
            section(root, "外观");
            LinearLayout look = group();
            addRow(look, toggle("跟随壁纸取色", Palette.dynamicEnabled(this), on -> {
                Palette.setDynamic(this, on);
                RenewalReminder.refresh(this);
                recreate();
            }));
            root.addView(look);
            hint(root, "关闭后使用应用自带的石板灰配蓝色。");
        }

        section(root, "关于");
        LinearLayout about = group();
        addRow(about, link("检查更新", "当前 " + Updater.installedVersion(this), () -> checkForUpdate(true)));
        addRow(about, toggle("每天自动检查更新", Updater.autoEnabled(this), on -> {
            Updater.setAuto(this, on);
            toast(on ? "已开启，每天最多检查一次" : "已关闭自动检查更新");
        }));
        addRow(about, link("项目主页", "GitHub", () -> view(Uri.parse(HOME))));
        root.addView(about);
        CloudSync.Config sync = CloudSync.load(this);
        hint(root, (sync.enabled ? "账本保存在本机，并同步到你自己的 WebDAV 服务器（" + sync.host() + "）。" : "账本只保存在本机。")
                + "此外应用联网只为获取汇率、检查更新"
                + (Recognizer.load(this).enabled ? "，以及在你使用 AI 识别时把所选图片和订阅名称发给你设置的接口。"
                : "，不上传任何订阅内容。"));
        gap(root, 24);
    }

    // --- Backup ---------------------------------------------------------------------------------

    private void renderBackup(LinearLayout root) {
        section(root, "备份与恢复");
        boolean on = AutoBackup.configured(this);
        LinearLayout backup = group();
        addRow(backup, toggle("自动备份", on, enable -> {
            if (enable) {
                pickFolder();
            } else {
                AutoBackup.turnOff(this);
                toast("已关闭自动备份，文件夹里已有的备份不会删除");
                render();
            }
        }));
        if (on) {
            String name = AutoBackup.folderName(this);
            addRow(backup, link("备份文件夹", name, this::pickFolder));
            addRow(backup, link("立即备份", lastBackup(), this::backUpNow));
        }
        addRow(backup, link("导出备份文件", on ? null : lastBackup(), () -> startActivityForResult(
                new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_TITLE, "订阅账本备份-" + LocalDate.now() + ".zip"), SAVE_BACKUP)));
        addRow(backup, link("从备份合并", null, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN_BACKUP)));
        root.addView(backup);
        String problem = AutoBackup.nudge(this, ledgerStore().load());
        if (on && problem != null) {
            gap(root, 6);
            TextView error = label(problem, 13, colors.amber, true);
            error.setPadding(dp(4), 0, dp(4), 0);
            root.addView(error);
        }
        hint(root, on
                ? "账本有变化时自动保存一份完整备份（含附件），每天一个文件，保留最近 " + AutoBackup.KEEP + " 天。"
                + "选网盘的同步文件夹（如坚果云、OneDrive），备份也会存到云端；自动备份本身不上传数据。"
                : "数据只存在本机，卸载应用或换手机会全部丢失。开启自动备份后，每天把完整备份（含附件）"
                + "存到你选的文件夹，保留最近 " + AutoBackup.KEEP + " 天。备份内容是明文，请放在可信位置。");
    }

    private String lastBackup() {
        long at = AutoBackup.lastAt(this);
        return at == 0 ? "还没有备份" : "上次 " + when(at);
    }

    private static String when(long at) {
        return WHEN.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, PICK_FOLDER);
        } catch (ActivityNotFoundException ex) {
            toast("这台设备不支持选择文件夹，请用「导出备份文件」");
            render();
        }
    }

    private void backUpNow() {
        toast("正在备份…");
        AutoBackup.runNow(this, error -> runOnUiThread(() -> {
            toast(error == null ? "已备份到「" + AutoBackup.folderName(this) + "」" : error);
            if (!isFinishing() && !isDestroyed()) {
                render();
            }
        }));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = resultCode == RESULT_OK && data != null ? data.getData() : null;
        if (requestCode == PICK_FOLDER) {
            if (uri == null) {
                render();
                return;
            }
            try {
                AutoBackup.setFolder(this, uri);
            } catch (SecurityException ex) {
                toast("无法使用这个文件夹，请换一个");
                render();
                return;
            }
            backUpNow();
        } else if (uri != null && requestCode == SAVE_BACKUP) {
            exportBackup(uri);
        } else if (uri != null && requestCode == OPEN_BACKUP) {
            importBackup(uri);
        }
    }

    private void exportBackup(Uri uri) {
        Ledger snapshot = ledgerStore().load();
        File folder = AttachmentStore.folder(this);
        Context app = getApplicationContext();
        new Thread(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                if (stream == null) {
                    throw new IOException("无法打开备份文件");
                }
                BackupZip.write(stream, LedgerStore.encode(snapshot), folder, snapshot.fileNames());
                AutoBackup.exported(app);
                runOnUiThread(() -> {
                    toast("备份已导出（含 " + snapshot.attachments.size() + " 个附件）");
                    if (!isFinishing() && !isDestroyed()) {
                        render();
                    }
                });
            } catch (Exception ex) {
                runOnUiThread(() -> toast("导出失败，请检查文件位置和可用空间"));
            }
        }, "backup-export").start();
    }

    private void importBackup(Uri uri) {
        File staging = new File(getCacheDir(), "import-" + java.util.UUID.randomUUID());
        File folder = AttachmentStore.folder(this);
        new Thread(() -> {
            try (PushbackInputStream stream = new PushbackInputStream(openOrThrow(uri), 4)) {
                byte[] head = new byte[4];
                int read = stream.read(head);
                if (read > 0) {
                    stream.unread(head, 0, read);
                }
                String json = BackupZip.isZip(head) ? BackupZip.read(stream, staging) : readJson(stream);
                // Keep attachments and icon pictures only when their file came with the backup or is already here.
                Ledger imported = LedgerStore.decode(json).keepFiles(name ->
                        new File(staging, name).isFile() || new File(folder, name).isFile());
                runOnUiThread(() -> confirmImport(imported, staging));
            } catch (Exception ex) {
                AttachmentStore.deleteTree(staging);
                runOnUiThread(() -> toast("导入失败，请选择有效的订阅账本备份（.zip 或 .json）"));
            }
        }, "backup-import").start();
    }

    private InputStream openOrThrow(Uri uri) throws IOException {
        InputStream stream = getContentResolver().openInputStream(uri);
        if (stream == null) {
            throw new IOException("无法打开备份文件");
        }
        return stream;
    }

    private static String readJson(InputStream stream) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (bytes.size() + count > MAX_BACKUP_BYTES) {
                throw new IOException("备份文件过大");
            }
            bytes.write(buffer, 0, count);
        }
        return bytes.toString("UTF-8");
    }

    private void confirmImport(Ledger imported, File staging) {
        if (isFinishing() || isDestroyed()) {
            AttachmentStore.deleteTree(staging);
            return;
        }
        String counts = imported.subscriptions.size() + " 条订阅";
        if (!imported.wallets.isEmpty()) {
            counts += "、" + imported.wallets.size() + " 个余额账户";
        }
        if (!imported.payments.isEmpty()) {
            counts += "、" + imported.payments.size() + " 条扣款记录";
        }
        if (!imported.attachments.isEmpty()) {
            counts += "、" + imported.attachments.size() + " 个附件";
        }
        alert().setTitle("合并备份")
                .setMessage("备份中有 " + counts + "。同一条记录将以备份中的内容为准。")
                .setNegativeButton("取消", null)
                .setPositiveButton("合并", (dialog, button) -> {
                    AttachmentStore.moveFrom(this, staging);
                    if (commit(() -> ledgerStore().load().merge(imported))) {
                        toast("备份已合并");
                        render();
                    }
                })
                .setOnDismissListener(dialog -> AttachmentStore.deleteTree(staging))
                .show();
    }

    // --- WebDAV sync ----------------------------------------------------------------------------

    @Override
    void onSynced() {
        super.onSynced();
        render();
    }

    private void renderSync(LinearLayout root) {
        section(root, "云同步（WebDAV）");
        CloudSync.Config config = CloudSync.load(this);
        LinearLayout group = group();
        addRow(group, toggle("在多台设备间同步", config.enabled, on -> {
            if (on && !config.complete()) {
                // Turned on once the server is saved; closing the sheet turns the switch back.
                syncSheet(true);
                return;
            }
            CloudSync.save(this, new CloudSync.Config(on, config.address, config.folder, config.user, config.password));
            if (on) {
                syncNow();
            } else {
                toast("已关闭同步，本机和云端的账本都保留");
            }
            render();
        }));
        addRow(group, link("服务器设置", config.complete() ? config.host() : "未设置", () -> syncSheet(false)));
        String error = CloudSync.error(this);
        if (config.enabled) {
            long at = CloudSync.lastAt(this);
            addRow(group, link("立即同步", at == 0 ? "还没有同步" : "上次 " + when(at), this::syncNow));
        }
        root.addView(group);
        if (config.enabled && error != null) {
            gap(root, 6);
            TextView problem = label("同步失败：" + error, 13, colors.amber, true);
            problem.setPadding(dp(4), 0, dp(4), 0);
            root.addView(problem);
        }
        hint(root, config.enabled
                ? "打开应用和修改账本后自动同步订阅、余额、扣款记录和附件，删除也会同步。两台设备改了同一项的同一处时，"
                + "以后同步的为准。同步不能代替备份，建议同时开启自动备份。"
                : "把账本同步到你自己的 WebDAV 网盘（坚果云、Nextcloud、群晖等），在多台设备上使用同一个账本。"
                + "默认关闭，关闭时不会上传任何内容。");
    }

    private void syncNow() {
        toast("正在同步…");
        CloudSync.runNow(this, error -> toast(error == null ? "同步完成" : "同步失败：" + error));
    }

    /** Server, account and folder; {@code enabling} turns sync on when saved. */
    private void syncSheet(boolean enabling) {
        CloudSync.Config saved = CloudSync.load(this);
        Sheet sheet = sheet("WebDAV 服务器").detents(1f);
        LinearLayout body = sheet.body;
        EditText address = input("https://dav.jianguoyun.com/dav/", saved.address,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 300);
        EditText user = input("", saved.user,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 200);
        EditText password = input("", saved.password,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 400);
        EditText folder = input(CloudSync.DEFAULT_FOLDER, saved.folder, InputType.TYPE_CLASS_TEXT, 100);
        addField(body, "服务器地址", address);
        addField(body, "账号", user);
        addField(body, "密码", password);
        hint(body, "坚果云请在网页版「账户信息 → 安全选项 → 第三方应用管理」生成应用密码填在这里，不要用登录密码。");
        addField(body, "文件夹", folder);
        hint(body, "所有设备填同样的地址、账号和文件夹。首次同步会合并两边的账本，不会删除任何记录；"
                + "两边都有的同一条记录以云端为准。云端的账本和附件是明文，请只用你信任的服务器。密码只保存在本机，不会进入备份。");

        gap(body, 16);
        TextView result = label("", 13, colors.muted, false);
        result.setPadding(dp(4), 0, dp(4), 0);
        Supplier<CloudSync.Config> current = () -> new CloudSync.Config(enabling || saved.enabled, fieldValue(address),
                fieldValue(folder).isEmpty() ? CloudSync.DEFAULT_FOLDER : fieldValue(folder),
                fieldValue(user), password.getText().toString());
        int[] test = new int[1];
        body.addView(action("测试连接", colors.card, colors.accent, () -> {
            CloudSync.Config config = current.get();
            WebDav dav;
            try {
                if (!config.complete()) {
                    throw new IllegalArgumentException("请先填写地址、账号和密码");
                }
                dav = config.open();
            } catch (IllegalArgumentException ex) {
                result.setTextColor(colors.amber);
                result.setText(ex.getMessage());
                return;
            }
            int number = ++test[0];
            result.setTextColor(colors.muted);
            result.setText("正在连接 " + config.host() + "…");
            new Thread(() -> {
                String outcome;
                boolean ok = true;
                try {
                    outcome = SyncEngine.check(dav) ? "连接成功，云端已有账本，首次同步会与本机合并。"
                            : "连接成功，云端还没有账本，会上传本机的账本。";
                } catch (IOException ex) {
                    outcome = "连接失败：" + CloudSync.message(ex);
                    ok = false;
                }
                String text = outcome;
                boolean success = ok;
                runOnUiThread(() -> {
                    if (number == test[0]) {
                        result.setTextColor(success ? colors.accent : colors.amber);
                        result.setText(text);
                    }
                });
            }, "webdav-test").start();
        }), new LinearLayout.LayoutParams(-1, dp(48)));
        gap(body, 8);
        body.addView(result);

        Supplier<String> state = () -> String.join("\u0001", fieldValue(address), fieldValue(folder),
                fieldValue(user), password.getText().toString());
        String initial = state.get();
        sheet.unsaved(() -> !state.get().equals(initial));
        sheet.leading("取消", sheet::cancel);
        sheet.trailing("保存", () -> {
            CloudSync.Config config = current.get();
            if (config.user.isEmpty()) {
                user.setError("请填写账号");
                return false;
            }
            if (config.password.isEmpty()) {
                password.setError("请填写密码");
                return false;
            }
            try {
                config.open();
            } catch (IllegalArgumentException ex) {
                address.setError(ex.getMessage());
                return false;
            }
            CloudSync.save(this, config);
            if (config.enabled) {
                syncNow();
            } else {
                toast("已保存");
            }
            return true;
        });
        sheet.onDismiss(this::render);
        sheet.show();
    }

    // --- Reminders ------------------------------------------------------------------------------

    private void renderReminders(LinearLayout root) {
        section(root, "续费提醒");
        LinearLayout reminders = group();
        boolean notifications = RenewalReminder.enabled(this);
        addRow(reminders, status("通知", notifications, notifications ? "已开启" : "未开启", () ->
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))));
        if (!RenewalReminder.exactAllowed(this) && Build.VERSION.SDK_INT >= 31) {
            addRow(reminders, status("准时提醒", false, "未允许", () -> settings(
                    new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri()))));
        }
        boolean unrestricted = RenewalReminder.unrestricted(this);
        addRow(reminders, status("后台运行", unrestricted, unrestricted ? "不受限制" : "可能被省电策略推迟",
                unrestricted ? this::openAppInfo : this::askUnrestricted));
        addRow(reminders, link("发送测试通知", null, () -> {
            if (!RenewalReminder.test(this)) {
                toast("通知未开启，请先开启通知");
            }
        }));
        addRow(reminders, link("应用信息（自启动、耗电）", null, this::openAppInfo));
        root.addView(reminders);
        String tip = RenewalReminder.makerTip();
        hint(root, "提醒在续费前按每项设置的天数，于上午 9 点发出。"
                + (tip == null ? "如果提醒没有按时出现，请在「应用信息」里允许后台运行。"
                : "国产系统会限制后台应用，提醒可能收不到。" + tip));
    }

    private void askUnrestricted() {
        // The direct prompt; some systems lack it, then the list of apps, then the app's own page.
        if (!settings(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()))
                && !settings(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
            openAppInfo();
        }
    }

    private void openAppInfo() {
        settings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()));
    }

    private Uri packageUri() {
        return Uri.parse("package:" + getPackageName());
    }

    /** Opens a system screen; false when this system has none for {@code intent}. */
    private boolean settings(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ex) {
            return false;
        }
    }

    private void view(Uri uri) {
        if (!settings(new Intent(Intent.ACTION_VIEW, uri))) {
            toast("没有可以打开网页的应用");
        }
    }


    // --- AI recognition ---------------------------------------------------------------------------

    private void renderRecognition(LinearLayout root) {
        section(root, "AI 识别账单");
        Recognizer.Config config = Recognizer.load(this);
        LinearLayout group = group();
        addRow(group, toggle("用 AI 识别账单图片", config.enabled, on -> {
            if (on && !config.complete()) {
                // Turned on once the endpoint is saved; closing the sheet turns the switch back.
                recognitionSheet(true);
                return;
            }
            Recognizer.save(this, new Recognizer.Config(on, config.protocol, config.baseUrl, config.apiKey, config.model));
            render();
        }));
        addRow(group, link("接口设置", config.complete() ? config.protocol.label + " · " + config.model : "未设置",
                () -> recognitionSheet(false)));
        root.addView(group);
        hint(root, config.enabled
                ? "在首页点「识别」，拍照或选一张账单截图，识别结果会填进表单，由你核对后保存。图片和订阅名称会发送到 "
                        + config.host() + "。"
                : "用你自己配置的 AI 模型识别账单截图或照片里的订阅和扣款，自动填表。默认关闭，关闭时不会发送任何内容。");
    }

    /** Endpoint, key and model; {@code enabling} turns recognition on when saved. */
    private void recognitionSheet(boolean enabling) {
        Recognizer.Config saved = Recognizer.load(this);
        Sheet sheet = sheet("AI 接口设置").detents(1f);
        LinearLayout body = sheet.body;
        body.addView(label("选择服务商提供的接口格式：OpenAI、通义千问、豆包、智谱、硅基流动、OpenRouter 等大多提供 OpenAI 兼容接口，"
                + "Claude 用 Anthropic 格式。所用模型需要能识别图片。", 13, colors.muted, false));
        gap(body, 12);
        Recognizer.Protocol[] protocols = Recognizer.Protocol.values();
        String[] labels = new String[protocols.length];
        for (int i = 0; i < protocols.length; i++) {
            labels[i] = protocols[i].label;
        }
        EditText base = input("", saved.baseUrl,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 300);
        EditText key = input("API Key", saved.apiKey,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 400);
        EditText model = input("", saved.model, InputType.TYPE_CLASS_TEXT, 100);
        TextView baseHint = label("", 12, colors.muted, false);
        baseHint.setPadding(dp(4), dp(4), dp(4), 0);
        Runnable[] describe = new Runnable[1];
        Segmented protocol = segmented(labels, saved.protocol.ordinal(), index -> describe[0].run());
        describe[0] = () -> {
            boolean openai = protocols[protocol.selected()] == Recognizer.Protocol.OPENAI;
            base.setHint(openai ? "https://api.openai.com/v1" : "https://api.anthropic.com");
            baseHint.setText(openai ? "填到 /v1 这一级（以服务商文档为准），应用会补上 /chat/completions。"
                    : "填服务商给出的地址，应用会补上 /v1/messages。");
            model.setHint(openai ? "例如 gpt-4o、qwen-vl-max" : "例如 claude-opus-5-5");
        };
        describe[0].run();
        addField(body, "接口格式", protocol);
        protocol.getLayoutParams().height = dp(42);
        addField(body, "接口地址", base);
        body.addView(baseHint);
        addField(body, "API Key", key);
        addField(body, "模型名称", model);
        hint(body, "API Key 只保存在本机，不会进入备份。");

        gap(body, 16);
        TextView result = label("", 13, colors.muted, false);
        result.setPadding(dp(4), 0, dp(4), 0);
        Recognizer.Call[] testing = new Recognizer.Call[1];
        Supplier<Recognizer.Config> current = () -> new Recognizer.Config(enabling || saved.enabled,
                protocols[protocol.selected()], fieldValue(base), fieldValue(key), fieldValue(model));
        body.addView(action("测试连接", colors.card, colors.accent, () -> {
            Recognizer.Config config = current.get();
            if (!config.complete()) {
                result.setTextColor(colors.amber);
                result.setText("请先填写接口地址、API Key 和模型名称。");
                return;
            }
            if (testing[0] != null) {
                testing[0].cancel();
            }
            Recognizer.Call call = new Recognizer.Call();
            testing[0] = call;
            result.setTextColor(colors.muted);
            result.setText("正在连接 " + config.host() + "…");
            new Thread(() -> {
                String outcome;
                boolean ok;
                try {
                    String reply = Recognizer.test(config, call).trim();
                    outcome = "连接成功，模型回复：" + (reply.length() > 40 ? reply.substring(0, 40) + "…" : reply);
                    ok = true;
                } catch (IOException ex) {
                    outcome = "连接失败：" + ex.getMessage();
                    ok = false;
                }
                String text = outcome;
                boolean success = ok;
                runOnUiThread(() -> {
                    if (!call.cancelled()) {
                        result.setTextColor(success ? colors.accent : colors.amber);
                        result.setText(text);
                    }
                });
            }, "ai-test").start();
        }), new LinearLayout.LayoutParams(-1, dp(48)));
        gap(body, 8);
        body.addView(result);
        hint(body, "测试只检查地址、Key 和模型名称；识别图片还需要模型支持图片输入。");

        Supplier<String> state = () -> String.join("\u0001", Integer.toString(protocol.selected()),
                fieldValue(base), fieldValue(key), fieldValue(model));
        String initial = state.get();
        sheet.unsaved(() -> !state.get().equals(initial));
        sheet.leading("取消", sheet::cancel);
        sheet.trailing("保存", () -> {
            Recognizer.Config config = current.get();
            if (!config.baseUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                base.setError("需要以 https:// 开头");
                return false;
            }
            if (config.apiKey.isEmpty()) {
                key.setError("请填写 API Key");
                return false;
            }
            if (config.model.isEmpty()) {
                model.setError("请填写模型名称");
                return false;
            }
            Recognizer.save(this, config);
            toast(config.enabled ? "已保存，可在首页点「识别」" : "已保存");
            return true;
        });
        sheet.onDismiss(() -> {
            if (testing[0] != null) {
                testing[0].cancel();
            }
            render();
        });
        sheet.show();
    }

    // --- Rows -----------------------------------------------------------------------------------

    /** A row that opens something: title, an optional value on the end, and a chevron. */
    private View link(String title, String value, Runnable action) {
        return row(title, value, colors.muted, action);
    }

    /** A row whose value shows whether something is set up right, in the accent or as a warning. */
    private View status(String title, boolean ok, String value, Runnable action) {
        return row(title, value, ok ? colors.accent : colors.amber, action);
    }

    private View row(String title, String value, int valueColor, Runnable action) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(52));
        line.setPadding(dp(18), dp(10), dp(14), dp(10));
        line.addView(label(title, 15, colors.ink, false), new LinearLayout.LayoutParams(-2, -2));
        TextView text = label(value == null ? "" : value, 14, valueColor, false);
        text.setGravity(Gravity.END);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, -2, 1f);
        textParams.setMarginStart(dp(12));
        textParams.setMarginEnd(dp(6));
        line.addView(text, textParams);
        ImageView chevron = new ImageView(this);
        chevron.setImageDrawable(new Glyph(Glyph.FORWARD, colors.muted, dp(18)));
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.addView(chevron, new LinearLayout.LayoutParams(dp(18), dp(18)));
        line.setBackground(ripple(Color.TRANSPARENT, 0));
        line.setFocusable(true);
        line.setContentDescription(value == null ? title : title + "，" + value);
        line.setOnClickListener(view -> action.run());
        return line;
    }

    private View toggle(String title, boolean on, Consumer<Boolean> change) {
        CompoundButton toggle = check(title, on);
        toggle.setPadding(dp(18), 0, dp(14), 0);
        toggle.setOnCheckedChangeListener((button, checked) -> change.accept(checked));
        return toggle;
    }
}
