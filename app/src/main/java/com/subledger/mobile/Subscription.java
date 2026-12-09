package com.subledger.mobile;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Immutable subscription. Build and copy instances with {@link Builder}; the constructor validates. */
final class Subscription {
    static final int MAX_PRICES = 50;
    static final int MAX_SPLIT = 99;
    static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999");

    /**
     * The unit of a billing period; {@link #every} multiplies it. Day-based units step by days,
     * the others by calendar months (so a monthly bill on the 31st falls on the last day of
     * shorter months).
     */
    enum Cycle {
        DAILY("每天", "天"), WEEKLY("每周", "周"), MONTHLY("每月", "个月"), QUARTERLY("每季", "季"),
        HALF_YEARLY("每半年", "半年"), YEARLY("每年", "年");

        /** The period when {@link #every} is 1, e.g. "每月". */
        final String label;
        /** The unit after a count, e.g. "个月" in "每 2 个月". */
        final String unit;

        Cycle(String label, String unit) {
            this.label = label;
            this.unit = unit;
        }

        boolean byDays() {
            return this == DAILY || this == WEEKLY;
        }

        int days() {
            switch (this) {
                case DAILY: return 1;
                case WEEKLY: return 7;
                default: throw new IllegalStateException("Month-based cycle");
            }
        }

        int months() {
            switch (this) {
                case MONTHLY: return 1;
                case QUARTERLY: return 3;
                case HALF_YEARLY: return 6;
                case YEARLY: return 12;
                default: throw new IllegalStateException("Day-based cycle");
            }
        }
    }

    /** Longest billing periods: ten years for day-based units, a hundred for month-based ones. */
    static final int MAX_PERIOD_DAYS = 3660;
    static final int MAX_PERIOD_MONTHS = 1200;

    enum Mode {
        AUTO("自动续费"), MANUAL("手动续费"), ENDED("已停止");

        final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    /** A previous price, which applied until {@link #until}. */
    static final class PricePoint {
        final LocalDate until;
        final BigDecimal amount;
        final String currency;

        PricePoint(LocalDate until, BigDecimal amount, String currency) {
            this.until = until;
            this.currency = validMoney(amount, currency, false);
            this.amount = amount;
        }
    }

    final String id, title, currency, payment, note, category;
    final BigDecimal amount;
    final LocalDate anchor;
    /**
     * The billing period is {@code every} × {@link #cycle}. Always canonical: whole weeks are
     * WEEKLY, whole years YEARLY, 3 and 6 months QUARTERLY and HALF_YEARLY with every = 1, so
     * equal periods compare and display the same.
     */
    final Cycle cycle;
    final int every;
    final Mode mode;
    /** Days before a renewal to remind, -1 when off. */
    final int reminderDays;
    /**
     * Optional real cost per billing period, e.g. what a prepaid gift-card balance actually cost.
     * Both are null when not set.
     */
    final BigDecimal cost;
    final String costCurrency;
    /** Free trial: {@link #anchor} is the day the trial ends and the first charge happens. */
    final boolean trial;
    /** People sharing the bill, including the user. Statistics count 1/splitWays of the cost. */
    final int splitWays;
    /** Balance account the bill is paid from, or null. */
    final String walletId;
    /** Earlier prices, oldest first. */
    final List<PricePoint> prices;
    /**
     * Auto-renewal charges up to and including this date are in the payment history.
     * Null until tracking starts; see {@link Ledger#recordDue}.
     */
    final LocalDate recordedThrough;
    /**
     * Icon overrides, each null when automatic (see {@link Icons#badge}): badge text, badge colour
     * as RGB, a built-in {@link Symbols} key shown instead of the text, and the id of a square
     * picture stored as {@code <id>.jpg} next to the attachments. A picture wins over the symbol,
     * and the symbol over the text.
     */
    final String iconText;
    final Integer iconColor;
    final String iconSymbol;
    final String iconImage;

