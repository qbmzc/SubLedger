package com.subledger.mobile;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Shared palette, view helpers, page scaffold and exchange-rate refresh for the app's screens. */
abstract class LedgerActivity extends Activity {
    /**
     * Colours for one appearance. Roles, not hues: {@code hero} is the strong surface behind
     * {@code onHero} text, {@code heroText} secondary text on it, {@code accent} the accent for text
     * and marks, {@code tint} a soft accent background, {@code amber} warnings and destructive
     * actions, {@code warn} a soft warning background (derived from {@code amber}), {@code raised}
     * a surface lifted above {@code line} (the selected segment), {@code scrim} the dimming behind
     * sheets.
     */
    static final class Palette {
        final int paper, card, line, ink, muted, accent, tint, amber, warn, hero, heroText, raised;
        final int onHero = 0xFFFFFFFF;
        final int ripple, scrim;
        final boolean dark;
        /** True when the colours come from the wallpaper (Android 12+). */
        final boolean dynamic;

        private Palette(boolean dark, boolean dynamic, int paper, int card, int line, int ink, int muted,
                        int accent, int tint, int amber, int hero, int heroText, int raised) {
            this.dark = dark;
            this.dynamic = dynamic;
            this.paper = paper;
            this.card = card;
            this.line = line;
            this.ink = ink;
            this.muted = muted;
            this.accent = accent;
            this.tint = tint;
            this.amber = amber;
            this.hero = hero;
            this.heroText = heroText;
            this.raised = raised;
            warn = mix(card, amber, dark ? 0.16f : 0.10f);
            ripple = (ink & 0x00FFFFFF) | 0x1F000000;
            scrim = dark ? 0x99000000 : 0x52000000;
        }

        private static final int AMBER_LIGHT = 0xFFB4471A, AMBER_DARK = 0xFFF0A066;

        /**
         * The app's own colours (cool slate neutrals, a slate hero and a blue accent), used before
         * Android 12 or when wallpaper colours are turned off. Every text role keeps ≥ 4.5:1 on
         * the surfaces it is drawn on.
         */
        static final Palette LIGHT = new Palette(false, false, 0xFFF5F6F8, 0xFFFFFFFF, 0xFFE3E6EC,
                0xFF161A22, 0xFF5C6472, 0xFF3355D1, 0xFFE9EEFC, AMBER_LIGHT, 0xFF1D2330, 0xFFB3BCCC,
                0xFFFFFFFF);
        static final Palette DARK = new Palette(true, false, 0xFF0D0F13, 0xFF181B21, 0xFF2A2E37,
                0xFFE8EAEF, 0xFF9AA2B0, 0xFF93A8FF, 0xFF222A42, AMBER_DARK, 0xFF2D3A6E, 0xFFC3CDF2,
                0xFF363B46);

        private static final String PREFS = "appearance";
        private static final String DYNAMIC = "dynamic";

        static Palette of(Context context) {
            int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            boolean dark = mode == Configuration.UI_MODE_NIGHT_YES;
            if (dynamicAvailable() && dynamicEnabled(context)) {
                return fromWallpaper(context, dark);
            }
            return dark ? DARK : LIGHT;
        }

        static boolean dynamicAvailable() {
            return Build.VERSION.SDK_INT >= 31;
        }

        static boolean dynamicEnabled(Context context) {
            return context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(DYNAMIC, true);
        }

        static void setDynamic(Context context, boolean enabled) {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
            prefs.edit().putBoolean(DYNAMIC, enabled).apply();
        }

        /**
         * Material You roles from the system's tonal palettes. Shade n of a palette is tone
         * 100 − n/10 (system_accent1_600 is tone 40); tones in between are mixed.
         */
        @TargetApi(31)
        private static Palette fromWallpaper(Context c, boolean dark) {
            if (dark) {
                return new Palette(true, true,
                        mix(c.getColor(android.R.color.system_neutral1_900), c.getColor(android.R.color.system_neutral1_1000), 0.45f),
                        mix(c.getColor(android.R.color.system_neutral1_900), c.getColor(android.R.color.system_neutral1_800), 0.35f),
                        c.getColor(android.R.color.system_neutral2_800),
                        c.getColor(android.R.color.system_neutral1_100),
                        c.getColor(android.R.color.system_neutral2_200),
                        c.getColor(android.R.color.system_accent1_200),
                        c.getColor(android.R.color.system_accent2_700),
                        AMBER_DARK,
                        c.getColor(android.R.color.system_accent1_700),
                        c.getColor(android.R.color.system_accent1_100),
                        c.getColor(android.R.color.system_neutral2_700));
            }
            return new Palette(false, true,
                    mix(c.getColor(android.R.color.system_neutral1_50), c.getColor(android.R.color.system_neutral1_10), 0.3f),
                    c.getColor(android.R.color.system_neutral1_10),
                    c.getColor(android.R.color.system_neutral2_100),
                    c.getColor(android.R.color.system_neutral1_900),
                    c.getColor(android.R.color.system_neutral2_700),
                    c.getColor(android.R.color.system_accent1_600),
                    c.getColor(android.R.color.system_accent2_100),
                    AMBER_LIGHT,
                    c.getColor(android.R.color.system_accent1_600),
                    c.getColor(android.R.color.system_accent1_100),
                    c.getColor(android.R.color.system_neutral1_0));
        }

