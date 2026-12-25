package com.subledger.mobile;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.RectF;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.AutoCompleteTextView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

public final class MainActivity extends LedgerActivity {
    private static final int NOTIFICATIONS = 12;
    private static final int PICK_ICON = 13;
    private static final int SCAN_PICK = 15;
    private static final int SCAN_CAPTURE = 16;
    /** Whether the bar shows 识别; it follows the setting when coming back from the settings screen. */
    private boolean scanShown;
    private static final String[] FILTERS = {"进行中", "近 30 天", "已停止"};
    /** The editor's period choices: these presets, then 自定义 (a count of {@link #CUSTOM_CYCLES}). */
    private static final Subscription.Cycle[] PRESET_CYCLES = {Subscription.Cycle.WEEKLY,
            Subscription.Cycle.MONTHLY, Subscription.Cycle.QUARTERLY, Subscription.Cycle.HALF_YEARLY,
            Subscription.Cycle.YEARLY};
    private static final String[] CYCLE_CHOICES = {"每周", "每月", "每季", "半年", "每年", "自定义"};
    private static final Subscription.Cycle[] CUSTOM_CYCLES = {Subscription.Cycle.DAILY,
            Subscription.Cycle.WEEKLY, Subscription.Cycle.MONTHLY, Subscription.Cycle.YEARLY};
    private static final String[] CUSTOM_UNITS = {"天", "周", "个月", "年"};
    private static final String[] CATEGORIES = {"AI", "影音", "音乐", "云存储", "工具", "游戏", "学习", "办公", "其他"};
    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA);
    /** Width of the overview column on expanded windows, dp. */
    private static final int SIDE_DP = 380;
    private int filter;
    private String query = "";
    private Page page;
    private LinearLayout summary, entries;
    private TextView listCount;
    private Ledger ledger;
    private Map<String, Ledger.Coverage> coverage = new HashMap<>();
    private LocalDate today;
    private long revision = -1;
    private Map<String, Integer> attachmentCounts = new HashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (state != null) {
            filter = state.getInt("filter");
            query = state.getString("query", "");
        }
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LocalDate now = LocalDate.now();
        if (!now.equals(today) || ledgerStore().recordDue(rateStore().load(), now)
                || ledgerStore().revision() != revision || Recognizer.load(this).ready() != scanShown) {
            render();
        } else {
            // Rates may have changed on the statistics screen.
            renderSummary();
        }
        refreshRatesIfStale(ledger, this::renderSummary);
        RenewalReminder.refresh(this);
        CloudSync.runIfDue(this, true);
        checkForUpdate(false);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("filter", filter);
        state.putString("query", query);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == NOTIFICATIONS) {
            RenewalReminder.refresh(this);
            toast(RenewalReminder.enabled(this) ? "续费提醒已开启" : "可在系统设置开启通知");
        }
    }

    /** Two panes side by side on expanded (desktop-size) windows. */
    private boolean twoPane() {
        return expanded();
    }

    private void render() {
        today = LocalDate.now();
        ledgerStore().recordDue(rateStore().load(), today);
        ledger = ledgerStore().load();
        revision = ledgerStore().revision();
        // Per subscription: its own files plus the invoices of all its billing periods.
        Map<String, Integer> perOwner = ledger.attachmentCounts();
        attachmentCounts = new HashMap<>();
        for (Subscription entry : ledger.subscriptions) {
            int files = perOwner.getOrDefault(entry.id, 0);
            for (Payment payment : ledger.paymentsOf(entry.id)) {
                files += perOwner.getOrDefault(payment.id, 0);
            }
            if (files > 0) {
                attachmentCounts.put(entry.id, files);
            }
        }
        coverage = new HashMap<>();
        for (Wallet wallet : ledger.wallets) {
            coverage.put(wallet.id, ledger.coverage(wallet, today));
        }

        int scrollY = page == null ? 0 : page.scroll.getScrollY();
        boolean twoPane = twoPane();
        page = new Page("订阅账本", false, !twoPane, twoPane ? 1200 : 840, twoPane ? SIDE_DP : 0);
        scanShown = Recognizer.load(this).ready();
        if (scanShown) {
            page.action("识别", false, this::scanMenu);
        }
        page.action("统计", false, () -> open(StatsActivity.class));
        page.action("设置", false, () -> open(SettingsActivity.class));
        page.fab("添加订阅", () -> editor(null, null));
        LinearLayout list = page.content;
        list.setFocusableInTouchMode(true);
        LinearLayout overview = twoPane ? page.side : list;
        TextView date = label(TODAY.format(today), 13, colors.muted, true);
        if (twoPane) {
            overview.addView(date);
            gap(overview, 12);
        } else {
            // Above the large title, like iOS.
            list.addView(date, 0);
        }

        summary = column();
        overview.addView(summary);
        renderSummary();
        if (twoPane) {
            gap(overview, 16);
            overview.addView(shortcuts());
        } else {
            gap(list, 8);
        }

        LinearLayout section = row();
        section.setGravity(Gravity.BOTTOM);
        section.addView(heading(label("我的订阅", 22, colors.ink, true)), new LinearLayout.LayoutParams(-2, -2));
        listCount = label("", 14, colors.muted, false);
        LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(0, -2, 1f);
        countParams.setMarginStart(dp(8));
        countParams.bottomMargin = dp(2);
        section.addView(listCount, countParams);
        if (!twoPane) {
            gap(list, 18);
        }
        list.addView(section);
        gap(list, 12);
        EditText search = input("搜索名称、分类、付款渠道或备注", query, InputType.TYPE_CLASS_TEXT, 120);
        search.setSingleLine(true);
        search.setContentDescription("搜索订阅");
        list.addView(search, new LinearLayout.LayoutParams(-1, -2));
        gap(list, 10);
        list.addView(segmented(FILTERS, filter, index -> {
            filter = index;
            updateEntries();
            entries.setAlpha(0.35f);
            entries.animate().alpha(1f).setDuration(200).setInterpolator(Motion.EMPHASIZED).start();
        }), new LinearLayout.LayoutParams(-1, dp(42)));
        gap(list, 14);
        entries = column();
        list.addView(entries);
        updateEntries();
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                query = text.toString();
                updateEntries();
            }
            public void afterTextChanged(Editable text) { }
        });
        page.show(scrollY);
    }

    private void renderSummary() {
        long active = 0;
        long upcoming = 0;
        long trials = 0;
        Map<String, BigDecimal> totals = new TreeMap<>();
        for (Subscription entry : ledger.subscriptions) {
            if (entry.mode == Subscription.Mode.ENDED) {
                continue;
            }
            active++;
            if (entry.trial) {
                trials++;
            }
            if (withinThirtyDays(entry.nextDate(today))) {
                upcoming++;
            }
            totals.merge(entry.currency, entry.myShare(entry.monthlyEstimate()), BigDecimal::add);
        }

        summary.removeAllViews();
        LinearLayout hero = column();
        tappable(hero, colors.hero, 28, () -> open(StatsActivity.class));
        hero.setPadding(dp(22), dp(20), dp(22), dp(20));
        LinearLayout top = row();
        top.addView(label("每月预计支出", 14, colors.heroText, true), new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(label("统计 ›", 13, colors.heroText, false));
        hero.addView(top);
        gap(hero, 8);
        if (totals.isEmpty()) {
            hero.addView(amount("—", 34, colors.onHero));
        }
        boolean first = true;
        for (Map.Entry<String, BigDecimal> total : totals.entrySet()) {
            hero.addView(amount(money(total.getKey(), total.getValue()), first ? 34 : 24, colors.onHero));
            first = false;
        }
        String converted = convertedSummary();
        if (converted != null) {
            gap(hero, 6);
            TextView line = label(converted, 14, colors.onHero, false);
            line.setAlpha(0.9f);
            hero.addView(line);
        }
        gap(hero, 18);
        LinearLayout figures = row();
        figures.addView(figure(active, "进行中"), new LinearLayout.LayoutParams(0, -2, 1f));
        figures.addView(figure(upcoming, "30 天内续费"), new LinearLayout.LayoutParams(0, -2, 1f));
        if (trials > 0) {
            figures.addView(figure(trials, "试用中"), new LinearLayout.LayoutParams(0, -2, 1f));
        }
        hero.addView(figures);
        String description = "每月预计支出，" + active + " 项进行中，" + upcoming + " 项 30 天内续费"
                + (trials > 0 ? "，" + trials + " 项试用中" : "") + "。查看统计";
        hero.setContentDescription(description);

        boolean beside = medium() && !twoPane() && !ledger.wallets.isEmpty();
        if (beside) {
            // Tablet: overview and balances side by side.
            LinearLayout pair = row();
            pair.addView(hero, new LinearLayout.LayoutParams(0, -1, 1.25f));
            LinearLayout.LayoutParams walletParams = new LinearLayout.LayoutParams(0, -1, 1f);
            walletParams.setMarginStart(dp(12));
            pair.addView(walletCard(), walletParams);
            summary.addView(pair, new LinearLayout.LayoutParams(-1, -2));
        } else {
            summary.addView(hero, new LinearLayout.LayoutParams(-1, -2));
            if (!ledger.wallets.isEmpty()) {
                gap(summary, 12);
                summary.addView(walletCard(), new LinearLayout.LayoutParams(-1, -2));
            }
        }
        backupNudge();
    }

    /** Reports a failing sync, or asks for a backup while there is none (or the automatic one is failing). */
    private void backupNudge() {
        String failing = CloudSync.nudge(this);
        String message = failing != null ? failing : AutoBackup.nudge(this, ledger);
        if (message == null) {
            return;
        }
        gap(summary, 12);
        LinearLayout card = panel(colors.warn, 24);
        card.addView(label(message, 14, colors.ink, false));
        gap(card, 10);
        LinearLayout buttons = row();
        boolean configured = failing != null || AutoBackup.configured(this);
        buttons.addView(action(configured ? "去设置" : "开启自动备份", colors.hero, colors.onHero,
                () -> open(SettingsActivity.class)), new LinearLayout.LayoutParams(0, dp(42), 1f));
        if (!configured) {
            LinearLayout.LayoutParams later = new LinearLayout.LayoutParams(0, dp(42), 1f);
            later.setMarginStart(dp(10));
            buttons.addView(action("以后再说", colors.card, colors.ink, () -> {
                AutoBackup.snooze(this);
                renderSummary();
            }), later);
        }
        card.addView(buttons);
        summary.addView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    private View figure(long value, String caption) {
        LinearLayout figure = column();
        figure.addView(amount(Long.toString(value), 22, colors.onHero));
        figure.addView(label(caption, 12, colors.heroText, false));
        return figure;
    }

    /** One row per balance account; accounts that cannot pay the next charge are highlighted. */
    private View walletCard() {
        boolean warning = false;
        LinearLayout card = column();
        card.setPadding(dp(18), dp(14), dp(18), dp(14));
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(label("余额账户", 15, colors.ink, true), new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView more = new ImageView(this);
        more.setImageDrawable(new Glyph(Glyph.FORWARD, colors.muted, dp(18)));
        header.addView(more, new LinearLayout.LayoutParams(dp(18), dp(18)));
        card.addView(header);
        for (Wallet wallet : ledger.wallets) {
            Ledger.Coverage cover = coverage.get(wallet.id);
            gap(card, 10);
            LinearLayout line = row();
            line.addView(label(wallet.name, 15, colors.ink, false), new LinearLayout.LayoutParams(0, -2, 1f));
            line.addView(amount(money(wallet.currency, wallet.balance), 15,
                    wallet.balance.signum() < 0 || cover.insufficient() ? colors.amber : colors.accent));
            card.addView(line);
            String status = null;
            if (cover.insufficient()) {
                warning = true;
                status = "不够 " + cover.next + " 的扣款";
            } else if (cover.paidUntil != null && !cover.beyondHorizon) {
                status = "可用到 " + cover.paidUntil;
            }
            if (status != null) {
                card.addView(label(status, 12, cover.insufficient() ? colors.amber : colors.muted, cover.insufficient()));
            }
        }
        tappable(card, warning ? colors.warn : colors.card, 24, () -> open(WalletsActivity.class));
        return card;
    }

    /** The overview pane's links on expanded windows, so the settings menu is not the only way in. */
    private View shortcuts() {
        LinearLayout group = group();
        String[] names = {"余额账户", "扣款记录", "支出统计与汇率", "导出账单与发票", "导入支付宝 / 微信账单"};
        Runnable[] actions = {() -> open(WalletsActivity.class), () -> open(HistoryActivity.class),
                () -> open(StatsActivity.class), this::chooseMonthToExport, () -> open(ImportActivity.class)};
        for (int i = 0; i < names.length; i++) {
            Runnable action = actions[i];
            LinearLayout line = row();
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setMinimumHeight(dp(52));
            line.setPadding(dp(18), 0, dp(14), 0);
            line.addView(label(names[i], 15, colors.ink, false), new LinearLayout.LayoutParams(0, -2, 1f));
            ImageView chevron = new ImageView(this);
            chevron.setImageDrawable(new Glyph(Glyph.FORWARD, colors.muted, dp(18)));
            line.addView(chevron, new LinearLayout.LayoutParams(dp(18), dp(18)));
            line.setBackground(ripple(android.graphics.Color.TRANSPARENT, 0));
            line.setFocusable(true);
            line.setOnClickListener(view -> action.run());
            addRow(group, line);
        }
        return group;
    }

    /** One line with the base-currency total, or null when there is nothing to convert. */
    private String convertedSummary() {
        Rates rates = rateStore().load();
        Stats stats = new Stats(ledger, rates, today);
        if (stats.active == 0) {
            return null;
        }
        if (stats.counted == 0) {
            return "缺少 " + String.join("、", stats.missing) + " 汇率，点此在统计页获取";
        }
        String line = Stats.converts(ledger, rates.base)
                ? "折合约 " + money(stats.base, stats.monthly) + " / 月 · "
                        + money(stats.base, stats.yearly) + " / 年"
                : "全年约 " + money(stats.base, stats.yearly);
        if (!stats.missing.isEmpty()) {
            line += "（未含 " + String.join("、", stats.missing) + "）";
        }
        return line;
    }

    @Override
    void onLedgerChanged() {
        render();
    }


    /** List width in dp, for choosing the number of card columns. */
    private int listWidthDp() {
        if (twoPane()) {
            float density = getResources().getDisplayMetrics().density;
            int insets = Math.round((insetLeft + insetRight) / density);
            return Math.min(1200, widthDp() - insets - SIDE_DP - 16 - margin());
        }
        return contentWidthDp(840);
    }

    private void updateEntries() {
        entries.removeAllViews();
        String needle = query.trim().toLowerCase(Locale.ROOT);
        List<Subscription> visible = new ArrayList<>();
        for (Subscription entry : ledger.subscriptions) {
            boolean ended = entry.mode == Subscription.Mode.ENDED;
            boolean matchesStatus = filter == 2 ? ended : !ended;
            String searchable = (entry.title + " " + entry.category + " " + entry.payment + " " + entry.note)
                    .toLowerCase(Locale.ROOT);
            if (matchesStatus && searchable.contains(needle)
                    && (filter != 1 || withinThirtyDays(entry.nextDate(today)))) {
                visible.add(entry);
            }
        }
        visible.sort(Comparator.comparing((Subscription entry) -> entry.nextDate(today))
                .thenComparing(entry -> entry.title, String.CASE_INSENSITIVE_ORDER));
        listCount.setText(visible.isEmpty() ? "" : visible.size() + " 项");
        List<View> cards = new ArrayList<>();
        for (Subscription entry : visible) {
            cards.add(subscriptionCard(entry));
        }
        grid(entries, cards, columns(listWidthDp(), 300, 12), 12);
        if (visible.isEmpty()) {
            LinearLayout empty = panel(colors.card, 24);
            if (ledger.subscriptions.isEmpty()) {
                empty.addView(label("添加第一份订阅", 18, colors.ink, true));
                gap(empty, 5);
                empty.addView(label("记录下一次续费日期、扣款金额和付款渠道。", 14, colors.muted, false));
                gap(empty, 12);
                empty.addView(action("从常见服务添加", colors.tint, colors.accent,
                        () -> pickService(service -> editor(null, service))),
                        new LinearLayout.LayoutParams(-1, dp(48)));
                gap(empty, 8);
                empty.addView(action("从支付宝 / 微信账单导入", colors.line, colors.accent,
                        () -> open(ImportActivity.class)), new LinearLayout.LayoutParams(-1, dp(48)));
            } else {
                String message = !needle.isEmpty() ? "没有匹配的订阅"
                        : filter == 1 ? "近 30 天没有待续费订阅" : "这个分类暂时没有订阅";
                empty.addView(label(message, 15, colors.muted, false));
            }
            entries.addView(empty);
        }
    }

    private boolean walletShort(Subscription entry) {
        Wallet wallet = ledger.payingWallet(entry);
        return wallet != null && entry.mode != Subscription.Mode.ENDED && coverage.get(wallet.id).insufficient();
    }

    private View subscriptionCard(Subscription entry) {
        LinearLayout card = panel(colors.card, 24);
        tappable(card, colors.card, 24, () -> details(entry));
        card.setOnLongClickListener(view -> {
            quickActions(entry);
            return true;
        });
        card.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(46), dp(46));
        iconParams.setMarginEnd(dp(14));
        card.addView(iconView(entry, entry.title, 46), iconParams);
        LinearLayout content = column();
        card.addView(content, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout top = row();
        top.setGravity(Gravity.TOP);
        TextView name = label(entry.title, 17, colors.ink, true);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1f);
        nameParams.setMarginEnd(dp(10));
        top.addView(name, nameParams);
        TextView price = amount(money(entry.currency, entry.amount), 16, colors.accent);
        price.setGravity(Gravity.END);
        top.addView(price);
        content.addView(top);
        gap(content, 4);
        List<String> parts = new ArrayList<>();
        parts.add(entry.cycleLabel());
        parts.add(entry.mode.label);
        if (!entry.category.isEmpty()) {
            parts.add(entry.category);
        }
        if (entry.hasCost()) {
            parts.add("实际 " + money(entry.costCurrency, entry.cost));
        }
        if (entry.splitWays > 1) {
            parts.add(entry.splitWays + " 人分摊");
        }
        Integer files = attachmentCounts.get(entry.id);
        if (files != null) {
            parts.add(files + " 个附件");
        }
        Wallet wallet = ledger.payingWallet(entry);
        if (wallet != null) {
            parts.add(wallet.name);
        } else if (!entry.payment.isEmpty()) {
            parts.add(entry.payment);
        }
        content.addView(label(String.join(" · ", parts), 13, colors.muted, false));
        if (entry.mode != Subscription.Mode.ENDED) {
            gap(content, 8);
            LocalDate next = entry.nextDate(today);
            long days = ChronoUnit.DAYS.between(today, next);
            String relative = days < 0 ? "已过期" : days == 0 ? "今天" : days + " 天后";
            String line = entry.trial
                    ? "试用至 " + next + "  ·  " + relative + "开始扣费"
                    : next + "  ·  " + (days == 0 ? "今天续费" : relative);
            if (walletShort(entry)) {
                line += "  ·  余额不足";
            }
            boolean urgent = days <= 7 || walletShort(entry);
            TextView when = label(line, 13, urgent ? colors.amber : colors.accent, true);
            content.addView(when);
        }
        return card;
    }

    /** Long-press shortcuts on a subscription card. */
    private void quickActions(Subscription entry) {
        List<String> items = new ArrayList<>();
        List<Runnable> handlers = new ArrayList<>();
        items.add("编辑");
        handlers.add(() -> editor(entry, null));
        if (entry.mode == Subscription.Mode.MANUAL) {
            items.add("记录已续费");
            handlers.add(() -> confirmManualRenewal(entry));
        }
        items.add("扣款记录");
        handlers.add(() -> openHistory(entry));
        items.add("删除");
        handlers.add(() -> confirmDelete(entry));
        menu(entry.title, items.toArray(new String[0]), handlers.toArray(new Runnable[0]), items.size() - 1);
    }

    private void openHistory(Subscription entry) {
        startActivity(new Intent(this, HistoryActivity.class).putExtra(HistoryActivity.SUBSCRIPTION, entry.id));
    }

    private void details(Subscription entry) {
        Sheet sheet = sheet(entry.title).detents(0.62f, 1f).titleOnScroll();
        sheet.trailing("编辑", () -> {
            editor(entry, null);
            return true;
        });
        LinearLayout body = sheet.body;

        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(60), dp(60));
        iconParams.setMarginEnd(dp(16));
        top.addView(iconView(entry, entry.title, 60), iconParams);
        LinearLayout titles = column();
        titles.addView(heading(label(entry.title, 22, colors.ink, true)));
        gap(titles, 2);
        titles.addView(label(money(entry.currency, entry.amount) + " · " + entry.cycleLabel() + " · "
                + entry.mode.label, 14, colors.muted, false));
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        body.addView(top);

        if (entry.mode != Subscription.Mode.ENDED) {
            gap(body, 16);
            LocalDate next = entry.nextDate(today);
            long days = ChronoUnit.DAYS.between(today, next);
            LinearLayout when = panel(colors.tint, 22);
            when.addView(label(entry.trial ? "试用至" : "下次续费", 13, colors.accent, true));
            gap(when, 2);
            when.addView(amount(next.toString(), 24, colors.ink));
            String relative = days < 0 ? "已过期" : days == 0 ? "就是今天" : days + " 天后";
            when.addView(label(relative + (entry.trial ? "，之后开始扣费" : "") + " · "
                    + reminderLabel(entry.reminderDays, entry.trial), 13, colors.muted, false));
            body.addView(when);
        }

        gap(body, 12);
        LinearLayout buttons = row();
        if (entry.mode == Subscription.Mode.MANUAL) {
            buttons.addView(action("记录已续费", colors.hero, colors.onHero, () -> {
                sheet.dismiss();
                confirmManualRenewal(entry);
            }), new LinearLayout.LayoutParams(0, dp(48), 1f));
        }
        LinearLayout.LayoutParams historyParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        if (buttons.getChildCount() > 0) {
            historyParams.setMarginStart(dp(10));
        }
        buttons.addView(action("扣款记录", colors.card, colors.accent, () -> {
            sheet.dismiss();
            openHistory(entry);
        }), historyParams);
        body.addView(buttons);

        LinearLayout facts = group();
        if (!entry.category.isEmpty()) {
            addRow(facts, factRow("分类", entry.category, colors.ink));
        }
        Ledger.Money real = ledger.realCost(entry);
        if (entry.hasCost()) {
            addRow(facts, factRow("每期实际成本", money(real.currency, real.amount), colors.ink));
        } else if (!real.currency.equals(entry.currency)) {
            addRow(facts, factRow("每期实际成本", "约 " + money(real.currency, real.amount) + "（按余额账户成本）", colors.ink));
        }
        if (entry.splitWays > 1) {
            addRow(facts, factRow("分摊", entry.splitWays + " 人，我承担约 "
                    + money(real.currency, entry.myShare(real.amount)) + " / 期", colors.ink));
        }
        Wallet wallet = ledger.payingWallet(entry);
        if (wallet != null) {
            boolean short_ = walletShort(entry);
            addRow(facts, factRow("扣款账户", wallet.name + "，余额 " + money(wallet.currency, wallet.balance)
                    + (short_ ? "，不够下次扣款" : ""), short_ ? colors.amber : colors.ink));
        } else if (entry.walletId != null) {
            addRow(facts, factRow("扣款账户", "币种与订阅不同，未自动扣款", colors.amber));
        }
        if (!entry.payment.isEmpty()) {
            addRow(facts, factRow("付款渠道", entry.payment, colors.ink));
        }
        if (facts.getChildCount() > 0) {
            gap(body, 12);
            body.addView(facts);
        }
        if (!entry.prices.isEmpty()) {
            section(body, "价格变动");
            LinearLayout prices = group();
            for (Subscription.PricePoint price : entry.prices) {
                addRow(prices, factRow(price.until + " 前", money(price.currency, price.amount), colors.muted));
            }
            addRow(prices, factRow("现在", money(entry.currency, entry.amount), colors.ink));
            body.addView(prices);
        }
        if (!entry.note.isEmpty()) {
            section(body, "备注");
            LinearLayout note = panel(colors.card, 22);
            note.addView(label(entry.note, 15, colors.ink, false));
            body.addView(note);
        }
        section(body, "每期账单与发票");
        body.addView(label("点 ＋ 上传这一期的发票；点按缩略图查看，长按可删除或移到其他账期。", 12, colors.muted, false));
        gap(body, 10);
        LinearLayout periods = column();
        body.addView(periods);
        renderPeriods(periods, entry.id);
        section(body, "订阅资料");
        body.addView(label("不属于某一期的截图，例如套餐页面。", 12, colors.muted, false));
        gap(body, 10);
        body.addView(new AttachmentStrip(entry.id), new LinearLayout.LayoutParams(-1, -2));
        sheet.show();
    }

    private static final int PERIODS_SHOWN = 6;

    /**
     * The latest billing periods of a subscription, each with its own invoices, newest first.
     * When the running period has no payment yet, offers to record it so its invoice has a home.
     */
    private void renderPeriods(LinearLayout periods, String subscriptionId) {
        periods.removeAllViews();
        Ledger current = ledgerStore().load();
        Subscription entry = current.subscription(subscriptionId);
        if (entry == null) {
            return;
        }
        LocalDate now = LocalDate.now();
        List<Payment> history = current.paymentsOf(entry.id);
        LocalDate due = entry.lastDue(now);
        boolean missing = due != null && (history.isEmpty() || history.get(0).date.isBefore(due));
        if (missing) {
            LinearLayout box = panel(colors.tint, 22);
            box.addView(label(due + " 这一期还没有扣款记录", 15, colors.ink, true));
            gap(box, 2);
            box.addView(label("补记后即可上传这一期的发票。补记不会改动余额账户。", 12, colors.muted, false));
            gap(box, 10);
            box.addView(action("补记 " + money(entry.currency, entry.amount), colors.card, colors.accent,
                    () -> backfillPeriod(entry.id, due, periods)), new LinearLayout.LayoutParams(-1, dp(46)));
            periods.addView(box);
            gap(periods, 10);
        }
        for (int i = 0; i < Math.min(PERIODS_SHOWN, history.size()); i++) {
            Payment payment = history.get(i);
            LinearLayout card = panel(colors.card, 22);
            LinearLayout heading = row();
            heading.addView(label(payment.date.toString(), 15, colors.ink, true), new LinearLayout.LayoutParams(0, -2, 1f));
            heading.addView(amount(money(payment.currency, payment.amount), 15, colors.accent));
            card.addView(heading);
            if (!payment.auto) {
                card.addView(label("手动记录", 12, colors.muted, false));
            }
            gap(card, 10);
            card.addView(new AttachmentStrip(payment.id), new LinearLayout.LayoutParams(-1, -2));
            periods.addView(card);
            gap(periods, 10);
        }
        if (history.isEmpty() && !missing) {
            periods.addView(label("还没有扣款记录。续费后会出现在这里；以前几期的发票可以从下面补上。",
                    13, colors.muted, false));
            gap(periods, 10);
        }
        periods.addView(action("给以前的账期上传发票", colors.line, colors.accent,
                () -> earlierPeriods(entry.id, periods)), new LinearLayout.LayoutParams(-1, dp(46)));
        if (history.size() > PERIODS_SHOWN) {
            gap(periods, 8);
            periods.addView(action("查看全部 " + history.size() + " 期", colors.line, colors.accent,
                    () -> openHistory(entry)), new LinearLayout.LayoutParams(-1, dp(46)));
        }
    }

    private static final int EARLIER_SHOWN = 12;

    /**
     * Picks a past billing period to add invoices to: the scheduled dates (also from before the
     * subscription was entered here), recorded or not, or any other date. An unrecorded period is
     * backfilled first (never touching wallets); then the photo or file choice opens for it.
     */
    private void earlierPeriods(String subscriptionId, LinearLayout periods) {
        Ledger current = ledgerStore().load();
        Subscription entry = current.subscription(subscriptionId);
        if (entry == null) {
            return;
        }
        List<LocalDate> dues = entry.pastDues(LocalDate.now(), EARLIER_SHOWN);
        List<Payment> history = current.paymentsOf(entry.id);
        Map<String, Integer> counts = current.attachmentCounts();
        List<String> labels = new ArrayList<>();
        List<Runnable> handlers = new ArrayList<>();
        for (int i = 0; i < dues.size(); i++) {
            LocalDate due = dues.get(i);
            // A period runs until the next scheduled date; the newest one is still open.
            LocalDate end = i == 0 ? null : dues.get(i - 1);
            Payment recorded = null;
            for (Payment payment : history) {
                if (!payment.date.isBefore(due) && (end == null || payment.date.isBefore(end))) {
                    recorded = payment;
                    break;
                }
            }
            if (recorded != null) {
                Payment payment = recorded;
                Integer files = counts.get(payment.id);
                labels.add(payment.date + " · " + money(payment.currency, payment.amount) + " · "
                        + (files == null ? "已记录，还没有发票" : files + " 个发票"));
                handlers.add(() -> addPeriodFiles(payment.id));
            } else {
                Subscription.PricePoint price = entry.priceOn(due);
                labels.add(due + " · " + money(price.currency, price.amount) + " · 未记录，将先补记");
                handlers.add(() -> backfillEarlier(subscriptionId, due, periods));
            }
        }
        labels.add("其他日期或金额…");
        handlers.add(() -> backfillSheet(java.util.Collections.singletonList(entry), 0, LocalDate.now(), null, null,
                payment -> periodAdded(payment.id, periods, subscriptionId)));
        menu("给哪一期上传发票", labels.toArray(new String[0]), handlers.toArray(new Runnable[0]), -1);
    }

    /** Records the scheduled charge of {@code due} at the price then, then asks for its invoices. */
    private void backfillEarlier(String subscriptionId, LocalDate due, LinearLayout periods) {
        String id = Payment.idFor(subscriptionId, due);
        if (commit(() -> {
            Ledger current = ledgerStore().load();
            Subscription entry = current.subscription(subscriptionId);
            if (entry == null) {
                throw new IllegalStateException("订阅已删除");
            }
            Subscription.PricePoint price = entry.priceOn(due);
            Subscription.Builder priced = entry.toBuilder();
            priced.amount = price.amount;
            priced.currency = price.currency;
            Ledger.Money cost = current.costForManualPayment(priced.build(), rateStore().load());
            return current.addPayment(new Payment(id, entry.id, entry.title, due, price.amount, price.currency,
                    cost.amount, cost.currency, entry.splitWays, null, false));
        })) {
            toast("已补记 " + due + " 这一期");
            periodAdded(id, periods, subscriptionId);
        }
    }

    /** After a period was backfilled: shows it, then opens the photo or file choice for its invoices. */
    private void periodAdded(String paymentId, LinearLayout periods, String subscriptionId) {
        renderPeriods(periods, subscriptionId);
        render();
        addPeriodFiles(paymentId);
    }

    private void addPeriodFiles(String paymentId) {
        Integer files = ledgerStore().load().attachmentCounts().get(paymentId);
        if (files != null && files >= Ledger.MAX_ATTACHMENTS_PER_OWNER) {
            toast("这一期已有 " + files + " 个附件，最多 " + Ledger.MAX_ATTACHMENTS_PER_OWNER + " 个");
            return;
        }
        addAttachment(paymentId, stripOf(paymentId));
    }

    private void backfillPeriod(String subscriptionId, LocalDate due, LinearLayout periods) {
        if (commit(() -> {
            Ledger current = ledgerStore().load();
            Subscription entry = current.subscription(subscriptionId);
            if (entry == null) {
                throw new IllegalStateException("订阅已删除");
            }
            Ledger.Money cost = current.costForManualPayment(entry, rateStore().load());
            return current.addPayment(new Payment(Payment.idFor(entry.id, due), entry.id, entry.title, due,
                    entry.amount, entry.currency, cost.amount, cost.currency, entry.splitWays, null, false));
        })) {
            renderPeriods(periods, subscriptionId);
            render();
        }
    }

    private void confirmManualRenewal(Subscription entry) {
        Wallet wallet = ledger.payingWallet(entry);
        String message = "将记录一笔 " + money(entry.currency, entry.amount) + " 的扣款"
                + (wallet == null ? "" : "，并从「" + wallet.name + "」扣除")
                + "。\n下次续费日将更新为 " + entry.occurrence(1) + "。";
        alert().setTitle("记录已续费").setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (confirm, choice) -> {
                    RenewalReminder.clearReceipt(this, entry.id);
                    if (commit(() -> ledgerStore().load()
                            .recordManualRenewal(entry.id, rateStore().load(), LocalDate.now()))) {
                        render();
                    }
                }).show();
    }

    /** Subscription editor; {@code preset} prefills a new one from the common services. */
    private void editor(Subscription entry, Services.Service preset) {
        editor(entry, preset, null, null);
    }

    /**
     * Subscription editor. A new one can be prefilled from the common services ({@code preset}) or
     * from a recognised picture ({@code draft}); {@code saved} (may be null) runs after it is stored.
     */
    private void editor(Subscription entry, Services.Service preset, Recognizer.Item draft,
                        java.util.function.Consumer<Subscription> saved) {
        Sheet sheet = sheet(entry == null ? "添加订阅" : "编辑订阅").detents(0.62f, 1f).expanded();
        LinearLayout fields = sheet.body;

        TextView fromService = null;
        if (entry == null) {
            fromService = action("从常见服务选择", colors.tint, colors.accent, null);
            fromService.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    new Glyph(Glyph.FORWARD, colors.accent, dp(16)), null);
            fromService.setCompoundDrawablePadding(dp(2));
            fields.addView(fromService, new LinearLayout.LayoutParams(-1, dp(44)));
        }

        EditText name = input("例如 Claude Pro", entry == null
                ? preset != null ? preset.title : "" : entry.title,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 100);
        IconChoice icon = new IconChoice(entry);
        ImageView iconPreview = new ImageView(this);
        iconPreview.setContentDescription("更换图标");
        Runnable refreshIcon = () -> iconPreview.setImageDrawable(icon.drawable(fieldValue(name), 52));
        iconPreview.setOnClickListener(view -> iconDialog(icon, fieldValue(name), refreshIcon));
        Motion.pressable(iconPreview, 0.92f);
        LinearLayout nameRow = row();
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameRow.addView(iconPreview, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1f);
        nameParams.setMarginStart(dp(12));
        name.setContentDescription("订阅名称");
        nameRow.addView(name, nameParams);
        addField(fields, "订阅名称", nameRow);
        hint(fields, "点按图标可换成图片，或修改文字和颜色。");
        refreshIcon.run();
        name.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                refreshIcon.run();
            }
            public void afterTextChanged(Editable text) { }
        });

        LinearLayout priceRow = row();
        EditText amount = input("账单金额", entry == null ? "" : entry.amount.toPlainString(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, 20);
        amount.setContentDescription("单次金额");
        priceRow.addView(amount, new LinearLayout.LayoutParams(0, -2, 1f));
        EditText currency = input("币种", entry == null ? preset != null ? preset.currency : "CNY" : entry.currency,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 3);
        currency.setContentDescription("币种，三字母代码，例如 CNY、USD、JPY");
        LinearLayout.LayoutParams currencyParams = new LinearLayout.LayoutParams(dp(96), -2);
        currencyParams.setMarginStart(dp(8));
        priceRow.addView(currency, currencyParams);
        addField(fields, "单次金额与币种", priceRow);

        // Common periods, or 自定义: "每 N 天/周/个月/年".
        int presetCycle = entry != null ? cycleChoice(entry.cycle, entry.every)
                : cycleChoice(preset != null ? preset.cycle : Subscription.Cycle.MONTHLY, 1);
        boolean custom = presetCycle < 0;
        LinearLayout customRow = row();
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        customRow.addView(label("每", 16, colors.ink, false));
        EditText every = input("数量", custom ? Integer.toString(entry.every) : "",
                InputType.TYPE_CLASS_NUMBER, 3);
        every.setContentDescription("周期数量");
        LinearLayout.LayoutParams everyParams = new LinearLayout.LayoutParams(dp(84), -2);
        everyParams.setMarginStart(dp(10));
        everyParams.setMarginEnd(dp(10));
        customRow.addView(every, everyParams);
        Segmented unit = segmented(CUSTOM_UNITS, custom ? customUnit(entry.cycle) : 2, null);
        customRow.addView(unit, new LinearLayout.LayoutParams(0, dp(42), 1f));
        customRow.setVisibility(custom ? View.VISIBLE : View.GONE);
        Segmented cycle = segmented(CYCLE_CHOICES, custom ? PRESET_CYCLES.length : presetCycle,
                index -> customRow.setVisibility(index == PRESET_CYCLES.length ? View.VISIBLE : View.GONE));
        addField(fields, "账单周期", cycle);
        cycle.getLayoutParams().height = dp(42);
        gap(fields, 8);
        fields.addView(customRow, new LinearLayout.LayoutParams(-1, -2));
        Segmented mode = segmented(labels(Subscription.Mode.values()),
                entry == null ? Subscription.Mode.AUTO.ordinal() : entry.mode.ordinal(), null);
        addField(fields, "续费状态", mode);
        mode.getLayoutParams().height = dp(42);

        LocalDate[] selectedDate = {entry == null ? today : entry.anchor};
        TextView date = pickerField(selectedDate[0].toString());
        date.setOnClickListener(view -> chooseDate(selectedDate[0], selected -> {
            selectedDate[0] = selected;
            date.setText(selected.toString());
        }));
        addField(fields, "账单续费日期", date);
        hint(fields, "自动续费按此日期推算后续账期。");
        CompoundButton trial = check("免费试用中", entry != null && entry.trial);
        fields.addView(trial, new LinearLayout.LayoutParams(-1, -2));
        TextView trialHint = label("试用时，上面的日期填试用结束、开始扣费的日子。", 12, colors.muted, false);
        trialHint.setPadding(dp(4), 0, dp(4), 0);
        fields.addView(trialHint);

        EditText days = input("0–90，留空关闭提醒", entry == null ? "3"
                : entry.reminderDays < 0 ? "" : Integer.toString(entry.reminderDays),
                InputType.TYPE_CLASS_NUMBER, 2);
        addField(fields, "提前提醒天数", days);

        // Optional details, folded away until wanted (or already filled in).
        LinearLayout more = column();
        Set<String> categoryOptions = new LinkedHashSet<>();
        for (Subscription existing : ledger.subscriptions) {
            if (!existing.category.isEmpty()) {
                categoryOptions.add(existing.category);
            }
        }
        java.util.Collections.addAll(categoryOptions, CATEGORIES);
        AutoCompleteTextView category = suggestInput("例如 AI、影音、云存储",
                entry == null ? preset != null ? preset.category : "" : entry.category,
                new ArrayList<>(categoryOptions), 30);
        addField(more, "分类", category);

        EditText payment = input("例如美区 Apple ID 礼品卡余额", entry == null ? "" : entry.payment,
                InputType.TYPE_CLASS_TEXT, 120);
        addField(more, "付款渠道", payment);

        String[] walletLabels = new String[ledger.wallets.size() + 1];
        walletLabels[0] = "不从余额账户扣款";
        int walletIndex = 0;
        for (int i = 0; i < ledger.wallets.size(); i++) {
            Wallet wallet = ledger.wallets.get(i);
            walletLabels[i + 1] = wallet.name + "（" + money(wallet.currency, wallet.balance) + "）";
            if (entry != null && wallet.id.equals(entry.walletId)) {
                walletIndex = i + 1;
            }
        }
        Spinner walletChoice = options(walletLabels, walletIndex);
        if (!ledger.wallets.isEmpty()) {
            addField(more, "从余额账户扣款", walletChoice);
            hint(more, "续费时自动从该账户扣除，账户币种需与订阅一致。");
        }

        LinearLayout costRow = row();
        EditText costAmount = input("留空则自动计算", entry == null || !entry.hasCost()
                ? "" : entry.cost.toPlainString(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, 20);
        costAmount.setContentDescription("每期实际成本金额");
        costRow.addView(costAmount, new LinearLayout.LayoutParams(0, -2, 1f));
        EditText costCode = input("币种", entry != null && entry.hasCost()
                ? entry.costCurrency : rateStore().load().base,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 3);
        costCode.setContentDescription("每期实际成本币种");
        LinearLayout.LayoutParams costCodeParams = new LinearLayout.LayoutParams(dp(96), -2);
        costCodeParams.setMarginStart(dp(8));
        costRow.addView(costCode, costCodeParams);
        addField(more, "每期实际成本", costRow);
        hint(more, "每期真实花了多少钱。留空时，从余额账户扣款的按账户成本计算，其余按当前汇率。");

        EditText split = input("1 表示不分摊", entry == null ? "1" : Integer.toString(entry.splitWays),
                InputType.TYPE_CLASS_NUMBER, 2);
        addField(more, "分摊人数（含自己）", split);
        hint(more, "统计只计入你承担的部分。");

        EditText note = input("例如扣款账号的备注", entry == null ? "" : entry.note,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 500);
        addField(more, "备注", note);

        boolean filled = entry != null && (!entry.category.isEmpty() || !entry.payment.isEmpty()
                || entry.walletId != null || entry.hasCost() || entry.splitWays > 1 || !entry.note.isEmpty());
        gap(fields, 16);
        TextView disclosure = label("", 15, colors.accent, true);
        disclosure.setGravity(Gravity.CENTER_VERTICAL);
        disclosure.setMinHeight(dp(52));
        disclosure.setPadding(dp(16), 0, dp(16), 0);
        tappable(disclosure, colors.card, 16, () -> { });
        Runnable[] toggle = new Runnable[1];
        toggle[0] = () -> {
            boolean open = more.getVisibility() != View.VISIBLE;
            more.setVisibility(open ? View.VISIBLE : View.GONE);
            disclosure.setText(open ? "收起选填项" : "更多：分类、付款渠道、余额账户、实际成本、分摊、备注");
            if (open) {
                more.setAlpha(0f);
                more.animate().alpha(1f).setDuration(220).setInterpolator(Motion.EMPHASIZED).start();
            }
        };
        more.setVisibility(filled ? View.GONE : View.VISIBLE);
        toggle[0].run();
        disclosure.setOnClickListener(view -> toggle[0].run());
        fields.addView(disclosure, new LinearLayout.LayoutParams(-1, -2));
        fields.addView(more);

        if (entry != null) {
            gap(fields, 24);
            fields.addView(action("删除订阅", colors.card, colors.amber, () -> confirmDelete(entry, sheet)),
                    new LinearLayout.LayoutParams(-1, dp(50)));
        }

        if (fromService != null) {
            fromService.setOnClickListener(view -> pickService(service -> {
                name.setText(service.title);
                name.setSelection(name.length());
                currency.setText(service.currency);
                category.setText(service.category, false);
                cycle.select(cycleChoice(service.cycle, 1), true);
                amount.requestFocus();
            }));
        }

        Supplier<String> state = () -> String.join("\u0001", fieldValue(name), fieldValue(amount),
                fieldValue(currency), Integer.toString(cycle.selected()), fieldValue(every),
                Integer.toString(unit.selected()), Integer.toString(mode.selected()),
                selectedDate[0].toString(), Boolean.toString(trial.isChecked()), fieldValue(days),
                fieldValue(category), fieldValue(payment), Integer.toString(walletChoice.getSelectedItemPosition()),
                fieldValue(costAmount), fieldValue(costCode), fieldValue(split), fieldValue(note),
                String.valueOf(icon.text), String.valueOf(icon.color), String.valueOf(icon.shownSymbol()),
                String.valueOf(icon.shownImage()));
        String initial = state.get();
        sheet.unsaved(() -> !state.get().equals(initial));
        if (draft != null) {
            // After the initial state, so closing asks before the recognised values are lost.
            if (!draft.title.isEmpty()) {
                name.setText(draft.title);
            }
            if (draft.amount != null) {
                amount.setText(draft.amount.toPlainString());
            }
            if (draft.currency != null) {
                currency.setText(draft.currency);
            }
            Subscription.Cycle period = draft.cycle;
            int count = draft.every;
            if (period != null) {
                try {
                    // The canonical form, e.g. 12 months is yearly.
                    Subscription.Builder probe = new Subscription.Builder();
                    probe.title = "?";
                    probe.cycle = period;
                    probe.every = count;
                    Subscription canonical = probe.build();
                    period = canonical.cycle;
                    count = canonical.every;
                } catch (IllegalArgumentException ex) {
                    period = null;
                }
            }
            if (period != null) {
                int choice = cycleChoice(period, count);
                if (choice >= 0) {
                    cycle.select(choice, true);
                } else {
                    cycle.select(PRESET_CYCLES.length, true);
                    every.setText(Integer.toString(count));
                    unit.select(customUnit(period), false);
                }
            }
            LocalDate renewal = draft.next != null ? draft.next : draft.trial ? null : draft.date;
            if (renewal != null) {
                selectedDate[0] = renewal;
                date.setText(renewal.toString());
            }
            trial.setChecked(draft.trial);
            if (draft.category != null) {
                category.setText(draft.category, false);
            }
            if (draft.note != null) {
                note.setText(draft.note);
            }
            if ((draft.category != null || draft.note != null) && more.getVisibility() != View.VISIBLE) {
                toggle[0].run();
            }
        }
        sheet.leading("取消", sheet::cancel);
        // A picture picked in this editor but not saved is deleted.
        sheet.onDismiss(icon::discardPicked);
        sheet.trailing("保存", () -> {
            String title = fieldValue(name);
            if (title.isEmpty()) {
                name.setError("请填写订阅名称");
                return false;
            }
            BigDecimal value = parseAmount(fieldValue(amount));
            if (value == null) {
                amount.setError("请输入有效金额，例如 20 或 19.99");
                return false;
            }
            String code = fieldValue(currency).toUpperCase(Locale.ROOT);
            if (!validCurrency(code)) {
                currency.setError("请输入有效币种，例如 CNY、USD 或 JPY");
                return false;
            }
            BigDecimal costValue = null;
            String costCurrency = fieldValue(costCode).toUpperCase(Locale.ROOT);
            if (!fieldValue(costAmount).isEmpty()) {
                costValue = parseAmount(fieldValue(costAmount));
                if (costValue == null) {
                    revealMore(more, toggle[0]);
                    costAmount.setError("请输入有效金额，或留空");
                    return false;
                }
                if (!validCurrency(costCurrency)) {
                    revealMore(more, toggle[0]);
                    costCode.setError("请输入有效币种，例如 CNY");
                    return false;
                }
            }
            int ways;
            try {
                ways = Integer.parseInt(fieldValue(split));
            } catch (NumberFormatException ex) {
                ways = 0;
            }
            if (ways < 1 || ways > Subscription.MAX_SPLIT) {
                revealMore(more, toggle[0]);
                split.setError("请输入 1–99");
                return false;
            }
            Wallet wallet = walletChoice.getSelectedItemPosition() == 0 ? null
                    : ledger.wallets.get(walletChoice.getSelectedItemPosition() - 1);
            if (wallet != null && !wallet.currency.equals(code)) {
                toast("「" + wallet.name + "」是 " + wallet.currency + " 账户，与订阅币种 " + code + " 不一致");
                return false;
            }
            Subscription.Builder b = entry == null ? new Subscription.Builder() : entry.toBuilder();
            b.title = title;
            b.amount = value;
            b.currency = code;
            if (cycle.selected() < PRESET_CYCLES.length) {
                b.cycle = PRESET_CYCLES[cycle.selected()];
                b.every = 1;
            } else {
                int count;
                try {
                    count = Integer.parseInt(fieldValue(every));
                } catch (NumberFormatException ex) {
                    count = 0;
                }
                b.cycle = CUSTOM_CYCLES[unit.selected()];
                b.every = count;
                long length = (long) count * (b.cycle.byDays() ? b.cycle.days() : b.cycle.months());
                if (count < 1 || length > (b.cycle.byDays()
                        ? Subscription.MAX_PERIOD_DAYS : Subscription.MAX_PERIOD_MONTHS)) {
                    every.setError(count < 1 ? "请输入周期数量，例如 2" : "周期太长：按天或周最多 10 年，按月或年最多 100 年");
                    every.requestFocus();
                    return false;
                }
            }
            b.mode = Subscription.Mode.values()[mode.selected()];
            b.anchor = selectedDate[0];
            if (entry != null && entry.mode == Subscription.Mode.AUTO
                    && b.mode == Subscription.Mode.MANUAL && b.anchor.equals(entry.anchor)) {
                b.anchor = entry.nextDate(LocalDate.now());
            }
            b.trial = trial.isChecked();
            String reminder = fieldValue(days);
            try {
                b.reminderDays = reminder.isEmpty() ? -1 : Integer.parseInt(reminder);
            } catch (NumberFormatException ex) {
                b.reminderDays = 99;
            }
            b.category = fieldValue(category);
            b.payment = fieldValue(payment);
            b.walletId = wallet == null ? null : wallet.id;
            b.cost = costValue;
            b.costCurrency = costValue == null ? null : costCurrency;
            b.splitWays = ways;
            b.note = fieldValue(note);
            b.iconText = icon.text;
            b.iconColor = icon.color;
            b.iconSymbol = icon.shownSymbol();
            b.iconImage = icon.shownImage();
            if (entry != null && (entry.amount.compareTo(value) != 0 || !entry.currency.equals(code))) {
                b.prices.add(new Subscription.PricePoint(LocalDate.now(), entry.amount, entry.currency));
                while (b.prices.size() > Subscription.MAX_PRICES) {
                    b.prices.remove(0);
                }
            }
            Subscription updated;
            try {
                updated = b.build();
            } catch (IllegalArgumentException ex) {
                toast("请检查金额和实际成本的小数位、日期和提醒天数（0–90）");
                return false;
            }
            if (updated.iconImage != null && updated.iconImage.equals(icon.picked)) {
                if (!AttachmentStore.moveIcon(this, updated.iconImage)) {
                    toast("无法保存图标图片，请重新选择");
                    return false;
                }
                icon.picked = null;
            }
            boolean firstEntry = ledger.subscriptions.isEmpty();
            boolean resetReminder = entry != null && (entry.reminderDays != updated.reminderDays
                    || entry.mode != updated.mode || entry.cycle != updated.cycle || entry.every != updated.every
                    || entry.trial != updated.trial || !entry.anchor.equals(updated.anchor));
            if (!save(updated, resetReminder)) {
                return false;
            }
            if (saved != null) {
                saved.accept(updated);
            }
            if (firstEntry && updated.mode != Subscription.Mode.ENDED
                    && updated.reminderDays >= 0 && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            }
            return true;
        });
        sheet.show();
    }

    /** Unfolds the optional fields so a validation error on one of them is visible. */
    private static void revealMore(LinearLayout more, Runnable toggle) {
        if (more.getVisibility() != View.VISIBLE) {
            toggle.run();
        }
    }

    /** Icon settings being edited in the subscription editor. */
    private final class IconChoice {
        static final int TEXT = 0, SYMBOL = 1, PICTURE = 2;
        /** Which kind of icon the user chose; the other fields keep their values while switching. */
        int mode;
        String text;
        Integer color;
        String symbol;
        String image;
        /** Picture picked in this editor and still in the incoming folder. */
        String picked;

        IconChoice(Subscription entry) {
            if (entry != null) {
                text = entry.iconText;
                color = entry.iconColor;
                symbol = entry.iconSymbol;
                image = entry.iconImage;
            }
            mode = image != null ? PICTURE : symbol != null ? SYMBOL : TEXT;
        }

        /** The picture to save, or null. */
        String shownImage() {
            return mode == PICTURE ? image : null;
        }

        /** The symbol to save, or null; also kept in picture mode until a picture is chosen. */
        String shownSymbol() {
            return mode == TEXT || shownImage() != null ? null : symbol;
        }

        IconDrawable drawable(String title, int size) {
            return new IconDrawable(badge(title), Symbols.find(shownSymbol()),
                    AttachmentStore.icon(MainActivity.this, shownImage()), dp(size), colors.line, dp(1));
        }

        Icons.Badge badge(String title) {
            return Icons.badge(title.isEmpty() ? "?" : title, text, color);
        }

        void setImage(String id) {
            discardPicked();
            picked = id;
            image = id;
            mode = PICTURE;
        }

        void reset() {
            discardPicked();
            text = null;
            color = null;
            symbol = null;
            image = null;
            mode = TEXT;
        }

        /** Deletes the picture picked in this editor unless it is the one being saved. */
        void discardPicked() {
            if (picked != null) {
                if (picked.equals(image)) {
                    image = null;
                }
                AttachmentStore.discardIcon(MainActivity.this, picked);
                picked = null;
            }
        }
    }

    private static final String[] ICON_KINDS = {"文字", "图标", "图片"};

    /** Edits {@code icon} in place; {@code changed} refreshes the editor's preview. */
    private void iconDialog(IconChoice icon, String title, Runnable changed) {
        Sheet sheet = sheet("图标").detents(0.75f, 1f);
        LinearLayout body = sheet.body;
        ImageView preview = new ImageView(this);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(dp(84), dp(84));
        previewParams.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(preview, previewParams);
        gap(body, 16);
        Runnable[] update = new Runnable[1];
        Segmented kind = segmented(ICON_KINDS, icon.mode, index -> {
            icon.mode = index;
            update[0].run();
        });
        body.addView(kind, new LinearLayout.LayoutParams(-1, dp(42)));

        LinearLayout textPanel = column();
        Icons.Preset preset = Icons.preset(title);
        String autoText = preset != null ? preset.text : Icons.initial(title.isEmpty() ? "?" : title);
        EditText text = input("留空使用「" + autoText + "」", icon.text == null ? "" : icon.text,
                InputType.TYPE_CLASS_TEXT, Icons.MAX_TEXT);
        addField(textPanel, "图标文字（最多 " + Icons.MAX_TEXT + " 个字符）", text);
        body.addView(textPanel);

        LinearLayout symbolPanel = column();
        gap(symbolPanel, 12);
        LinearLayout symbols = column();
        symbolPanel.addView(symbols);
        body.addView(symbolPanel);

        LinearLayout picturePanel = column();
        gap(picturePanel, 16);
        TextView choosePicture = action("", colors.card, colors.accent, () -> pickIcon(icon, title, update[0]));
        picturePanel.addView(choosePicture, new LinearLayout.LayoutParams(-1, dp(48)));
        hint(picturePanel, "从相册或文件中选择。选好后可以拖动、缩放，决定图标显示图片的哪一部分；透明处和留白处可选背景色。");
        body.addView(picturePanel);

        LinearLayout colorPanel = column();
        gap(colorPanel, 16);
        colorPanel.addView(label("颜色", 13, colors.muted, true));
        gap(colorPanel, 6);
        LinearLayout swatches = column();
        colorPanel.addView(swatches);
        EditText hex = input("例如 #D97757", icon.color == null ? "" : Icons.formatColor(icon.color),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 7);
        addField(colorPanel, "自定义颜色（选填）", hex);
        body.addView(colorPanel);

        update[0] = () -> {
            preview.setImageDrawable(icon.drawable(title, 84));
            textPanel.setVisibility(icon.mode == IconChoice.TEXT ? View.VISIBLE : View.GONE);
            symbolPanel.setVisibility(icon.mode == IconChoice.SYMBOL ? View.VISIBLE : View.GONE);
            picturePanel.setVisibility(icon.mode == IconChoice.PICTURE ? View.VISIBLE : View.GONE);
            colorPanel.setVisibility(icon.mode == IconChoice.PICTURE ? View.GONE : View.VISIBLE);
            choosePicture.setText(icon.image == null ? "选择图片" : "换一张图片");
            kind.select(icon.mode, false);
            renderSymbols(symbols, icon, symbol -> {
                icon.symbol = symbol;
                update[0].run();
            });
            renderSwatches(swatches, icon, color -> {
                icon.color = color;
                hex.setText(color == null ? "" : Icons.formatColor(color));
                update[0].run();
            });
            changed.run();
        };
        text.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                icon.text = Icons.validText(value.toString());
                update[0].run();
            }
            public void afterTextChanged(Editable value) { }
        });
        hex.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                Integer color = Icons.parseColor(value.toString());
                if (color != null && !color.equals(icon.color)) {
                    icon.color = color;
                    update[0].run();
                }
            }
            public void afterTextChanged(Editable value) { }
        });
        update[0].run();
        sheet.leading("恢复默认", () -> {
            icon.reset();
            changed.run();
            sheet.dismiss();
        });
        sheet.trailing("完成", () -> true);
        sheet.show();
    }

    private interface SymbolSelection {
        void select(String key);
    }

    /** The built-in symbols in rows of six; the selected one is tinted. */
    private void renderSymbols(LinearLayout grid, IconChoice icon, SymbolSelection selection) {
        List<View> cells = new ArrayList<>();
        for (Symbols.Symbol symbol : Symbols.ALL) {
            boolean selected = symbol.key.equals(icon.symbol);
            View tile = new View(this);
            tile.setBackground(new Squircle(selected ? colors.tint : colors.card, dp(12))
                    .stroke(selected ? colors.accent : colors.line, selected ? dp(2) : dp(1)));
            tile.setForeground(new InsetDrawable(new Glyph(symbol, selected ? colors.accent : colors.ink, dp(24)), dp(7)));
            tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cells.add(swatchCell(tile, symbol.label + (selected ? "，已选择" : ""), () -> selection.select(symbol.key)));
        }
        swatchRows(grid, cells, 52);
    }

    private interface ColorSelection {
        void select(Integer color);
    }

    /** Colour tiles in rows of six, starting with "自动"; the selected one is outlined. */
    private void renderSwatches(LinearLayout grid, IconChoice icon, ColorSelection selection) {
        List<View> cells = new ArrayList<>();
        for (int i = -1; i < Icons.SWATCHES.length; i++) {
            Integer color = i < 0 ? null : Integer.valueOf(Icons.SWATCHES[i]);
            boolean selected = color == null ? icon.color == null : color.equals(icon.color);
            cells.add(colorCell(color, color == null ? "自动颜色" : Icons.formatColor(color), selected,
                    () -> selection.select(color)));
        }
        swatchRows(grid, cells, 48);
    }

    /** A colour tile; {@code color} null is the "自动" tile. The selected one is outlined and checked. */
    private View colorCell(Integer color, String description, boolean selected, Runnable select) {
        Squircle dot = new Squircle(color == null ? colors.card : 0xFF000000 | color, dp(12))
                .stroke(selected ? colors.accent : colors.line, selected ? dp(3) : dp(1));
        TextView swatch = new TextView(this);
        swatch.setBackground(dot);
        swatch.setGravity(Gravity.CENTER);
        if (color == null) {
            swatch.setText("自动");
            swatch.setTextSize(11);
            swatch.setTextColor(colors.ink);
        } else if (selected) {
            // The ring alone vanishes on swatches close to the accent; the check always reads.
            int mark = 0xFF000000 | new Icons.Badge("", color).textColor();
            swatch.setForeground(new InsetDrawable(new Glyph(Glyph.CHECK, mark, dp(20)), dp(9)));
        }
        swatch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return swatchCell(swatch, description + (selected ? "，已选择" : ""), select);
    }

    /** Wraps a 38 dp tile in an equal-width cell that is the whole tap target. */
    private View swatchCell(View tile, String description, Runnable select) {
        LinearLayout cell = row();
        cell.setGravity(Gravity.CENTER);
        cell.setContentDescription(description);
        cell.setOnClickListener(view -> select.run());
        Motion.pressable(cell, 0.9f);
        cell.addView(tile, new LinearLayout.LayoutParams(dp(38), dp(38)));
        return cell;
    }

    /** Lays cells out in rows of six equal columns, so narrow sheets keep six per row. */
    private void swatchRows(LinearLayout grid, List<View> cells, int rowHeight) {
        grid.removeAllViews();
        int perRow = 6;
        LinearLayout line = null;
        for (int i = 0; i < cells.size(); i++) {
            if (i % perRow == 0) {
                line = row();
                grid.addView(line, new LinearLayout.LayoutParams(-1, dp(rowHeight)));
            }
            line.addView(cells.get(i), new LinearLayout.LayoutParams(0, -1, 1f));
        }
        for (int i = cells.size() % perRow; i > 0 && i < perRow; i++) {
            line.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1f));
        }
    }

    /** Icon whose picture is being picked, its subscription's name, and what to refresh afterwards; null when idle. */
    private IconChoice pickingIcon;
    private String pickingTitle;
    private Runnable pickedIcon;

    private void pickIcon(IconChoice icon, String title, Runnable after) {
        pickingIcon = icon;
        pickingTitle = title;
        pickedIcon = after;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_ICON);
    }

    private void finishPickingIcon(android.net.Uri uri) {
        IconChoice icon = pickingIcon;
        String title = pickingTitle;
        Runnable after = pickedIcon;
        pickingIcon = null;
        pickingTitle = null;
        pickedIcon = null;
        if (icon == null) {
            // The editor was closed (e.g. the activity was recreated) while picking.
            toast("请重新打开编辑并选择图片");
            return;
        }
        new Thread(() -> {
            AttachmentStore.IconSource source;
            try {
                source = AttachmentStore.iconSource(this, uri);
            } catch (IOException | RuntimeException ex) {
                // Includes running out of memory decoding a huge picture.
                source = null;
            }
            AttachmentStore.IconSource loaded = source;
            runOnUiThread(() -> {
                if (loaded == null) {
                    toast("无法读取这张图片");
                } else if (!isFinishing() && !isDestroyed()) {
                    cropIcon(icon, loaded, title, after);
                }
            });
        }, "icon-import").start();
    }

    /** Frames a picked picture; "完成" stores the framed square as the icon picture. */
    private void cropIcon(IconChoice icon, AttachmentStore.IconSource source, String title, Runnable after) {
        Sheet sheet = sheet("调整图片").detents(1f);
        LinearLayout body = sheet.body;
        int[] background = {source.background};
        CropView crop = new CropView(this, colors, source.bitmap, source.transparent, background[0]);
        body.addView(crop, new LinearLayout.LayoutParams(-1, -2));
        hint(body, "拖动移动图片，双指缩放，双击在填满和完整显示之间切换。");
        gap(body, 12);
        LinearLayout zoom = row();
        zoom.addView(action("填满", colors.card, colors.accent, crop::fill),
                new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams wholeParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        wholeParams.setMarginStart(dp(8));
        zoom.addView(action("完整显示", colors.card, colors.accent, crop::whole), wholeParams);
        body.addView(zoom);
        gap(body, 16);
        body.addView(label("背景", 13, colors.muted, true));
        gap(body, 6);
        LinearLayout swatches = column();
        body.addView(swatches);
        hint(body, "显示在图片的透明处和留白处。");

        List<Integer> choices = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (!source.transparent) {
            choices.add(source.edge);
            names.add("图片边缘的颜色");
        }
        int[] fixed = {0xFFFFFF, 0x000000, icon.badge(title).color};
        String[] fixedNames = {"白色", "黑色", "图标颜色"};
        for (int i = 0; i < fixed.length; i++) {
            if (!choices.contains(fixed[i])) {
                choices.add(fixed[i]);
                names.add(fixedNames[i]);
            }
        }
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            List<View> cells = new ArrayList<>();
            for (int i = 0; i < choices.size(); i++) {
                int color = choices.get(i);
                cells.add(colorCell(color, names.get(i), color == background[0], () -> {
                    background[0] = color;
                    crop.setFill(color);
                    render[0].run();
                }));
            }
            swatchRows(swatches, cells, 48);
        };
        render[0].run();

        sheet.leading("取消", sheet::dismiss);
        sheet.trailing("完成", () -> {
            RectF region = crop.region();
            int fill = background[0];
            new Thread(() -> {
                String id;
                try {
                    id = AttachmentStore.saveIcon(this, source.bitmap, region, fill);
                } catch (IOException | RuntimeException ex) {
                    id = null;
                }
                String saved = id;
                runOnUiThread(() -> {
                    if (saved == null) {
                        toast("无法保存图标图片，请重新选择");
                    } else if (isFinishing() || isDestroyed()) {
                        AttachmentStore.discardIcon(this, saved);
                    } else {
                        icon.setImage(saved);
                        after.run();
                    }
                });
            }, "icon-save").start();
            return true;
        });
        sheet.show();
    }

    // --- Recognising bills ------------------------------------------------------------------------

    private void scanMenu() {
        menu("识别账单", new String[]{"拍照", "从相册或文件选择"}, new Runnable[]{
                () -> capture(SCAN_CAPTURE),
                () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), SCAN_PICK)}, -1);
    }

    /** Sends the picture to the configured model and shows what it found, to turn into drafts. */
    private void scan(android.net.Uri uri) {
        Recognizer.Config config = Recognizer.load(this);
        if (!config.ready()) {
            toast("请先在设置里开启并配置 AI 识别");
            return;
        }
        Sheet sheet = sheet("识别账单").detents(0.62f, 1f);
        LinearLayout body = sheet.body;
        ImageView preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackground(shape(colors.card, 16));
        preview.setClipToOutline(true);
        preview.setContentDescription("要识别的图片");
        body.addView(preview, new LinearLayout.LayoutParams(-1, dp(180)));
        gap(body, 16);
        LinearLayout progress = row();
        progress.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ProgressBar spinner = new android.widget.ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(colors.accent));
        progress.addView(spinner, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView status = label("正在读取图片…", 15, colors.ink, false);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(0, -2, 1f);
        statusParams.setMarginStart(dp(12));
        progress.addView(status, statusParams);
        body.addView(progress);
        hint(body, "图片和订阅名称会发送到 " + config.host() + " 识别，通常需要几秒到半分钟。");
        Recognizer.Call call = new Recognizer.Call();
        sheet.leading("取消", sheet::dismiss);
        sheet.onDismiss(call::cancel);
        sheet.show();
        List<Subscription> known = new ArrayList<>(ledger.subscriptions);
        LocalDate day = LocalDate.now();
        new Thread(() -> {
            Recognizer.Result result = null;
            String error = null;
            try {
                byte[] jpeg = AttachmentStore.scanImage(this, uri);
                android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
                options.inSampleSize = 2;
                android.graphics.Bitmap thumbnail = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
                runOnUiThread(() -> {
                    preview.setImageBitmap(thumbnail);
                    status.setText("正在识别…");
                });
                result = Recognizer.recognize(config, jpeg, known, day, call);
            } catch (IOException ex) {
                error = ex.getMessage();
            } catch (RuntimeException ex) {
                error = "无法读取这张图片";
            }
            Recognizer.Result found = result;
            String problem = error;
            runOnUiThread(() -> {
                if (!call.cancelled() && sheet.isShowing() && !isFinishing() && !isDestroyed()) {
                    showScan(sheet, preview, uri, known, found, problem);
                }
            });
        }, "scan").start();
    }

    private void showScan(Sheet sheet, ImageView preview, android.net.Uri uri, List<Subscription> known,
                          Recognizer.Result result, String error) {
        LinearLayout body = sheet.body;
        body.removeAllViews();
        body.addView(preview, new LinearLayout.LayoutParams(-1, dp(180)));
        gap(body, 16);
        if (error != null || result.items.isEmpty()) {
            body.addView(label(error != null ? error : result.message != null ? result.message
                    : "没有在图片里找到订阅或扣款信息。", 15, error != null ? colors.amber : colors.ink, false));
            gap(body, 16);
            body.addView(action(error != null ? "重试" : "换一张图片", colors.card, colors.accent, () -> {
                sheet.dismiss();
                if (error != null) {
                    scan(uri);
                } else {
                    scanMenu();
                }
            }), new LinearLayout.LayoutParams(-1, dp(48)));
            return;
        }
        if (result.message != null) {
            body.addView(label(result.message, 14, colors.ink, false));
            gap(body, 12);
        }
        CompoundButton keep = check("把图片保存为票据", true);
        body.addView(keep, new LinearLayout.LayoutParams(-1, -2));
        Ledger current = ledgerStore().load();
        for (Recognizer.Item item : result.items) {
            gap(body, 12);
            Subscription matched = item.match == null ? null : current.subscription(known.get(item.match).id);
            body.addView(scanCard(sheet, item, matched, current, uri, keep));
        }
        hint(body, "识别结果可能有误，保存前请核对金额和日期。");
    }

    /** One recognised item with what can be done with it. */
    private View scanCard(Sheet sheet, Recognizer.Item item, Subscription matched, Ledger current,
                          android.net.Uri uri, CompoundButton keep) {
        LinearLayout card = panel(colors.card, 20);
        String title = matched != null ? matched.title : item.title.isEmpty() ? "未知服务" : item.title;
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(iconView(matched, title, 40), new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout names = column();
        names.addView(label(title, 16, colors.ink, true));
        names.addView(label(matched != null ? "已有订阅" + (item.title.isEmpty() || item.title.equals(matched.title)
                ? "" : "（图中为「" + item.title + "」）") : "新订阅", 12, colors.muted, false));
        LinearLayout.LayoutParams namesParams = new LinearLayout.LayoutParams(0, -2, 1f);
        namesParams.setMarginStart(dp(12));
        header.addView(names, namesParams);
        card.addView(header);

        List<String> facts = new ArrayList<>();
        if (item.amount != null) {
            facts.add(item.currency != null ? money(item.currency, item.amount) : item.amount.toPlainString());
        }
        if (item.cycle != null) {
            facts.add(cycleText(item.cycle, item.every));
        }
        if (item.trial) {
            facts.add("免费试用");
        }
        if (item.date != null) {
            facts.add("扣款 " + item.date);
        }
        if (item.next != null) {
            facts.add((item.trial ? "试用到 " : "下次 ") + item.next);
        }
        if (item.category != null) {
            facts.add(item.category);
        }
        if (!facts.isEmpty()) {
            gap(card, 10);
            card.addView(label(String.join(" · ", facts), 14, colors.ink, false));
        }

        boolean charged = item.date != null && !item.trial && !item.date.isAfter(LocalDate.now());
        Payment existing = null;
        if (matched != null && item.date != null) {
            for (Payment payment : current.paymentsOf(matched.id)) {
                if (payment.date.equals(item.date)) {
                    existing = payment;
                }
            }
        }
        if (matched == null && charged) {
            gap(card, 6);
            card.addView(label("保存订阅时会一并记下 " + item.date + " 的这笔扣款。", 12, colors.muted, false));
        } else if (existing != null) {
            gap(card, 6);
            card.addView(label(item.date + " 的扣款已经记录过。", 12, colors.muted, false));
        }
        gap(card, 12);
        if (matched != null) {
            Payment recorded = existing;
            if (recorded != null) {
                card.addView(action("把图片附到这笔扣款", colors.hero, colors.onHero, () -> {
                    sheet.dismiss();
                    attachFiles(java.util.Collections.singletonList(uri), recorded.id, null);
                }), new LinearLayout.LayoutParams(-1, dp(46)));
            } else {
                card.addView(action("补记这笔扣款", colors.hero, colors.onHero, () -> {
                    sheet.dismiss();
                    backfillFromScan(matched, item, uri, keep.isChecked());
                }), new LinearLayout.LayoutParams(-1, dp(46)));
            }
            gap(card, 8);
            card.addView(action("作为新订阅添加", colors.paper, colors.accent, () -> {
                sheet.dismiss();
                newFromScan(item, uri, keep.isChecked());
            }), new LinearLayout.LayoutParams(-1, dp(46)));
        } else {
            card.addView(action("添加为订阅", colors.hero, colors.onHero, () -> {
                sheet.dismiss();
                newFromScan(item, uri, keep.isChecked());
            }), new LinearLayout.LayoutParams(-1, dp(46)));
        }
        return card;
    }

    private static String cycleText(Subscription.Cycle cycle, int every) {
        try {
            Subscription.Builder probe = new Subscription.Builder();
            probe.title = "?";
            probe.cycle = cycle;
            probe.every = every;
            return probe.build().cycleLabel();
        } catch (IllegalArgumentException ex) {
            return cycle.name();
        }
    }

    /** The editor prefilled from the picture; saving also records the pictured charge and keeps the picture. */
    private void newFromScan(Recognizer.Item item, android.net.Uri uri, boolean keep) {
        editor(null, null, item, saved -> {
            LocalDate charged = item.trial ? null : item.date;
            if (charged != null && !charged.isAfter(LocalDate.now())) {
                String paymentId = Payment.idFor(saved.id, charged);
                boolean recorded = commit(() -> {
                    Ledger current = ledgerStore().load();
                    if (current.payment(paymentId) != null) {
                        // Already recorded, e.g. a renewal due today.
                        return current;
                    }
                    Subscription entry = current.subscription(saved.id);
                    if (entry == null) {
                        throw new IllegalStateException("订阅已删除");
                    }
                    Ledger.Money cost = current.costForManualPayment(entry, rateStore().load());
                    return current.addPayment(new Payment(paymentId, entry.id, entry.title, charged,
                            entry.amount, entry.currency, cost.amount, cost.currency, entry.splitWays, null, false));
                });
                if (recorded) {
                    toast("已添加订阅，并记下 " + charged + " 的扣款");
                    if (keep) {
                        attachFiles(java.util.Collections.singletonList(uri), paymentId, null);
                    }
                    render();
                    return;
                }
            }
            if (keep) {
                // Not tied to a charge: kept with the subscription (订阅资料).
                attachFiles(java.util.Collections.singletonList(uri), saved.id, null);
            }
        });
    }

    /** The 补记扣款 sheet prefilled from the picture; the picture becomes that charge's receipt. */
    private void backfillFromScan(Subscription matched, Recognizer.Item item, android.net.Uri uri, boolean keep) {
        List<Subscription> choices = new ArrayList<>(ledgerStore().load().subscriptions);
        int selected = 0;
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).id.equals(matched.id)) {
                selected = i;
            }
        }
        boolean sameCurrency = item.currency == null || item.currency.equals(matched.currency);
        String note = item.amount != null && !sameCurrency
                ? "图中金额为 " + money(item.currency, item.amount) + "，这个订阅按 " + matched.currency + " 记账，请换算后填写。"
                : null;
        backfillSheet(choices, selected, item.date != null ? item.date : LocalDate.now(),
                sameCurrency ? item.amount : null, note, payment -> {
                    if (keep) {
                        attachFiles(java.util.Collections.singletonList(uri), payment.id, null);
                    }
                    render();
                });
    }

    private static boolean validCurrency(String code) {
        try {
            Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private void confirmDelete(Subscription entry) {
        confirmDelete(entry, null);
    }

    /** Asks before deleting; {@code editor} is the open editor sheet to close afterwards, or null. */
    private void confirmDelete(Subscription entry, Sheet editor) {
        alert().setTitle("删除订阅")
                .setMessage("确定删除“" + entry.title + "”？订阅的附件会一并删除，已有的扣款记录会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, button) -> {
                    RenewalReminder.clearReceipt(this, entry.id);
                    if (commit(() -> ledgerStore().load().removeSubscription(entry.id))) {
                        if (editor != null) {
                            editor.dismiss();
                        }
                        render();
                    }
                }).show();
    }

    private boolean save(Subscription entry, boolean resetReminder) {
        if (resetReminder) {
            RenewalReminder.clearReceipt(this, entry.id);
        }
        if (!commit(() -> ledgerStore().load().upsert(entry, LocalDate.now()))) {
            return false;
        }
        filter = entry.mode == Subscription.Mode.ENDED ? 2 : 0;
        query = "";
        render();
        return true;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SCAN_CAPTURE) {
            if (captured(resultCode)) {
                scan(CaptureProvider.uri());
            }
            return;
        }
        if (requestCode == SCAN_PICK) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                scan(data.getData());
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == PICK_ICON) {
                pickingIcon = null;
                pickingTitle = null;
                pickedIcon = null;
            }
            return;
        }
        if (requestCode == PICK_ICON) {
            finishPickingIcon(data.getData());
        }
    }

    private boolean withinThirtyDays(LocalDate date) {
        return !date.isBefore(today) && !date.isAfter(today.plusDays(30));
    }

    private static String reminderLabel(int days, boolean trial) {
        String event = trial ? "试用结束" : "续费";
        return days < 0 ? "提醒已关闭" : days == 0 ? event + "当天提醒" : event + "前 " + days + " 天提醒";
    }

    /** Index of the preset for this period, or −1 when it needs 自定义. */
    private static int cycleChoice(Subscription.Cycle cycle, int every) {
        for (int i = 0; every == 1 && i < PRESET_CYCLES.length; i++) {
            if (PRESET_CYCLES[i] == cycle) {
                return i;
            }
        }
        return -1;
    }

    private static int customUnit(Subscription.Cycle cycle) {
        for (int i = 0; i < CUSTOM_CYCLES.length; i++) {
            if (CUSTOM_CYCLES[i] == cycle) {
                return i;
            }
        }
        return 2;
    }

    /** Sheet of common services by category; choosing one closes it and passes it on. */
    private void pickService(java.util.function.Consumer<Services.Service> chosen) {
        Sheet sheet = sheet("常见服务").detents(0.7f, 1f);
        LinearLayout body = sheet.body;
        body.addView(label("选择后会填好名称、分类、币种和账单周期。金额和续费日期请按你自己的账单填写。",
                13, colors.muted, false));
        int columns = columns(Math.min(widthDp(), 640) - 40, 150, 10);
        for (Map.Entry<String, List<Services.Service>> group : Services.byCategory().entrySet()) {
            gap(body, 16);
            body.addView(label(group.getKey(), 13, colors.muted, true));
            gap(body, 8);
            List<View> tiles = new ArrayList<>();
            for (Services.Service service : group.getValue()) {
                LinearLayout tile = row();
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setMinimumHeight(dp(52));
                tile.setPadding(dp(12), dp(8), dp(12), dp(8));
                tile.addView(iconView(null, service.title, 32), new LinearLayout.LayoutParams(dp(32), dp(32)));
                TextView title = label(service.title, 14, colors.ink, false);
                title.setMaxLines(2);
                LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1f);
                titleParams.setMarginStart(dp(10));
                tile.addView(title, titleParams);
                tappable(tile, colors.card, 16, () -> {
                    sheet.dismiss();
                    chosen.accept(service);
                });
                tile.setContentDescription(service.title);
                tiles.add(tile);
            }
            LinearLayout grid = column();
            body.addView(grid);
            grid(grid, tiles, columns, 10);
        }
        gap(body, 16);
        sheet.show();
    }

    private static String[] labels(Subscription.Mode[] modes) {
        String[] names = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            names[i] = modes[i].label;
        }
        return names;
    }
}