    private Subscription(Builder b) {
        UUID.fromString(b.id);
        if (b.walletId != null) {
            UUID.fromString(b.walletId);
        }
        if (b.iconImage != null && !(b.iconImage.toLowerCase(Locale.ROOT) + ".jpg").matches(Attachment.FILE_PATTERN)) {
            throw new IllegalArgumentException("图标图片无效");
        }
        if (b.iconColor != null && (b.iconColor < 0 || b.iconColor > 0xFFFFFF)) {
            throw new IllegalArgumentException("图标颜色无效");
        }
        if (b.iconSymbol != null && Symbols.find(b.iconSymbol) == null) {
            throw new IllegalArgumentException("图标无效");
        }
        if (b.title.trim().isEmpty() || b.title.length() > 100 || b.payment.length() > 120
                || b.note.length() > 500 || b.category.length() > 30
                || b.anchor.getYear() < 1900 || b.anchor.getYear() > 9998
                || b.reminderDays < -1 || b.reminderDays > 90
                || b.splitWays < 1 || b.splitWays > MAX_SPLIT || b.prices.size() > MAX_PRICES) {
            throw new IllegalArgumentException("订阅字段超出范围");
        }
        long length = b.cycle.byDays() ? (long) b.cycle.days() * b.every : (long) b.cycle.months() * b.every;
        if (b.every < 1 || length > (b.cycle.byDays() ? MAX_PERIOD_DAYS : MAX_PERIOD_MONTHS)) {
            throw new IllegalArgumentException("账单周期超出范围");
        }
        if ((b.cost == null) != (b.costCurrency == null)) {
            throw new IllegalArgumentException("实际成本需要同时填写金额和币种");
        }
        currency = validMoney(b.amount, b.currency, false);
        costCurrency = b.cost == null ? null : validMoney(b.cost, b.costCurrency, false);
        id = b.id;
        title = b.title.trim();
        amount = b.amount;
        anchor = b.anchor;
        if (b.cycle.byDays()) {
            cycle = length % 7 == 0 ? Cycle.WEEKLY : Cycle.DAILY;
            every = (int) (length % 7 == 0 ? length / 7 : length);
        } else if (length % 12 == 0) {
            cycle = Cycle.YEARLY;
            every = (int) (length / 12);
        } else if (length == 6 || length == 3) {
            cycle = length == 6 ? Cycle.HALF_YEARLY : Cycle.QUARTERLY;
            every = 1;
        } else {
            cycle = Cycle.MONTHLY;
            every = (int) length;
        }
        mode = b.mode;
        reminderDays = b.reminderDays;
        payment = b.payment.trim();
        note = b.note.trim();
        category = b.category.trim();
        cost = b.cost;
        trial = b.trial;
        splitWays = b.splitWays;
        walletId = b.walletId;
        prices = Collections.unmodifiableList(new ArrayList<>(b.prices));
        recordedThrough = b.recordedThrough;
        iconText = Icons.validText(b.iconText);
        iconColor = b.iconColor;
        iconSymbol = b.iconSymbol;
        iconImage = b.iconImage == null ? null : b.iconImage.toLowerCase(Locale.ROOT);
    }

    /** Mutable field bag for creating and copying subscriptions. */
    static final class Builder {
        String id = UUID.randomUUID().toString();
        String title = "", currency = "CNY", payment = "", note = "", category = "";
        BigDecimal amount = BigDecimal.ZERO;
        LocalDate anchor = LocalDate.now();
        Cycle cycle = Cycle.MONTHLY;
        int every = 1;
        Mode mode = Mode.AUTO;
        int reminderDays = -1;
        BigDecimal cost;
        String costCurrency;
        boolean trial;
        int splitWays = 1;
        String walletId;
        List<PricePoint> prices = new ArrayList<>();
        LocalDate recordedThrough;
        String iconText;
        Integer iconColor;
        String iconSymbol;
        String iconImage;

        Subscription build() {
            return new Subscription(this);
        }
    }

    Builder toBuilder() {
        Builder b = new Builder();
        b.id = id;
        b.title = title;
        b.currency = currency;
        b.payment = payment;
        b.note = note;
        b.category = category;
        b.amount = amount;
        b.anchor = anchor;
        b.cycle = cycle;
        b.every = every;
        b.mode = mode;
        b.reminderDays = reminderDays;
        b.cost = cost;
        b.costCurrency = costCurrency;
        b.trial = trial;
        b.splitWays = splitWays;
        b.walletId = walletId;
        b.prices = new ArrayList<>(prices);
        b.recordedThrough = recordedThrough;
        b.iconText = iconText;
        b.iconColor = iconColor;
        b.iconSymbol = iconSymbol;
        b.iconImage = iconImage;
        return b;
    }

    /**
     * Returns the normalized currency code, or throws if the amount does not fit it.
     * Negative amounts are only allowed when {@code signed}.
     */
    static String validMoney(BigDecimal amount, String currency, boolean signed) {
        String code = Currency.getInstance(currency.trim().toUpperCase(Locale.ROOT)).getCurrencyCode();
        if ((!signed && amount.signum() < 0) || amount.scale() < 0
                || amount.scale() > Math.max(0, Currency.getInstance(code).getDefaultFractionDigits())
                || amount.abs().compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("金额或小数位与币种不符");
        }
        return code;
    }

    /** File name of the icon picture, or null when the subscription uses a badge. */
    String iconFile() {
        return iconImage == null ? null : iconImage + ".jpg";
    }

    boolean hasCost() {
        return cost != null;
    }