        static int mix(int from, int to, float amount) {
            int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * amount);
            int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * amount);
            int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount);
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }
    }

    /** Follows the system dark theme and wallpaper; the activity is recreated when they change. */
    Palette colors = Palette.LIGHT;

    static final int PICK_ATTACHMENTS = 40;
    static final int EXPORT_MONTH = 41;
    static final int CAPTURE_ATTACHMENT = 42;
    /** Export waiting for the save dialog ("from/to/format" and the ticked record ids); survives recreation. */
    private String pendingExport;
    private ArrayList<String> pendingExportIds;
    /** Owner whose attachments are being picked; survives activity recreation. */
    private String pendingOwner;
    private AttachmentStrip pendingStrip;
    private final List<AttachmentStrip> strips = new ArrayList<>();
    /** System bars (and keyboard) around the window, px; updated as they change. */
    int insetLeft, insetTop, insetRight, insetBottom;

    @Override
    protected void onCreate(Bundle state) {
        colors = Palette.of(this);
        if (Palette.dynamicAvailable() && !colors.dynamic) {
            // Dialogs, pickers and the text cursor take the accent from the theme.
            getTheme().applyStyle(R.style.BrandColors, true);
        }
        super.onCreate(state);
        getWindow().setBackgroundDrawable(new ColorDrawable(colors.paper));
        edgeToEdge(getWindow(), colors.paper);
        if (state != null) {
            pendingOwner = state.getString("pendingOwner");
            pendingExport = state.getString("pendingExport");
            pendingExportIds = state.getStringArrayList("pendingExportIds");
        }
    }

    /** Lets the window draw behind the status and navigation bars; views pad themselves with the insets. */
    void edgeToEdge(Window window, int surface) {
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        // Android 10+ keeps 3-button navigation legible by itself; earlier versions get a veil.
        window.setNavigationBarColor(Build.VERSION.SDK_INT >= 29 ? Color.TRANSPARENT
                : (surface & 0x00FFFFFF) | 0xE6000000);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!colors.dark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    /** Left, top, right and bottom system-bar insets, then the keyboard height (0 when hidden). */
    static int[] bars(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            return new int[]{bars.left, bars.top, bars.right, bars.bottom, ime > bars.bottom ? ime : 0};
        }
        int stable = insets.getStableInsetBottom();
        int system = insets.getSystemWindowInsetBottom();
        return new int[]{insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), Math.min(stable, system), system > stable ? system : 0};
    }

    static WindowInsets consumed(WindowInsets insets) {
        return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : insets.consumeSystemWindowInsets();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pendingOwner", pendingOwner);
        state.putString("pendingExport", pendingExport);
        state.putStringArrayList("pendingExportIds", pendingExportIds);
    }

    @Override
    protected void onResume() {
        super.onResume();
        CloudSync.attach(this);
        shownRevision = ledgerStore().revision();
        if (Palette.dynamicAvailable() && colors.dynamic != Palette.dynamicEnabled(this)) {
            // Wallpaper colours were switched on the settings screen.
            recreate();
            return;
        }
        // Attachments may have been deleted or moved in the viewer.
        refreshStrips();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving a screen (or the app) is when edits are done; back up if anything changed.
        AutoBackup.runIfChanged(this);
        CloudSync.runIfDue(this, false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CloudSync.detach(this);
    }

    /** The ledger revision this screen was last known to show; see {@link #onSynced}. */
    private long shownRevision;

    /** Called on the UI thread when a sync ended, whether or not it brought changes. */
    void onSynced() {
        if (ledgerStore().revision() != shownRevision) {
            shownRevision = ledgerStore().revision();
            refreshStrips();
            onLedgerChanged();
        }
    }

    /** Rebuilds every attachment strip still on screen, e.g. after a file moved between records. */
    /** The visible strip of {@code ownerId}'s attachments, or null. */
    AttachmentStrip stripOf(String ownerId) {
        for (AttachmentStrip strip : strips) {
            if (strip.ownerId.equals(ownerId) && strip.isAttachedToWindow()) {
                return strip;
            }
        }
        return null;
    }

    void refreshStrips() {
        strips.removeIf(strip -> !strip.isAttachedToWindow());
        for (AttachmentStrip strip : new ArrayList<>(strips)) {
            strip.rebuild();
        }
    }

    void open(Class<?> screen) {
        startActivity(new Intent(this, screen));
    }

    /** Called on the UI thread after a change saved in the background, e.g. added attachments or a sync. */
    void onLedgerChanged() {
    }


    static String money(String code, BigDecimal value) {
        int digits = Math.max(0, Currency.getInstance(code).getDefaultFractionDigits());
        return code + " " + value.setScale(digits, RoundingMode.HALF_UP).toPlainString();
    }

    static String percent(BigDecimal part, BigDecimal whole) {
        if (whole.signum() == 0) {
            return "—";
        }
        BigDecimal value = part.multiply(BigDecimal.valueOf(100)).divide(whole, 0, RoundingMode.HALF_UP);
        return value.signum() == 0 && part.signum() > 0 ? "<1%" : value.toPlainString() + "%";
    }

    private RateStore rateStore;

    RateStore rateStore() {
        if (rateStore == null) {
            rateStore = new RateStore(this);
        }
        return rateStore;
    }

    /**
     * Downloads rates on a background thread. {@code after} runs on the UI thread once new rates
     * are stored. Quiet downloads report nothing on failure.
     */
    void downloadRates(boolean quiet, Runnable after) {
        RateStore store = rateStore();
        if (!quiet) {
            toast("正在更新汇率…");
        }
        new Thread(() -> {
            boolean updated;
            try {
                updated = store.download();
            } catch (Exception ex) {
                updated = false;
                if (!quiet) {
                    runOnUiThread(() -> toast("汇率更新失败，请检查网络后重试"));
                }
                return;
            }
            boolean changed = updated;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !changed) {
                    return;
                }
                if (!quiet) {
                    toast("汇率已更新");
                }
                after.run();
            });
        }, "rate-download").start();
    }

    /**
     * Refreshes rates in the background once they are older than {@link Rates#STALE_AFTER_MILLIS}.
     * Nothing is downloaded until the user has fetched rates at least once.
     */
    void refreshRatesIfStale(Ledger ledger, Runnable after) {
        Rates rates = rateStore().load();
        if (rates.stale(System.currentTimeMillis()) && Stats.converts(ledger, rates.base)) {
            downloadRates(true, after);
        }
    }

    private LedgerStore ledgerStore;

    LedgerStore ledgerStore() {
        if (ledgerStore == null) {
            ledgerStore = new LedgerStore(this);
        }
        return ledgerStore;
    }

    /**
     * Applies a change to the stored ledger, then refreshes reminders and the widget.
     * Shows the error and returns false when the change is rejected or cannot be saved.
     */
    boolean commit(Supplier<Ledger> change) {
        Ledger next;
        try {
            next = change.get();
            ledgerStore().save(next);
            shownRevision = ledgerStore().revision();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            toast(ex.getMessage());
            return false;
        }
        AttachmentStore.prune(this, next);
        RenewalReminder.refresh(this);
        return true;
    }

    /**
     * Subscription icon (continuous-corner tile), or a badge from {@code title} when the
     * subscription was deleted ({@code entry} null). Decorative: the title is always shown next to it.
     */
    ImageView iconView(Subscription entry, String title, int size) {
        ImageView view = new ImageView(this);
        view.setImageDrawable(IconDrawable.of(this, entry, title, dp(size), colors.line));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    /** Horizontal row of attachment thumbnails for one owner, ending with an add button. */
    final class AttachmentStrip extends HorizontalScrollView {
        private final String ownerId;
        private final LinearLayout tiles;

        AttachmentStrip(String ownerId) {
            super(LedgerActivity.this);
            this.ownerId = ownerId;
            tiles = row();
            addView(tiles);
            setHorizontalScrollBarEnabled(false);
            setClipToPadding(false);
            strips.add(this);
            rebuild();
        }

        void rebuild() {
            tiles.removeAllViews();
            List<Attachment> list = ledgerStore().load().attachmentsOf(ownerId);
            for (Attachment attachment : list) {
                tiles.addView(tile(attachment), tileParams());
            }
            if (list.size() < Ledger.MAX_ATTACHMENTS_PER_OWNER) {
                TextView add = action("添加", colors.line, colors.accent, () -> addAttachment(ownerId, this));
                add.setCompoundDrawablesRelativeWithIntrinsicBounds(null,
                        new Glyph(Glyph.PLUS, colors.accent, dp(22)), null, null);
                add.setTextSize(12);
                add.setContentDescription("添加截图或发票");
                tiles.addView(add, tileParams());
            }
        }

        private LinearLayout.LayoutParams tileParams() {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(76), dp(76));
            params.setMarginEnd(dp(8));
            return params;
        }

        private View tile(Attachment attachment) {
            View tile;
            Bitmap preview = attachment.isPdf() ? null : AttachmentStore.thumbnail(LedgerActivity.this, attachment, dp(76));
            if (preview != null) {
                ImageView image = new ImageView(LedgerActivity.this);
                image.setImageBitmap(preview);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackground(shape(colors.line, 16));
                image.setForeground(ripple(Color.TRANSPARENT, 16));
                image.setClipToOutline(true);
                tile = image;
            } else {
                TextView text = pill(attachment.isPdf() ? "PDF" : "无法预览", colors.tint, colors.accent);
                text.setTextSize(12);
                text.setBackground(ripple(colors.tint, 16));
                tile = text;
            }
            tile.setContentDescription(attachment.name);
            tile.setFocusable(true);
            tile.setOnClickListener(view -> openAttachment(attachment));
            tile.setOnLongClickListener(view -> {
                attachmentMenu(attachment);
                return true;
            });
            Motion.pressable(tile, 0.94f);
            return tile;
        }
    }

    void openAttachment(Attachment attachment) {
        startActivity(new Intent(this, AttachmentActivity.class).putExtra(AttachmentActivity.ID, attachment.id));
    }

    /** Long-press menu of an attachment tile. */
    private void attachmentMenu(Attachment attachment) {
        boolean movable = !moveTargets(ledgerStore().load(), attachment).isEmpty();
        List<String> items = new ArrayList<>();
        List<Runnable> handlers = new ArrayList<>();
        items.add("查看");
        handlers.add(() -> openAttachment(attachment));
        if (movable) {
            items.add("移到其他账期…");
            handlers.add(() -> moveAttachment(attachment, this::attachmentsChanged));
        }
        items.add("删除");
        handlers.add(() -> deleteAttachment(attachment, this::attachmentsChanged));
        menu(attachment.name, items.toArray(new String[0]), handlers.toArray(new Runnable[0]), items.size() - 1);
    }

    private void attachmentsChanged() {
        refreshStrips();
        onLedgerChanged();
    }

    /**
     * Records a subscription's or payment's file can move to: the subscription itself ("订阅资料")
     * and each of its billing periods. Empty for top-up files.
     */
    List<String[]> moveTargets(Ledger ledger, Attachment attachment) {
        List<String[]> targets = new ArrayList<>();
        Payment ownerPayment = ledger.payment(attachment.ownerId);
        String subscriptionId = ownerPayment != null ? ownerPayment.subscriptionId
                : ledger.subscription(attachment.ownerId) != null ? attachment.ownerId : null;
        if (subscriptionId == null) {
            return targets;
        }
        if (ledger.subscription(subscriptionId) != null && !subscriptionId.equals(attachment.ownerId)) {
            targets.add(new String[]{"订阅资料（不属于某一期）", subscriptionId});
        }
        for (Payment payment : ledger.paymentsOf(subscriptionId)) {
            if (!payment.id.equals(attachment.ownerId)) {
                targets.add(new String[]{payment.date + " 这一期 · " + money(payment.currency, payment.amount), payment.id});
            }
        }
        return targets;
    }

    void moveAttachment(Attachment attachment, Runnable after) {
        List<String[]> targets = moveTargets(ledgerStore().load(), attachment);
        String[] labels = new String[targets.size()];
        Runnable[] handlers = new Runnable[targets.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = targets.get(i)[0];
            String owner = targets.get(i)[1];
            String label = labels[i];
            handlers[i] = () -> {
                if (commit(() -> ledgerStore().load().moveAttachment(attachment.id, owner))) {
                    toast("已移到 " + label);
                    after.run();
                }
            };
        }
        menu("移到", labels, handlers, -1);
    }

    void deleteAttachment(Attachment attachment, Runnable after) {
        alert().setTitle("删除附件")
                .setMessage("确定删除“" + attachment.name + "”？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, button) -> {
                    if (commit(() -> ledgerStore().load().removeAttachment(attachment.id))) {
                        after.run();
                    }
                }).show();
    }

    // --- Export -----------------------------------------------------------------------------

    private static final String EXPORT_PREFS = "export", EXPORT_SKIPPED = "skipped", EXPORT_FORMAT = "format";
    /** Export formats: one PDF with or without the table in front, or the ZIP with the original files. */
    private static final String FORMAT_TABLE = "pdf-table", FORMAT_PDF = "pdf", FORMAT_ZIP = "zip";

    /** The export sheet from the menus, starting at the newest month with records. */
    void chooseMonthToExport() {
        exportSheet(null, null);
    }

    /**
     * 导出账单与发票: a range of months, then a checklist of its payments and top-ups, so only the
     * ones to hand in (e.g. to a reimbursement system) go into the PDF or ZIP; see {@link MonthlyReport}.
     * {@code preselected} ticks only those record ids (a filtered history); null ticks everything
     * except the subscriptions and wallets that had nothing ticked in the last such export.
     */
    void exportSheet(YearMonth month, Set<String> preselected) {
        Ledger ledger = ledgerStore().load();
        List<YearMonth> months = MonthlyReport.months(ledger);
        if (months.isEmpty()) {
            toast("还没有扣款或充值记录");
            return;
        }
        Rates rates = rateStore().load();
        Map<String, Integer> counts = ledger.attachmentCounts();
        Set<String> skipped = exportSkipped();
        YearMonth first = month != null ? month : months.get(0);
        YearMonth[] range = {first, first};
        // Ticked record ids. A record gets its default the first time it is shown; after that the
        // user's choice sticks while the range changes.
        Set<String> chosen = new HashSet<>();
        Set<String> seen = new HashSet<>();
        MonthlyReport[] shown = new MonthlyReport[1];

        Sheet sheet = sheet("导出账单与发票").detents(0.7f, 1f);
        LinearLayout body = sheet.body;
        LinearLayout rangeRow = row();
        rangeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView fromField = pickerField("");
        TextView toField = pickerField("");
        rangeRow.addView(fromField, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView until = label("至", 15, colors.muted, false);
        until.setPadding(dp(10), 0, dp(10), 0);
        rangeRow.addView(until);
        rangeRow.addView(toField, new LinearLayout.LayoutParams(0, -2, 1f));
        addField(body, "月份", rangeRow);
        String[] format = {getSharedPreferences(EXPORT_PREFS, MODE_PRIVATE).getString(EXPORT_FORMAT, FORMAT_TABLE)};
        CompoundButton table = check("首页放明细表", !FORMAT_PDF.equals(format[0]));
        TextView about = label("", 12, colors.muted, false);
        about.setPadding(dp(4), dp(6), dp(4), 0);
        Runnable[] summarizeAgain = new Runnable[1];
        Runnable formatChanged = () -> {
            boolean zip = FORMAT_ZIP.equals(format[0]);
            table.setVisibility(zip ? View.GONE : View.VISIBLE);
            about.setText(zip ? "明细表（CSV，可用 Excel 打开）和按「日期 名称 币种 金额」改好名的发票原文件。"
                    : "发票依次排进一个 PDF，可直接提交或打印。合并后发票自带的电子签名会失效，需要验签时请用压缩包。");
            if (summarizeAgain[0] != null) {
                summarizeAgain[0].run();
            }
        };
        addField(body, "格式", segmented(new String[]{"一个 PDF", "压缩包"}, FORMAT_ZIP.equals(format[0]) ? 1 : 0, which -> {
            format[0] = which == 1 ? FORMAT_ZIP : table.isChecked() ? FORMAT_TABLE : FORMAT_PDF;
            formatChanged.run();
        }));
        body.addView(table, new LinearLayout.LayoutParams(-1, -2));
        table.setOnCheckedChangeListener((button, on) -> {
            format[0] = on ? FORMAT_TABLE : FORMAT_PDF;
            formatChanged.run();
        });
        body.addView(about);
        formatChanged.run();
        gap(body, 16);
        TextView summary = label("", 15, colors.ink, true);
        summary.setPadding(dp(4), 0, dp(4), 0);
        body.addView(summary);
        TextView total = label("", 13, colors.muted, false);
        total.setPadding(dp(4), dp(2), dp(4), 0);
        body.addView(total);
        gap(body, 12);
        LinearLayout quick = row();
        body.addView(quick);
        LinearLayout list = column();
        body.addView(list);
        if (preselected == null) {
            hint(body, "这次一笔都没勾选的订阅和账户，下次导出时默认也不勾选。");
        }

        Runnable summarize = () -> {
            MonthlyReport report = new MonthlyReport(ledger, rates, range[0], range[1], chosen::contains);
            if (report.records() == 0) {
                summary.setText("未选择记录");
                total.setText("勾选要导出的扣款和充值");
                return;
            }
            String text = "已选 " + report.payments.size() + " 笔扣款";
            if (!report.topUps.isEmpty()) {
                text = (report.payments.isEmpty() ? "已选 " : text + "、") + report.topUps.size() + " 笔充值";
            }
            summary.setText(text + " · " + report.invoices() + " 个发票");
            String sum = report.payments.isEmpty() ? "充值不计入合计"
                    : "我承担合计 " + money(rates.base, report.total)
                    + (report.unconverted > 0 ? "（" + report.unconverted + " 笔缺少汇率未计入）" : "");
            int bare = 0;
            for (String id : recordIds(report)) {
                bare += counts.containsKey(id) ? 0 : 1;
            }
            total.setText(FORMAT_PDF.equals(format[0]) && bare > 0
                    ? sum + "\n" + bare + " 笔没有发票，不会出现在 PDF 里" : sum);
        };
        summarizeAgain[0] = summarize;
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            fromField.setText(MonthlyReport.label(range[0], range[0]));
            toField.setText(MonthlyReport.label(range[1], range[1]));
            MonthlyReport all = new MonthlyReport(ledger, rates, range[0], range[1], id -> true);
            shown[0] = all;
            list.removeAllViews();
            boolean several = !range[0].equals(range[1]);
            YearMonth current = null;
            LinearLayout group = null;
            int p = 0, t = 0;
            while (p < all.payments.size() || t < all.topUps.size()) {
                boolean payment = t >= all.topUps.size() || (p < all.payments.size()
                        && !all.payments.get(p).date.isAfter(all.topUps.get(t).date));
                LocalDate date = payment ? all.payments.get(p).date : all.topUps.get(t).date;
                if (group == null || !YearMonth.from(date).equals(current)) {
                    current = YearMonth.from(date);
                    if (several) {
                        gap(list, 14);
                        TextView caption = label(MonthlyReport.label(current, current), 13, colors.muted, true);
                        caption.setPadding(dp(4), 0, dp(4), dp(6));
                        list.addView(caption);
                    } else {
                        gap(list, 12);
                    }
                    group = group();
                    list.addView(group);
                }
                String day = String.format(Locale.ROOT, "%02d-%02d", date.getMonthValue(), date.getDayOfMonth());
                String id, owner, detail, value;
                View icon;
                if (payment) {
                    Payment entry = all.payments.get(p++);
                    id = entry.id;
                    owner = entry.subscriptionId;
                    icon = iconView(ledger.subscription(entry.subscriptionId), entry.title, 34);
                    BigDecimal mine = entry.mine(rates);
                    value = mine == null ? money(entry.costCurrency, entry.cost) : money(rates.base, mine);
                    detail = day + "  " + entry.title;
                } else {
                    TopUp entry = all.topUps.get(t++);
                    id = entry.id;
                    owner = entry.walletId;
                    Wallet wallet = ledger.wallet(entry.walletId);
                    String name = wallet == null ? "余额账户" : wallet.name;
                    icon = iconView(null, name, 34);
                    value = money(entry.currency, entry.amount);
                    detail = day + "  充值 · " + name;
                }
                if (seen.add(id) && (preselected != null ? preselected.contains(id) : !skipped.contains(owner))) {
                    chosen.add(id);
                }
                Integer files = counts.get(id);
                addRow(group, exportRow(icon, detail, files == null ? "无发票" : files + " 个发票", value,
                        chosen.contains(id), on -> {
                            if (on) {
                                chosen.add(id);
                            } else {
                                chosen.remove(id);
                            }
                            summarize.run();
                        }));
            }
            summarize.run();
        };

        String[] quickNames = {"全选", "全不选", "只选有发票的"};
        for (int i = 0; i < quickNames.length; i++) {
            int which = i;
            TextView button = action(quickNames[i], colors.card, colors.accent, () -> {
                for (String id : recordIds(shown[0])) {
                    boolean on = which == 0 || (which == 2 && counts.containsKey(id));
                    if (on) {
                        chosen.add(id);
                    } else {
                        chosen.remove(id);
                    }
                }
                render[0].run();
            });
            button.setTextSize(14);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), i == 2 ? 1.4f : 1f);
            if (i > 0) {
                params.setMarginStart(dp(8));
            }
            quick.addView(button, params);
        }

        String[] labels = new String[months.size()];
        for (int i = 0; i < labels.length; i++) {
            MonthlyReport report = new MonthlyReport(ledger, rates, months.get(i));
            labels[i] = report.label() + " · " + report.records() + " 笔 · " + report.invoices() + " 个发票";
        }
        fromField.setContentDescription("开始月份");
        toField.setContentDescription("结束月份");
        for (int end = 0; end < 2; end++) {
            int index = end;
            (end == 0 ? fromField : toField).setOnClickListener(view -> {
                Runnable[] handlers = new Runnable[months.size()];
                for (int i = 0; i < handlers.length; i++) {
                    YearMonth picked = months.get(i);
                    handlers[i] = () -> {
                        range[index] = picked;
                        // Keep the range in order: moving one end past the other moves both.
                        if (range[0].isAfter(range[1])) {
                            range[1 - index] = picked;
                        }
                        render[0].run();
                    };
                }
                menu(index == 0 ? "从哪个月" : "到哪个月", labels, handlers, -1);
            });
        }

        sheet.trailing("导出", () -> {
            MonthlyReport report = new MonthlyReport(ledger, rates, range[0], range[1], chosen::contains);
            if (report.records() == 0) {
                toast("请至少勾选一笔记录");
                return false;
            }
            if (FORMAT_PDF.equals(format[0]) && report.invoices() == 0) {
                toast("勾选的记录都没有发票，可以打开「首页放明细表」");
                return false;
            }
            if (preselected == null) {
                rememberExportChoice(shown[0], chosen);
            }
            getSharedPreferences(EXPORT_PREFS, MODE_PRIVATE).edit().putString(EXPORT_FORMAT, format[0]).apply();
            boolean zip = FORMAT_ZIP.equals(format[0]);
            pendingExport = report.from + "/" + report.to + "/" + format[0];
            pendingExportIds = recordIds(report);
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType(zip ? "application/zip" : Attachment.PDF)
                    .putExtra(Intent.EXTRA_TITLE, zip ? report.zipName()
                            : report.pdfName(FORMAT_TABLE.equals(format[0]))), EXPORT_MONTH);
            return true;
        });
        render[0].run();
        sheet.show();
    }

    private static ArrayList<String> recordIds(MonthlyReport report) {
        ArrayList<String> ids = new ArrayList<>();
        for (Payment payment : report.payments) {
            ids.add(payment.id);
        }
        for (TopUp topUp : report.topUps) {
            ids.add(topUp.id);
        }
        return ids;
    }

    /** Subscription and wallet ids that had nothing ticked in the last unfiltered export. */
    private Set<String> exportSkipped() {
        return new HashSet<>(getSharedPreferences(EXPORT_PREFS, MODE_PRIVATE)
                .getStringSet(EXPORT_SKIPPED, java.util.Collections.emptySet()));
    }

    /** Remembers which subscriptions and wallets were left out entirely, as next time's default. */
    private void rememberExportChoice(MonthlyReport all, Set<String> chosen) {
        Map<String, Boolean> any = new HashMap<>();
        for (Payment payment : all.payments) {
            any.merge(payment.subscriptionId, chosen.contains(payment.id), Boolean::logicalOr);
        }
        for (TopUp topUp : all.topUps) {
            any.merge(topUp.walletId, chosen.contains(topUp.id), Boolean::logicalOr);
        }
        Set<String> skipped = exportSkipped();
        for (Map.Entry<String, Boolean> owner : any.entrySet()) {
            if (owner.getValue()) {
                skipped.remove(owner.getKey());
            } else {
                skipped.add(owner.getKey());
            }
        }
        getSharedPreferences(EXPORT_PREFS, MODE_PRIVATE).edit().putStringSet(EXPORT_SKIPPED, skipped).apply();
    }

    /** One record in the export checklist; tapping the row ticks or unticks it. */
    private View exportRow(View icon, String title, String detail, String value, boolean on,
                           java.util.function.Consumer<Boolean> changed) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(60));
        line.setPadding(dp(14), dp(10), dp(16), dp(10));
        line.setBackground(ripple(Color.TRANSPARENT, 0));
        line.setFocusable(true);
        ImageView mark = new ImageView(this);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(dp(24), dp(24));
        markParams.setMarginEnd(dp(12));
        line.addView(mark, markParams);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(34), dp(34));
        iconParams.setMarginEnd(dp(12));
        line.addView(icon, iconParams);
        LinearLayout text = column();
        TextView name = label(title, 15, colors.ink, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(name);
        text.addView(label(detail, 12, colors.muted, false));
        line.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView amount = amount(value, 15, colors.ink);
        LinearLayout.LayoutParams amountParams = new LinearLayout.LayoutParams(-2, -2);
        amountParams.setMarginStart(dp(10));
        line.addView(amount, amountParams);
        boolean[] state = {on};
        mark.setImageDrawable(checkMark(on));
        line.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCheckable(true);
                info.setChecked(state[0]);
            }
        });
        line.setOnClickListener(view -> {
            state[0] = !state[0];
            mark.setImageDrawable(checkMark(state[0]));
            changed.accept(state[0]);
        });
        return line;
    }

    /** A round tick: filled with the accent when on, an outline when off. */
    Drawable checkMark(boolean on) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setSize(dp(24), dp(24));
        if (!on) {
            dot.setColor(Color.TRANSPARENT);
            dot.setStroke(dp(2), colors.muted);
            return dot;
        }
        dot.setColor(colors.accent);
        LayerDrawable layers = new LayerDrawable(new Drawable[]{dot, new Glyph(Glyph.CHECK, colors.card, dp(16))});
        layers.setLayerGravity(1, Gravity.CENTER);
        layers.setLayerSize(1, dp(16), dp(16));
        return layers;
    }

    private void finishExport(Uri uri) {
        String[] export = pendingExport.split("/");
        String format = export.length > 2 ? export[2] : FORMAT_ZIP;
        Set<String> ids = pendingExportIds == null ? null : new HashSet<>(pendingExportIds);
        MonthlyReport report = new MonthlyReport(ledgerStore().load(), rateStore().load(),
                YearMonth.parse(export[0]), YearMonth.parse(export[1]),
                ids == null ? id -> true : ids::contains);
        java.io.File folder = AttachmentStore.folder(this);
        new Thread(() -> {
            try (java.io.OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                if (stream == null) {
                    throw new IOException("无法打开文件");
                }
                if (FORMAT_ZIP.equals(format)) {
                    int files = report.write(stream, folder);
                    runOnUiThread(() -> toast("已导出" + report.label() + "：" + report.records() + " 笔记录、" + files + " 个发票"));
                    return;
                }
                PdfReport result = PdfReport.write(report, FORMAT_TABLE.equals(format), folder, stream);
                runOnUiThread(() -> {
                    if (result.skipped > 0 && !isFinishing() && !isDestroyed()) {
                        alert().setTitle("有 " + result.skipped + " 个发票没能放进 PDF")
                                .setMessage("文件缺失、损坏或需要密码。其余内容已导出；要提交这几张发票，请改用压缩包或单独提交。")
                                .setPositiveButton("知道了", null).show();
                    } else {
                        toast("已导出" + report.label() + (result.pages > 0 ? "，共 " + result.pages + " 页" : "的发票"));
                    }
                });
            } catch (PdfBook.Unreadable ex) {
                runOnUiThread(() -> toast(ex.getMessage()));
            } catch (IOException | RuntimeException ex) {
                runOnUiThread(() -> toast("导出失败，请检查文件位置和可用空间"));
            }
        }, "month-export").start();
    }

    /** Asks how to add files to {@code ownerId}: take a photo now, or pick images and PDFs. */
    void addAttachment(String ownerId, AttachmentStrip strip) {
        menu("添加票据", new String[]{"拍照", "从相册或文件选择"}, new Runnable[]{
                () -> {
                    pendingOwner = ownerId;
                    pendingStrip = strip;
                    if (!capture(CAPTURE_ATTACHMENT)) {
                        pendingOwner = null;
                        pendingStrip = null;
                    }
                },
                () -> pickAttachments(ownerId, strip)}, -1);
    }

    /**
     * Opens the camera app to take one photo into {@link CaptureProvider}; the result comes back to
     * {@code requestCode} (check it with {@link #captured}). False when there is no camera app.
     */
    boolean capture(int requestCode) {
        CaptureProvider.file(this).delete();
        Uri uri = CaptureProvider.uri();
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // The grant travels with the clip data, not with the extra.
        intent.setClipData(ClipData.newRawUri("", uri));
        try {
            startActivityForResult(intent, requestCode);
            return true;
        } catch (ActivityNotFoundException ex) {
            toast("没有找到相机应用");
            return false;
        }
    }

    /** True when the camera app returned a photo for {@link #capture}. */
    boolean captured(int resultCode) {
        java.io.File photo = CaptureProvider.file(this);
        return resultCode == RESULT_OK && photo.isFile() && photo.length() > 0;
    }

    /** Opens the system picker for images and PDFs to attach to {@code ownerId}. */
    void pickAttachments(String ownerId, AttachmentStrip strip) {
        pendingOwner = ownerId;
        pendingStrip = strip;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", Attachment.PDF})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK_ATTACHMENTS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == EXPORT_MONTH) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingExport != null) {
                finishExport(data.getData());
            }
            pendingExport = null;
            pendingExportIds = null;
            return;
        }
        if (requestCode == CAPTURE_ATTACHMENT) {
            String owner = pendingOwner;
            AttachmentStrip strip = pendingStrip;
            pendingOwner = null;
            pendingStrip = null;
            if (owner != null && captured(resultCode)) {
                attachFiles(java.util.Collections.singletonList(CaptureProvider.uri()), owner, strip);
            }
            return;
        }
        if (requestCode != PICK_ATTACHMENTS) {
            return;
        }
        String owner = pendingOwner;
        AttachmentStrip strip = pendingStrip;
        pendingOwner = null;
        pendingStrip = null;
        if (resultCode != RESULT_OK || data == null || owner == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        for (int i = 0; clip != null && i < clip.getItemCount(); i++) {
            uris.add(clip.getItemAt(i).getUri());
        }
        if (uris.isEmpty() && data.getData() != null) {
            uris.add(data.getData());
        }
        attachFiles(uris, owner, strip);
    }

    /**
     * Copies images or PDFs in on a background thread and attaches them to {@code owner};
     * {@code strip} (may be null) shows them afterwards.
     */
    void attachFiles(List<Uri> uris, String owner, AttachmentStrip strip) {
        toast("正在添加附件…");
        new Thread(() -> {
            List<Attachment> added = new ArrayList<>();
            for (Uri uri : uris) {
                try {
                    added.add(AttachmentStore.copyIn(this, uri, owner));
                } catch (IOException ex) {
                    // Counted below; other files are still added.
                }
            }
            int failed = uris.size() - added.size();
            runOnUiThread(() -> finishAttaching(added, failed, strip));
        }, "attachment-import").start();
    }

    private void finishAttaching(List<Attachment> added, int failed, AttachmentStrip strip) {
        if (added.isEmpty()) {
            toast("无法读取所选文件，只支持图片和 PDF（25 MB 以内）");
            return;
        }
        AttachmentStore.moveIn(this, added);
        if (!commit(() -> ledgerStore().load().addAttachments(added))) {
            AttachmentStore.prune(this, ledgerStore().load());
            return;
        }
        toast("已添加 " + added.size() + " 个附件" + (failed > 0 ? "，" + failed + " 个无法读取" : ""));
        if (strip != null && strip.isAttachedToWindow()) {
            strip.rebuild();
        } else {
            refreshStrips();
        }
        if (!isFinishing() && !isDestroyed()) {
            onLedgerChanged();
        }
    }

    /**
     * The 补记扣款 sheet: a hand-entered charge, which never changes a wallet balance.
     * {@code prefill} (null for the subscription's price) and {@code date} fill the form; {@code note}
     * (may be null) is shown under the amount; {@code saved} runs after the payment is stored.
     */
    void backfillSheet(List<Subscription> choices, int selected, LocalDate when, BigDecimal prefill, String note,
                       java.util.function.Consumer<Payment> saved) {
        String[] names = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            names[i] = choices.get(i).title;
        }
        Sheet sheet = sheet("补记扣款").detents(0.62f, 1f).expanded();
        LinearLayout fields = sheet.body;
        Spinner subscription = options(names, selected);
        addField(fields, "订阅", subscription);
        LocalDate[] date = {when};
        TextView dateButton = pickerField(date[0].toString());
        dateButton.setOnClickListener(view -> chooseDate(date[0], picked -> {
            date[0] = picked;
            dateButton.setText(picked.toString());
        }));
        addField(fields, "扣款日期", dateButton);
        EditText amount = input("账单金额", (prefill != null ? prefill : choices.get(selected).amount).toPlainString(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, 20);
        addField(fields, "账单金额", amount);
        TextView billCurrency = label("", 12, colors.muted, false);
        billCurrency.setPadding(dp(4), dp(4), dp(4), 0);
        fields.addView(billCurrency);
        if (note != null) {
            TextView noteView = label(note, 12, colors.amber, false);
            noteView.setPadding(dp(4), dp(4), dp(4), 0);
            fields.addView(noteView);
        }
        LinearLayout costRow = row();
        EditText cost = input("留空则自动计算", "",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, 20);
        costRow.addView(cost, new LinearLayout.LayoutParams(0, -2, 1f));
        EditText costCode = input("币种", rateStore().load().base,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 3);
        LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(dp(96), -2);
        codeParams.setMarginStart(dp(8));
        costRow.addView(costCode, codeParams);
        addField(fields, "实际花费（选填）", costRow);
        hint(fields, "补记不会改动余额账户。留空时按订阅的实际成本或当前汇率计算。");
        // The amount field shows the price of this subscription until another one is chosen.
        int[] shown = {selected};
        subscription.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position != shown[0]) {
                    amount.setText(choices.get(position).amount.toPlainString());
                    shown[0] = position;
                }
                billCurrency.setText("币种 " + choices.get(position).currency);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        sheet.leading("取消", sheet::cancel);
        sheet.trailing("保存", () -> {
            Subscription entry = choices.get(subscription.getSelectedItemPosition());
            BigDecimal bill = parseAmount(fieldValue(amount));
            if (bill == null) {
                amount.setError("请输入有效金额");
                return false;
            }
            Payment payment;
            try {
                BigDecimal costValue;
                String costCurrency;
                if (fieldValue(cost).isEmpty()) {
                    Subscription.Builder priced = entry.toBuilder();
                    priced.amount = bill;
                    Ledger.Money real = ledgerStore().load().costForManualPayment(priced.build(), rateStore().load());
                    costValue = real.amount;
                    costCurrency = real.currency;
                } else {
                    costValue = parseAmount(fieldValue(cost));
                    costCurrency = fieldValue(costCode).toUpperCase(Locale.ROOT);
                    if (costValue == null) {
                        cost.setError("请输入有效金额，或留空");
                        return false;
                    }
                }
                payment = new Payment(java.util.UUID.randomUUID().toString(), entry.id, entry.title, date[0],
                        bill, entry.currency, costValue, costCurrency, entry.splitWays, null, false);
            } catch (IllegalArgumentException ex) {
                toast("请检查金额的小数位和币种");
                return false;
            }
            if (!commit(() -> ledgerStore().load().addPayment(payment))) {
                return false;
            }
            saved.accept(payment);
            return true;
        });
        sheet.show();
    }

    /** Parses a non-negative decimal typed by the user (comma allowed), or returns null. */
    static BigDecimal parseAmount(String text) {
        String value = text.trim().replace(',', '.');
        return value.matches("[0-9]+(\\.[0-9]+)?") ? new BigDecimal(value) : null;
    }

    interface DateSelection {
        void select(LocalDate date);
    }

    void chooseDate(LocalDate date, DateSelection selection) {
        DatePickerDialog dialog = new DatePickerDialog(this,
                (view, year, month, day) -> selection.select(LocalDate.of(year, month + 1, day)),
                date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
        roundWindow(dialog);
        dialog.show();
    }

    /** AlertDialog builder whose dialogs use the palette's surface and continuous corners. */
    AlertDialog.Builder alert() {
        return new AlertDialog.Builder(this) {
            @Override
            public AlertDialog create() {
                AlertDialog dialog = super.create();
                roundWindow(dialog);
                return dialog;
            }
        };
    }

    private void roundWindow(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new InsetDrawable(new Squircle(colors.card, dp(28)), dp(16)));
            window.getDecorView().setClipToOutline(true);
        }
    }

    /** A new bottom sheet; fill {@link Sheet#body}, then call {@link Sheet#show()}. */
    Sheet sheet(String title) {
        return new Sheet(this, title);
    }

    /**
     * Action sheet: one row per item; choosing a row closes the sheet and runs its handler.
     * {@code destructive} is the index drawn as a warning, or −1.
     */
    Sheet menu(String title, String[] items, Runnable[] handlers, int destructive) {
        Sheet sheet = sheet(title).detents(0.5f, 1f);
        LinearLayout group = group();
        for (int i = 0; i < items.length; i++) {
            Runnable handler = handlers[i];
            TextView row = label(items[i], 16, i == destructive ? colors.amber : colors.ink, false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(dp(52));
            row.setPadding(dp(18), dp(10), dp(18), dp(10));
            row.setBackground(ripple(Color.TRANSPARENT, 0));
            row.setFocusable(true);
            row.setOnClickListener(view -> {
                sheet.dismiss();
                handler.run();
            });
            addRow(group, row);
        }
        sheet.body.addView(group);
        return sheet.show();
    }

    /** Card whose rows are separated by hairlines, like an iOS grouped table. */
    LinearLayout group() {
        LinearLayout group = column();
        group.setBackground(shape(colors.card, 22));
        group.setClipToOutline(true);
        return group;
    }

    void addRow(LinearLayout group, View row) {
        if (group.getChildCount() > 0) {
            View hairline = new View(this);
            hairline.setBackgroundColor(colors.line);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2));
            params.setMarginStart(dp(18));
            group.addView(hairline, params);
        }
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Label on the start, value on the end: one line of facts in a {@link #group()}. */
    View factRow(String name, String value, int valueColor) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(48));
        line.setPadding(dp(18), dp(10), dp(18), dp(10));
        line.addView(label(name, 15, colors.muted, false), new LinearLayout.LayoutParams(-2, -2));
        TextView text = label(value, 15, valueColor, false);
        text.setGravity(Gravity.END);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
        params.setMarginStart(dp(16));
        line.addView(text, params);
        return line;
    }

    // --- Updates ----------------------------------------------------------------------------

    /** A release found while a sheet or dialog had focus; shown once the screen is in front again. */
    private Updater.Release pendingUpdate;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && pendingUpdate != null) {
            Updater.Release release = pendingUpdate;
            pendingUpdate = null;
            showUpdate(release);
        }
    }

    /** Looks for a newer release: at most daily and quietly from onResume, or on demand. */
    void checkForUpdate(boolean manual) {
        if (!manual && !Updater.due(this)) {
            return;
        }
        if (manual) {
            toast("正在检查更新…");
        }
        if (!Updater.begin()) {
            return;
        }
        Context app = getApplicationContext();
        new Thread(() -> {
            Updater.Release release = null;
            String error = null;
            try {
                release = Updater.latest();
                Updater.markChecked(app);
            } catch (IOException ex) {
                error = networkError(ex);
            } finally {
                Updater.done();
            }
            Updater.Release found = release;
            String failure = error;
            runOnUiThread(() -> updateChecked(found, failure, manual));
        }).start();
    }

    private void updateChecked(Updater.Release release, String error, boolean manual) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (error != null) {
            if (manual) {
                toast("检查更新失败：" + error);
            }
            return;
        }
        String current = Updater.installedVersion(this);
        if (release == null || !Updater.newer(release.version, current)) {
            if (manual) {
                toast("已是最新版本 " + current);
            }
            return;
        }
        if (!manual && release.tag.equals(Updater.skipped(this))) {
            return;
        }
        // Wait for open sheets and dialogs to close rather than stacking on top of them.
        if (hasWindowFocus()) {
            showUpdate(release);
        } else {
            pendingUpdate = release;
        }
    }

    private void showUpdate(Updater.Release release) {
        Sheet sheet = sheet("软件更新").detents(0.6f, 1f);
        LinearLayout body = sheet.body;
        body.addView(heading(label("订阅账本 " + release.version, 24, colors.ink, true)));
        gap(body, 4);
        body.addView(label("当前版本 " + Updater.installedVersion(this)
                + (release.size > 0 ? " · 大小 " + fileSize(release.size) : ""), 14, colors.muted, false));
        String notes = Updater.plainNotes(release.notes);
        if (!notes.isEmpty()) {
            gap(body, 16);
            LinearLayout card = panel(colors.card, 22);
            card.addView(label("更新内容", 13, colors.accent, true));
            gap(card, 6);
            TextView text = label(notes, 15, colors.ink, false);
            text.setLineSpacing(dp(4), 1f);
            card.addView(text);
            body.addView(card);
        }
        gap(body, 18);
        ProgressBar bar = progressBar();
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(-1, dp(6));
        barParams.bottomMargin = dp(14);
        body.addView(bar, barParams);
        TextView install = action("下载并安装", colors.hero, colors.onHero, null);
        install.setOnClickListener(view -> downloadUpdate(release, sheet, install, bar));
        body.addView(install, new LinearLayout.LayoutParams(-1, dp(52)));
        gap(body, 10);
        body.addView(action("跳过这个版本", colors.card, colors.accent, () -> {
            Updater.skip(this, release.tag);
            sheet.dismiss();
        }), new LinearLayout.LayoutParams(-1, dp(52)));
        gap(body, 8);
        body.addView(label("跳过后不再自动提醒这个版本，仍可在设置里手动检查。安装前 Android 会请你确认。",
                13, colors.muted, false));
        sheet.show();
    }

    private void downloadUpdate(Updater.Release release, Sheet sheet, TextView button, ProgressBar bar) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            alert().setTitle("允许安装更新")
                    .setMessage("需要在系统设置里允许「订阅账本」安装应用。开启后返回这里，再点一次「下载并安装」。")
                    .setPositiveButton("去设置", (dialog, which) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            android.net.Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        if (!Updater.begin()) {
            toast("正在检查更新，请稍后再试");
            return;
        }
        button.setEnabled(false);
        button.setAlpha(0.6f);
        button.setText("正在下载…");
        bar.setProgress(0);
        bar.setVisibility(View.VISIBLE);
        Context app = getApplicationContext();
        new Thread(() -> {
            String error = null;
            try {
                Updater.install(app, release, (done, total) -> {
                    if (total > 0) {
                        int permille = (int) (done * 1000 / total);
                        runOnUiThread(() -> bar.setProgress(permille));
                    }
                });
            } catch (IOException ex) {
                error = networkError(ex);
            } catch (RuntimeException ex) {
                // PackageInstaller refused the session (e.g. a SecurityException).
                error = "无法开始安装";
            } finally {
                Updater.done();
            }
            String failure = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (failure == null) {
                    // Android shows its confirm screen next; UpdateStatus reports the outcome.
                    sheet.dismiss();
                    return;
                }
                button.setEnabled(true);
                button.setAlpha(1f);
                button.setText("重试");
                bar.setVisibility(View.GONE);
                toast("更新失败：" + failure);
            });
        }).start();
    }

    private ProgressBar progressBar() {
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(false);
        bar.setMax(1000);
        LayerDrawable track = new LayerDrawable(new Drawable[]{shape(colors.line, 3),
                new ClipDrawable(shape(colors.accent, 3), Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        bar.setProgressDrawable(track);
        return bar;
    }

    /** Our own IOExceptions carry Chinese messages; the platform's network ones do not. */
    private static String networkError(IOException ex) {
        return ex.getClass() == IOException.class && ex.getMessage() != null
                ? ex.getMessage() : "网络不可用，请稍后再试";
    }

    static String fileSize(long bytes) {
        return bytes < 1024 * 1024
                ? Math.max(1, Math.round(bytes / 1024.0)) + " KB"
                : String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }


    // --- Pages and adaptive layout ----------------------------------------------------------

    /** Window width in dp: below 600 is compact (phone), 600–839 medium, 840 and up expanded. */
    int widthDp() {
        return getResources().getConfiguration().screenWidthDp;
    }

    boolean medium() {
        return widthDp() >= 600;
    }

    boolean expanded() {
        return widthDp() >= 840;
    }

    /** Side margin of the content, dp. */
    int margin() {
        return expanded() ? 32 : medium() ? 24 : 16;
    }

    /** Width available to a page's content, dp. */
    int contentWidthDp(int maxWidthDp) {
        float density = getResources().getDisplayMetrics().density;
        int insets = Math.round((insetLeft + insetRight) / density);
        return Math.min(widthDp() - insets - 2 * margin(), maxWidthDp);
    }

    /** Columns of at least {@code minCellDp} that fit in {@code availableDp}. */
    static int columns(int availableDp, int minCellDp, int gapDp) {
        return Math.max(1, (availableDp + gapDp) / (minCellDp + gapDp));
    }

    /** Lays {@code cells} out in rows of {@code columns} equal cells; cells in a row share its height. */
    void grid(LinearLayout parent, List<View> cells, int columns, int gapDp) {
        for (int start = 0; start < cells.size(); start += columns) {
            if (start > 0) {
                gap(parent, gapDp);
            }
            LinearLayout line = row();
            for (int i = 0; i < columns; i++) {
                int index = start + i;
                View cell = index < cells.size() ? cells.get(index) : new View(this);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1f);
                if (i > 0) {
                    params.setMarginStart(dp(gapDp));
                }
                line.addView(cell, params);
            }
            parent.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    /** Column that never grows wider than {@code maxWidth} px plus its padding; centre it in its parent. */
    static final class Bounded extends LinearLayout {
        private final int maxWidth;

        Bounded(Context context, int maxWidth) {
            super(context);
            this.maxWidth = maxWidth;
            setOrientation(VERTICAL);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int cap = maxWidth + getPaddingLeft() + getPaddingRight();
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(widthSpec) > cap) {
                widthSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.EXACTLY);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    /**
     * A screen drawn edge to edge: content scrolls under a pinned bar. With a large title the bar
     * starts clear and shows a compact title once the large one scrolls away; with a side pane
     * (expanded windows) the bar keeps its title and two columns scroll on their own.
     */
    final class Page {
        static final int BAR_DP = 60;
        final FrameLayout root;
        final ScrollView scroll;
        final LinearLayout content;
        final LinearLayout actions;
        final FrameLayout bar;
        /** Second column on the start side, or null. */
        final ScrollView sideScroll;
        final LinearLayout side;
        private final int sideWidth;
        private final View hairline;
        private final TextView compactTitle;
        private final Drawable barFill;
        private TextView largeTitle;
        private TextView fab;
        private String fabLabel;
        private boolean fabCollapsed, compactShown;
        private int lastScroll;

        Page(String title, boolean back, boolean large, int maxWidthDp, int sideWidthDp) {
            root = new FrameLayout(LedgerActivity.this);
            root.setBackgroundColor(colors.paper);
            sideWidth = dp(sideWidthDp);

            scroll = new ScrollView(LedgerActivity.this);
            scroll.setFillViewport(true);
            scroll.setClipToPadding(false);
            scroll.setId(View.generateViewId());
            FrameLayout center = new FrameLayout(LedgerActivity.this);
            content = new Bounded(LedgerActivity.this, dp(maxWidthDp));
            center.addView(content, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
            scroll.addView(center, new FrameLayout.LayoutParams(-1, -2));
            FrameLayout.LayoutParams scrollParams = new FrameLayout.LayoutParams(-1, -1);
            scrollParams.setMarginStart(sideWidth);
            root.addView(scroll, scrollParams);

            if (sideWidthDp > 0) {
                sideScroll = new ScrollView(LedgerActivity.this);
                sideScroll.setClipToPadding(false);
                side = column();
                sideScroll.addView(side);
                root.addView(sideScroll, new FrameLayout.LayoutParams(sideWidth, -1, Gravity.START));
                sideScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> lift());
            } else {
                sideScroll = null;
                side = null;
            }

            bar = new FrameLayout(LedgerActivity.this);
            barFill = new ColorDrawable(colors.paper);
            barFill.setAlpha(0);
            bar.setBackground(barFill);
            hairline = new View(LedgerActivity.this);
            hairline.setBackgroundColor(colors.line);
            hairline.setAlpha(0f);
            bar.addView(hairline, new FrameLayout.LayoutParams(-1, Math.max(1, dp(1) / 2), Gravity.BOTTOM));
            if (back) {
                ImageView button = new ImageView(LedgerActivity.this);
                button.setImageDrawable(new Glyph(Glyph.BACK, colors.ink, dp(22)));
                button.setScaleType(ImageView.ScaleType.CENTER);
                button.setBackground(ripple(colors.card, 22));
                button.setContentDescription("返回");
                button.setOnClickListener(view -> finish());
                Motion.pressable(button, 0.9f);
                bar.addView(button, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START | Gravity.CENTER_VERTICAL));
            }
            compactTitle = label(title, 17, colors.ink, true);
            compactTitle.setSingleLine(true);
            compactTitle.setEllipsize(TextUtils.TruncateAt.END);
            compactTitle.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
            if (sideWidthDp > 0) {
                // Desktop: the title sits at the start, over the side pane.
                titleParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
                titleParams.setMarginStart(dp(back ? 56 : 8));
                compactTitle.setTextSize(22);
            } else {
                titleParams.leftMargin = dp(112);
                titleParams.rightMargin = dp(112);
            }
            bar.addView(compactTitle, titleParams);
            compactTitle.setAlpha(large && sideWidthDp == 0 ? 0f : 1f);
            compactShown = compactTitle.getAlpha() > 0;
            actions = row();
            actions.setGravity(Gravity.CENTER_VERTICAL);
            bar.addView(actions, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL));
            root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

            if (large && sideWidthDp == 0) {
                largeTitle = heading(label(title, 32, colors.ink, true));
                content.addView(largeTitle);
                gap(content, 14);
            }
            scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
                lift();
                updateFab(y);
            });
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                int[] bars = bars(insets);
                insetLeft = bars[0];
                insetTop = bars[1];
                insetRight = bars[2];
                insetBottom = Math.max(bars[3], bars[4]);
                applyInsets();
                return consumed(insets);
            });
            applyInsets();
        }

        /** Pill-shaped bar button, e.g. 统计 or ＋ 新建. */
        TextView action(String label, boolean strong, Runnable work) {
            TextView button = LedgerActivity.this.action(label, strong ? colors.hero : colors.card,
                    strong ? colors.onHero : colors.accent, work);
            button.setBackground(ripple(strong ? colors.hero : colors.card, 22));
            button.setPadding(dp(16), 0, dp(16), 0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(40));
            params.setMarginStart(dp(8));
            actions.addView(button, params);
            return button;
        }

        /** Extended floating button at the bottom end; it shrinks to its icon while scrolling down. */
        TextView fab(String label, Runnable work) {
            fabLabel = label;
            fab = LedgerActivity.this.action(label, colors.hero, colors.onHero, work);
            fab.setBackground(ripple(colors.hero, 20));
            fab.setCompoundDrawablesRelativeWithIntrinsicBounds(new Glyph(Glyph.PLUS, colors.onHero, dp(24)), null, null, null);
            fab.setCompoundDrawablePadding(dp(8));
            fab.setPadding(dp(16), 0, dp(20), 0);
            fab.setTextSize(16);
            fab.setElevation(dp(6));
            fab.setContentDescription(label);
            Motion.pressable(fab, 0.94f);
            root.addView(fab, new FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM | Gravity.END));
            applyInsets();
            return fab;
        }

        private void updateFab(int y) {
            if (fab == null) {
                return;
            }
            boolean collapse = y > lastScroll + dp(6) && y > dp(48);
            boolean expand = y < lastScroll - dp(6) || y < dp(24);
            if (Math.abs(y - lastScroll) > dp(6) || y < dp(24)) {
                lastScroll = y;
            }
            if ((collapse && !fabCollapsed) || (expand && fabCollapsed)) {
                fabCollapsed = collapse;
                TransitionManager.beginDelayedTransition(root, new ChangeBounds()
                        .setDuration(260).setInterpolator(Motion.EMPHASIZED).addTarget(fab));
                fab.setText(fabCollapsed ? "" : fabLabel);
                fab.setCompoundDrawablePadding(fabCollapsed ? 0 : dp(8));
                fab.setPadding(dp(16), 0, fabCollapsed ? dp(16) : dp(20), 0);
            }
        }

        /** The bar turns opaque, with a hairline, once anything has scrolled under it. */
        private void lift() {
            int y = Math.max(scroll.getScrollY(), sideScroll == null ? 0 : sideScroll.getScrollY());
            float amount = Math.min(1f, y / (float) dp(12));
            barFill.setAlpha(Math.round(255 * amount));
            hairline.setAlpha(amount);
            if (largeTitle != null) {
                boolean show = largeTitle.getBottom() > 0 && y > largeTitle.getBottom() - bar.getHeight();
                if (show != compactShown) {
                    compactShown = show;
                    compactTitle.animate().alpha(show ? 1f : 0f).setDuration(160).start();
                }
            }
        }

        void applyInsets() {
            int edge = dp(margin());
            int barHeight = insetTop + dp(BAR_DP);
            bar.getLayoutParams().height = barHeight;
            bar.setPadding(insetLeft + dp(12), insetTop, insetRight + dp(12), 0);
            int bottom = insetBottom + dp(fab == null ? 32 : 104);
            if (sideScroll != null) {
                sideScroll.getLayoutParams().width = sideWidth + insetLeft;
                side.setPadding(insetLeft + edge, barHeight + dp(4), dp(8), bottom);
                ((FrameLayout.LayoutParams) scroll.getLayoutParams()).setMarginStart(sideWidth + insetLeft);
                content.setPadding(dp(16), barHeight + dp(4), edge + insetRight, bottom);
            } else {
                content.setPadding(edge + insetLeft, barHeight + dp(4), edge + insetRight, bottom);
            }
            if (fab != null) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) fab.getLayoutParams();
                params.setMargins(0, 0, dp(16) + insetRight, dp(16) + insetBottom);
                params.setMarginEnd(dp(16) + insetRight);
                fab.setLayoutParams(params);
            }
            root.requestLayout();
        }

        /** Shows the page, keeping the scroll position of the page it replaces. */
        void show(int scrollY) {
            setContentView(root);
            root.requestApplyInsets();
            ScrollView view = scroll;
            view.post(() -> {
                view.scrollTo(0, scrollY);
                lastScroll = view.getScrollY();
                lift();
            });
        }
    }

    private ScrollView screenScroll;

    /**
     * Replaces the content with a sub-page that has a back button and a large title, keeping the
     * scroll position across re-renders. Returns the column to fill.
     */
    LinearLayout screen(String title, View headerAction) {
        return screen(title, headerAction, 840);
    }

    LinearLayout screen(String title, View headerAction, int maxWidthDp) {
        return page(title, headerAction, maxWidthDp).content;
    }

    Page page(String title, View headerAction, int maxWidthDp) {
        int scrollY = screenScroll == null ? 0 : screenScroll.getScrollY();
        Page page = new Page(title, true, true, maxWidthDp, 0);
        if (headerAction != null) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(40));
            headerAction.setPadding(dp(16), 0, dp(16), 0);
            page.actions.addView(headerAction, params);
        }
        screenScroll = page.scroll;
        page.show(scrollY);
        return page;
    }

    void section(LinearLayout root, String title) {
        if (root.getChildCount() > 0) {
            gap(root, 26);
        }
        root.addView(heading(label(title, 20, colors.ink, true)));
        gap(root, 10);
    }

    // --- Controls -------------------------------------------------------------------------

    static String fieldValue(EditText field) {
        return field.getText().toString().trim();
    }

    void addField(LinearLayout parent, String title, View field) {
        gap(parent, 12);
        if (field.getId() == View.NO_ID) {
            field.setId(View.generateViewId());
        }
        TextView caption = label(title, 13, colors.muted, true);
        caption.setLabelFor(field.getId());
        caption.setPadding(dp(4), 0, dp(4), 0);
        parent.addView(caption);
        gap(parent, 6);
        parent.addView(field, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Small explanatory text under a field. */
    void hint(LinearLayout parent, String text) {
        gap(parent, 4);
        TextView hint = label(text, 12, colors.muted, false);
        hint.setPadding(dp(4), 0, dp(4), 0);
        parent.addView(hint);
    }

    EditText input(String hint, String value, int type, int maxLength) {
        EditText field = new EditText(this);
        styleInput(field, hint, value, type, maxLength);
        return field;
    }

    /** Text input that offers {@code suggestions} in a drop-down. */
    AutoCompleteTextView suggestInput(String hint, String value, List<String> suggestions, int maxLength) {
        AutoCompleteTextView field = new AutoCompleteTextView(this);
        styleInput(field, hint, value, InputType.TYPE_CLASS_TEXT, maxLength);
        field.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, suggestions));
        field.setDropDownBackgroundDrawable(new Squircle(colors.card, dp(16)));
        field.setThreshold(1);
        field.setOnClickListener(view -> field.showDropDown());
        return field;
    }

    /** On/off switch with its label on the start, like a settings row. */
    CompoundButton check(String text, boolean checked) {
        Switch toggle = new Switch(this);
        toggle.setText(text);
        toggle.setTextColor(colors.ink);
        toggle.setTextSize(15);
        toggle.setChecked(checked);
        toggle.setMinHeight(dp(52));
        toggle.setSwitchPadding(dp(16));
        int inset = dp(4);
        StateListDrawable track = new StateListDrawable();
        track.addState(new int[]{android.R.attr.state_checked},
                new Squircle(colors.accent, dp(16)).padding(inset, 0, inset, 0));
        track.addState(new int[0], new Squircle(colors.line, dp(16)).stroke(colors.muted, dp(2))
                .padding(inset, 0, inset, 0));
        track.setEnterFadeDuration(150);
        track.setExitFadeDuration(150);
        StateListDrawable thumb = new StateListDrawable();
        thumb.addState(new int[]{android.R.attr.state_checked}, knob(colors.card));
        thumb.addState(new int[0], knob(colors.muted));
        thumb.setEnterFadeDuration(150);
        thumb.setExitFadeDuration(150);
        toggle.setTrackDrawable(track);
        toggle.setThumbDrawable(thumb);
        toggle.setTrackTintList(null);
        toggle.setThumbTintList(null);
        toggle.setBackground(null);
        return toggle;
    }

    private Drawable knob(int color) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        dot.setSize(dp(24), dp(24));
        return new InsetDrawable(dot, 0, dp(4), 0, dp(4));
    }

    /** Segmented control for a few fixed choices; see {@link Segmented}. */
    Segmented segmented(String[] items, int selected, Segmented.Listener listener) {
        return new Segmented(this, colors, items, selected, listener);
    }

    /** Field-styled button that opens a picker, e.g. a date. */
    TextView pickerField(String value) {
        TextView field = label(value, 16, colors.ink, false);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setMinHeight(dp(52));
        field.setPadding(dp(14), 0, dp(14), 0);
        LayerDrawable background = new LayerDrawable(new Drawable[]{
                ripple(colors.card, 14), new Glyph(Glyph.DOWN, colors.muted, dp(20))});
        background.setLayerGravity(1, Gravity.END | Gravity.CENTER_VERTICAL);
        background.setLayerSize(1, dp(20), dp(20));
        background.setLayerInsetEnd(1, dp(14));
        field.setBackground(background);
        field.setFocusable(true);
        field.setClickable(true);
        return field;
    }

    private void styleInput(EditText field, String hint, String value, int type, int maxLength) {
        field.setTextColor(colors.ink);
        field.setHintTextColor(colors.muted);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},
                new Squircle(colors.card, dp(14)).stroke(colors.accent, dp(2)));
        background.addState(new int[0], new Squircle(colors.card, dp(14)));
        background.setEnterFadeDuration(120);
        background.setExitFadeDuration(120);
        field.setBackground(background);
        field.setMinHeight(dp(52));
        field.setPadding(dp(14), dp(10), dp(14), dp(10));
        field.setTextSize(16);
        field.setInputType(type);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        field.setHint(hint);
        field.setText(value);
    }

    Spinner options(String[] items, int selected) {
        Spinner spinner = new Spinner(this, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextColor(colors.ink);
                view.setTextSize(16);
                return view;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getDropDownView(position, convertView, parent);
                view.setTextColor(colors.ink);
                view.setBackground(ripple(Color.TRANSPARENT, 0));
                return view;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        LayerDrawable background = new LayerDrawable(new Drawable[]{
                ripple(colors.card, 14), new Glyph(Glyph.DOWN, colors.muted, dp(20))});
        background.setLayerGravity(1, Gravity.END | Gravity.CENTER_VERTICAL);
        background.setLayerSize(1, dp(20), dp(20));
        background.setLayerInsetEnd(1, dp(14));
        spinner.setBackground(background);
        spinner.setPopupBackgroundDrawable(new Squircle(colors.card, dp(16)));
        spinner.setMinimumHeight(dp(52));
        spinner.setPadding(dp(4), 0, dp(40), 0);
        return spinner;
    }

    static final Typeface BOLD = Typeface.DEFAULT_BOLD;

    /** Marks a title for screen readers' heading navigation (Android 9+). */
    static TextView heading(TextView text) {
        if (Build.VERSION.SDK_INT >= 28) {
            text.setAccessibilityHeading(true);
        }
        return text;
    }

    TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) {
            text.setTypeface(BOLD);
        }
        return text;
    }

    /** Money in tabular figures, so amounts line up. */
    TextView amount(String value, int size, int color) {
        TextView text = label(value, size, color, true);
        text.setFontFeatureSettings("tnum");
        return text;
    }

    TextView pill(String value, int background, int foreground) {
        TextView text = label(value, 14, foreground, true);
        text.setBackground(shape(background, 14));
        text.setGravity(Gravity.CENTER);
        return text;
    }

    TextView action(String value, int background, int foreground, Runnable work) {
        android.widget.Button button = new android.widget.Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextColor(foreground);
        button.setTextSize(15);
        button.setTypeface(BOLD);
        button.setBackground(ripple(background, 16));
        Motion.pressable(button, 0.96f);
        button.setMinHeight(dp(46));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10), dp(5), dp(10), dp(5));
        if (work != null) {
            button.setOnClickListener(view -> work.run());
        }
        return button;
    }

    LinearLayout panel(int background, int radius) {
        LinearLayout layout = column();
        layout.setBackground(shape(background, radius));
        layout.setPadding(dp(18), dp(16), dp(18), dp(16));
        return layout;
    }

    /** Makes a card tappable: ripple in its shape, press-to-shrink and a click handler. */
    void tappable(View view, int background, int radius, Runnable work) {
        view.setBackground(ripple(background, radius));
        view.setFocusable(true);
        view.setOnClickListener(clicked -> work.run());
        Motion.pressable(view, 0.98f);
    }

    /** Continuous-corner fill; {@code radius} in dp. */
    Squircle shape(int color, int radius) {
        return new Squircle(color, dp(radius));
    }

    /** Ripple confined to a continuous-corner shape; {@code color} may be transparent. */
    RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(colors.ripple), shape(color, radius),
                shape(0xFFFFFFFF, radius));
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return layout;
    }

    LinearLayout row() {
        return new LinearLayout(this);
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), new ViewGroup.LayoutParams(1, dp(height)));
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
