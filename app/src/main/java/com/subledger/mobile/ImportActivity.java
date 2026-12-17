package com.subledger.mobile;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入账单: reads a bill exported from 支付宝 or 微信支付, on the device only, and offers the
 * recurring charges it finds as subscriptions, with their past charges as payments. The user ticks
 * which to import and can rename new ones. See {@link BillImport}.
 */
public final class ImportActivity extends LedgerActivity {
    private static final int PICK_BILL = 60;

    private BillImport.Bill bill;
    private List<BillImport.Candidate> candidates = Collections.emptyList();
    private final Map<BillImport.Candidate, Boolean> chosen = new IdentityHashMap<>();
    private final Map<BillImport.Candidate, String> titles = new IdentityHashMap<>();
    private boolean busy;
    private TextView importButton;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        render();
    }

    private void render() {
        TextView headerAction = null;
        if (bill != null && !candidates.isEmpty() && !busy) {
            headerAction = action("导入", colors.hero, colors.onHero, this::importChosen);
            headerAction.setBackground(ripple(colors.hero, 22));
        }
        LinearLayout root = screen("导入账单", headerAction, 760);
        importButton = null;
        if (busy) {
            LinearLayout panel = panel(colors.card, 24);
            LinearLayout line = row();
            line.setGravity(Gravity.CENTER_VERTICAL);
            ProgressBar spinner = new ProgressBar(this);
            spinner.setIndeterminateTintList(ColorStateList.valueOf(colors.accent));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(28), dp(28));
            params.setMarginEnd(dp(14));
            line.addView(spinner, params);
            line.addView(label("正在读取账单…", 15, colors.ink, false));
            panel.addView(line);
            root.addView(panel);
        } else if (bill == null) {
            intro(root);
        } else {
            results(root);
        }
    }

    private void intro(LinearLayout root) {
        LinearLayout lead = panel(colors.tint, 24);
        lead.addView(heading(label("从账单里找出订阅", 18, colors.ink, true)));
        gap(lead, 6);
        lead.addView(label("选择支付宝或微信支付导出的账单，自动找出按周、按月、按年重复的扣款，"
                + "连同以前的扣款记录一起导入。账单只在这台手机上读取，不会上传。", 14, colors.muted, false));
        gap(lead, 14);
        lead.addView(action("选择账单文件", colors.hero, colors.onHero, this::pick), new LinearLayout.LayoutParams(-1, dp(48)));
        root.addView(lead);

        section(root, "怎么导出账单");
        LinearLayout steps = group();
        addRow(steps, step("支付宝", "我的 → 账单 → 右上角「…」→ 开具交易流水证明 → 用于个人对账，"
                + "选好时间范围、填写邮箱。解压密码会通过支付宝消息发给你。"));
        addRow(steps, step("微信支付", "我 → 服务 → 钱包 → 账单 → 右上角「…」或「常见问题」→ 下载账单 → 用于个人对账，"
                + "选好时间范围、填写邮箱。解压密码会由「微信支付」发消息告诉你。"));
        root.addView(steps);
        hint(root, "邮件里的压缩包可以直接选，会询问解压密码；也可以选解压后的 .csv 或 .xlsx 文件。"
                + "时间范围越长，越容易认出按月、按年的扣款；同一份账单重复导入不会重复记账。各 App 版本的菜单名称可能略有不同。");
    }

    private View step(String title, String text) {
        LinearLayout box = column();
        box.setPadding(dp(18), dp(14), dp(18), dp(14));
        box.addView(label(title, 15, colors.ink, true));
        gap(box, 4);
        box.addView(label(text, 14, colors.muted, false));
        return box;
    }

    private void pick() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_BILL);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == PICK_BILL) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                load(data.getData());
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void load(Uri uri) {
        busy = true;
        render();
        new Thread(() -> {
            byte[] data;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IOException("无法读取这个文件");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[64 * 1024];
                for (int count; (count = in.read(buffer)) != -1; ) {
                    out.write(buffer, 0, count);
                    if (out.size() > BillImport.MAX_FILE) {
                        throw new IOException("文件太大。账单文件一般只有几百 KB，请确认选对了文件");
                    }
                }
                data = out.toByteArray();
            } catch (IOException | RuntimeException ex) {
                String message = ex instanceof IOException && ex.getMessage() != null && !ex.getMessage().isEmpty()
                        && ex.getMessage().matches(".*[\\u4e00-\\u9fff].*") ? ex.getMessage() : "无法读取这个文件";
                runOnUiThread(() -> failed(message));
                return;
            }
            runOnUiThread(() -> parse(data, null));
        }, "bill-read").start();
    }

    /** Reads and analyses the bill off the UI thread; asks for the ZIP password when needed. */
    private void parse(byte[] data, String password) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        busy = true;
        render();
        Ledger ledger = ledgerStore().load();
        LocalDate today = LocalDate.now();
        new Thread(() -> {
            try {
                BillImport.Bill read = BillImport.read(data, password);
                List<BillImport.Candidate> found = BillImport.detect(read, ledger, today);
                runOnUiThread(() -> show(read, found));
            } catch (BillImport.PasswordNeeded ex) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        busy = false;
                        render();
                        askPassword(data, ex.wrong);
                    }
                });
            } catch (IOException ex) {
                runOnUiThread(() -> failed(ex.getMessage()));
            } catch (RuntimeException ex) {
                runOnUiThread(() -> failed("无法读取这个文件。请确认是支付宝或微信支付导出的账单"));
            }
        }, "bill-parse").start();
    }

    private void failed(String message) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        busy = false;
        render();
        alert().setTitle("无法导入").setMessage(message).setPositiveButton("好", null).show();
    }

    private void askPassword(byte[] data, boolean wrong) {
        Sheet sheet = sheet("解压密码").detents(0.5f, 1f);
        LinearLayout body = sheet.body;
        TextView note = label(wrong ? "密码不对，请再试一次。"
                : "账单压缩包有密码。支付宝或微信支付在发送邮件时会把密码发给你，通常是 6 位数字。",
                14, wrong ? colors.amber : colors.muted, wrong);
        note.setPadding(dp(4), 0, dp(4), 0);
        body.addView(note);
        EditText field = input("解压密码", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 64);
        addField(body, "密码", field);
        sheet.leading("取消", sheet::dismiss);
        sheet.trailing("解压", () -> {
            String password = field.getText().toString().trim();
            if (password.isEmpty()) {
                field.setError("请输入解压密码");
                return false;
            }
            parse(data, password);
            return true;
        });
        sheet.show();
        field.requestFocus();
    }

    private void show(BillImport.Bill read, List<BillImport.Candidate> found) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        busy = false;
        bill = read;
        candidates = found;
        chosen.clear();
        titles.clear();
        for (BillImport.Candidate candidate : found) {
            chosen.put(candidate, candidate.likely);
            titles.put(candidate, candidate.title);
        }
        render();
    }

    private void results(LinearLayout root) {
        LinearLayout head = panel(colors.card, 24);
        head.addView(heading(label(bill.source + "账单", 18, colors.ink, true)));
        gap(head, 4);
        head.addView(label(bill.from + " 至 " + bill.to + " · 支出 " + bill.expenses() + " 笔", 14, colors.muted, false));
        gap(head, 10);
        head.addView(label(candidates.isEmpty() ? "没有找到重复的扣款。可以换一段时间更长的账单再试。"
                : "找到 " + candidates.size() + " 个可能的订阅。勾选要导入的，新订阅的名称可以直接改。", 14, colors.ink, false));
        gap(head, 12);
        head.addView(action("换一个账单文件", colors.line, colors.accent, this::pick), new LinearLayout.LayoutParams(-1, dp(46)));
        root.addView(head);
        if (candidates.isEmpty()) {
            return;
        }
        Ledger ledger = ledgerStore().load();
        // New suggestions sharing a name are often different plans of one merchant (Apple, Google).
        Map<String, Integer> names = new HashMap<>();
        for (BillImport.Candidate candidate : candidates) {
            if (candidate.matchId == null) {
                names.merge(candidate.title, 1, Integer::sum);
            }
        }
        List<View> cards = new ArrayList<>();
        for (BillImport.Candidate candidate : candidates) {
            Subscription existing = candidate.matchId == null ? null : ledger.subscription(candidate.matchId);
            cards.add(card(candidate, existing, existing == null && names.get(candidate.title) > 1));
        }
        gap(root, 14);
        grid(root, cards, columns(contentWidthDp(760), 320, 12), 12);
        gap(root, 16);
        importButton = action("", colors.hero, colors.onHero, this::importChosen);
        root.addView(importButton, new LinearLayout.LayoutParams(-1, dp(50)));
        updateCount();
        hint(root, "导入的扣款记为「手动记录」，不会改动余额账户。之后可以在订阅详情里修改周期、金额和提醒。");
    }

    private View card(BillImport.Candidate candidate, Subscription existing, boolean duplicate) {
        boolean done = candidate.matchId != null && candidate.unrecorded.isEmpty();
        if (done) {
            chosen.put(candidate, false);
        }
        LinearLayout card = panel(colors.card, 22);
        card.setPadding(dp(10), dp(12), dp(16), dp(14));
        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(checkMark(chosen.get(candidate)));
        FrameLayout markBox = new FrameLayout(this);
        markBox.addView(mark, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        markBox.setBackground(ripple(Color.TRANSPARENT, 22));
        top.addView(markBox, new LinearLayout.LayoutParams(dp(44), dp(44)));
        String name = existing != null ? existing.title : candidate.title;
        ImageView icon = iconView(existing, name, 40);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconParams.setMarginStart(dp(2));
        iconParams.setMarginEnd(dp(10));
        top.addView(icon, iconParams);
        if (existing != null) {
            TextView title = label(existing.title, 16, colors.ink, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        } else {
            EditText field = input("名称", titles.get(candidate), InputType.TYPE_CLASS_TEXT, 100);
            field.setContentDescription("订阅名称");
            field.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence text, int start, int count, int after) { }

                @Override
                public void onTextChanged(CharSequence text, int start, int before, int count) { }

                @Override
                public void afterTextChanged(Editable text) {
                    titles.put(candidate, text.toString());
                }
            });
            top.addView(field, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        card.addView(top);

        LinearLayout text = column();
        text.setPadding(dp(56), dp(8), 0, 0);
        String seen = candidate.charges.size() == 1 ? "账单里出现 1 次（" + candidate.last() + "）"
                : "出现 " + candidate.charges.size() + " 次（" + candidate.charges.get(0).date + " 至 " + candidate.last() + "）";
        text.addView(label(candidate.cycle.label + " · " + money(BillImport.CURRENCY, candidate.amount) + " · " + seen,
                13, colors.ink, false));
        TextView origin = label("账单原文：" + candidate.counterparty
                + (candidate.item.isEmpty() || "/".equals(candidate.item) ? "" : " · " + candidate.item), 12, colors.muted, false);
        origin.setMaxLines(2);
        origin.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(origin);
        gap(text, 6);
        String status;
        int color = colors.accent;
        if (existing != null) {
            status = done ? "已有这个订阅，账单里的扣款都已记录" : "已有这个订阅，补记 " + candidate.unrecorded.size() + " 笔扣款";
            color = done ? colors.muted : colors.accent;
        } else if (candidate.stopped) {
            status = "最近一次之后没有再扣款，可能已停止；导入后标为「已停止」";
            color = colors.amber;
        } else {
            status = "新订阅，下次续费 " + candidate.next + " · 补记 " + candidate.charges.size() + " 笔扣款";
        }
        text.addView(label(status, 13, color, true));
        if (candidate.utility && existing == null) {
            text.addView(label("像是水电燃气、话费、物业这类生活缴费，不是订阅的话不用勾。", 12, colors.muted, false));
        } else if (candidate.guessed && !done) {
            text.addView(label((!candidate.likely && candidate.charges.size() == 1 ? "只出现 1 次，不一定是订阅；" : "")
                    + "周期是推测的，导入后可以在编辑里修改。", 12, colors.muted, false));
        } else if (!candidate.likely && !candidate.stopped && existing == null) {
            text.addView(label("只重复了 " + candidate.charges.size() + " 次，可能不是订阅。", 12, colors.muted, false));
        }
        if (duplicate) {
            text.addView(label("同一商家还有别的金额，可能是不同的订阅，建议改个名字区分。", 12, colors.amber, false));
        }
        card.addView(text);

        if (done) {
            mark.setAlpha(0.35f);
            markBox.setEnabled(false);
            markBox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        } else {
            View.OnClickListener toggle = view -> {
                boolean on = !chosen.get(candidate);
                chosen.put(candidate, on);
                mark.setImageDrawable(checkMark(on));
                markBox.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED);
                updateCount();
            };
            markBox.setOnClickListener(toggle);
            card.setOnClickListener(toggle);
            markBox.setContentDescription("导入「" + name + "」");
            markBox.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setCheckable(true);
                    info.setChecked(Boolean.TRUE.equals(chosen.get(candidate)));
                }
            });
        }
        return card;
    }

    private void updateCount() {
        int count = 0;
        for (BillImport.Candidate candidate : candidates) {
            if (Boolean.TRUE.equals(chosen.get(candidate))) {
                count++;
            }
        }
        if (importButton != null) {
            importButton.setText(count == 0 ? "勾选要导入的订阅" : "导入 " + count + " 项");
        }
    }

    private void importChosen() {
        List<BillImport.Choice> choices = new ArrayList<>();
        int created = 0, charges = 0;
        for (BillImport.Candidate candidate : candidates) {
            if (!Boolean.TRUE.equals(chosen.get(candidate))) {
                continue;
            }
            String title = titles.get(candidate).trim();
            if (candidate.matchId == null && title.isEmpty()) {
                toast("请填写订阅名称");
                return;
            }
            choices.add(new BillImport.Choice(candidate, title));
            if (candidate.matchId == null) {
                created++;
            }
            charges += candidate.unrecorded.size();
        }
        if (choices.isEmpty()) {
            toast("请先勾选要导入的订阅");
            return;
        }
        Rates rates = rateStore().load();
        LocalDate today = LocalDate.now();
        if (commit(() -> BillImport.apply(ledgerStore().load(), choices, rates, today))) {
            toast(created > 0 ? "已导入 " + created + " 个订阅，补记 " + charges + " 笔扣款" : "已补记 " + charges + " 笔扣款");
            finish();
        }
    }
}