    /** "每月", or "每 2 年" when the period is a multiple. */
    String cycleLabel() {
        return every == 1 ? cycle.label : "每 " + every + " " + cycle.unit;
    }

    /** Rough length of a billing period in days, for ordering periods. */
    double periodDays() {
        return cycle.byDays() ? cycle.days() * every : cycle.months() * every * 30.436875;
    }

    LocalDate occurrence(long index) {
        if (cycle.byDays()) {
            return anchor.plusDays(index * cycle.days() * every);
        }
        return anchor.plusMonths(index * cycle.months() * every);
    }

    long indexOnOrAfter(LocalDate date) {
        if (!anchor.isBefore(date)) {
            return 0;
        }
        long index = cycle.byDays()
                ? ChronoUnit.DAYS.between(anchor, date) / ((long) cycle.days() * every)
                : ChronoUnit.MONTHS.between(YearMonth.from(anchor), YearMonth.from(date)) / ((long) cycle.months() * every);
        return occurrence(index).isBefore(date) ? index + 1 : index;
    }

    LocalDate nextDate(LocalDate today) {
        return mode == Mode.AUTO ? occurrence(indexOnOrAfter(today)) : anchor;
    }

    /**
     * The latest renewal on or before {@code today}, i.e. the billing period that is running now,
     * or null when there has been none yet (including trials and ended subscriptions).
     */
    LocalDate lastDue(LocalDate today) {
        if (trial) {
            return null;
        }
        if (mode == Mode.AUTO) {
            long index = indexOnOrAfter(today);
            LocalDate date = occurrence(index);
            return !date.isAfter(today) ? date : index == 0 ? null : occurrence(index - 1);
        }
        if (mode == Mode.MANUAL) {
            // The anchor is the next renewal, so the running period started one cycle earlier.
            LocalDate previous = occurrence(-1);
            return previous.isAfter(today) ? null : previous;
        }
        return null;
    }

    /**
     * Scheduled billing dates on or before {@code today}, newest first, at most {@code count}: when
     * the earlier periods were (or would have been) charged, also before the anchor, so periods from
     * before the subscription was entered here can be backfilled. Manual and ended subscriptions
     * start one cycle before the anchor (the anchor is their next date); trials have none.
     */
    List<LocalDate> pastDues(LocalDate today, int count) {
        List<LocalDate> dates = new ArrayList<>();
        if (trial) {
            return dates;
        }
        long index = mode == Mode.AUTO ? indexOnOrAfter(today) : -1;
        LocalDate first = occurrence(index);
        if (first.isAfter(today)) {
            // Jump back over a far-future anchor at once, then step to the last date on or before today.
            index -= cycle.byDays()
                    ? ChronoUnit.DAYS.between(today, first) / ((long) cycle.days() * every)
                    : ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(first)) / ((long) cycle.months() * every);
            while (occurrence(index).isAfter(today)) {
                index--;
            }
        }
        for (; dates.size() < count; index--) {
            LocalDate date = occurrence(index);
            if (date.getYear() < 1900) {
                break;
            }
            dates.add(date);
        }
        return dates;
    }

    /**
     * The bill in force on {@code date}: the old price from {@link #prices} if it changed after that
     * date, else the current one ({@code until} is null then).
     */
    PricePoint priceOn(LocalDate date) {
        PricePoint found = null;
        for (PricePoint price : prices) {
            if (date.isBefore(price.until) && (found == null || price.until.isBefore(found.until))) {
                found = price;
            }
        }
        return found != null ? found : new PricePoint(null, amount, currency);
    }

    /** Monthly estimate of the bill, in {@link #currency}. */
    BigDecimal monthlyEstimate() {
        return perMonth(amount);
    }

    /** Converts a per-period value into a monthly estimate for this cycle. */
    BigDecimal perMonth(BigDecimal value) {
        switch (cycle) {
            // 365 days and 52 weeks a year.
            case DAILY: return value.multiply(BigDecimal.valueOf(365))
                    .divide(BigDecimal.valueOf(12L * every), MathContext.DECIMAL128);
            case WEEKLY: return value.multiply(BigDecimal.valueOf(52))
                    .divide(BigDecimal.valueOf(12L * every), MathContext.DECIMAL128);
            default:
                int months = cycle.months() * every;
                return months == 1 ? value : value.divide(BigDecimal.valueOf(months), MathContext.DECIMAL128);
        }
    }

    /** The user's part of {@code value} when the bill is shared. */
    BigDecimal myShare(BigDecimal value) {
        return splitWays == 1 ? value : value.divide(BigDecimal.valueOf(splitWays), MathContext.DECIMAL128);
    }

    /** Copy with a new anchor date, keeping every other field. */
    Subscription withAnchor(LocalDate date) {
        Builder b = toBuilder();
        b.anchor = date;
        return b.build();
    }
}
