package com.subledger.mobile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Three-way merge of two devices' ledgers against {@code base}, the last state both agreed on.
 * What only one side changed (added, edited or deleted) is taken from that side. When both did:
 * different fields of a subscription are combined, the same field takes this device's value, and an
 * edit beats a deletion. Balances add up both sides' changes, counting a charge or top-up recorded
 * on both devices once. Without a base (first sync) nothing counts as deleted and the cloud's
 * version of a shared record wins.
 */
final class SyncMerge {
    private final Ledger base, local, remote;
    /** Per wallet, corrections for changes that both sides' balances contain. */
    private final Map<String, BigDecimal> twice = new LinkedHashMap<>();

    private SyncMerge(Ledger base, Ledger local, Ledger remote) {
        this.base = base;
        this.local = local;
        this.remote = remote;
    }

    /** {@code base} is null on the first sync. Record due charges on the result before saving it. */
    static Ledger merge(Ledger base, Ledger local, Ledger remote) {
        if (base == null) {
            return new SyncMerge(Ledger.empty(), local, remote).run();
        }
        return new SyncMerge(base, rewind(base, local, remote), rewind(base, remote, local)).run();
    }

    /**
     * Takes back charges that {@code side} recorded automatically without knowing that the other
     * side had stopped, deleted or repriced the subscription. If it still renews automatically, the
     * charges are recorded again on the merged terms. The other device had recorded everything due
     * when it made its change, so charges it knows too are real and stay, as do those with a receipt.
     */
    private static Ledger rewind(Ledger base, Ledger side, Ledger other) {
        Set<String> removed = new HashSet<>();
        Map<String, Wallet> wallets = byId(side.wallets, wallet -> wallet.id);
        List<Subscription> entries = new ArrayList<>();
        Map<String, Integer> files = side.attachmentCounts();
        for (Subscription entry : side.subscriptions) {
            Subscription before = base.subscription(entry.id);
            Subscription changed = other.subscription(entry.id);
            if (before == null || before.mode != Subscription.Mode.AUTO || before.recordedThrough == null
                    || changed != null && terms(changed).equals(terms(before))) {
                entries.add(entry);
                continue;
            }
            boolean any = false;
            for (Payment payment : side.paymentsOf(entry.id)) {
                if (!payment.auto || files.containsKey(payment.id)
                        || base.payment(payment.id) != null || other.payment(payment.id) != null) {
                    continue;
                }
                any = true;
                removed.add(payment.id);
                Wallet wallet = payment.walletId == null ? null : wallets.get(payment.walletId);
                if (wallet != null && wallet.currency.equals(payment.currency)) {
                    wallets.put(wallet.id, wallet.withBalance(wallet.balance.add(payment.amount)));
                }
            }
            if (any) {
                Subscription.Builder b = entry.toBuilder();
                b.recordedThrough = before.recordedThrough;
                // The first charge had ended the trial.
                b.trial = entry.trial || before.trial && entry.anchor.equals(before.anchor);
                entry = b.build();
            }
            entries.add(entry);
        }
        if (removed.isEmpty()) {
            return side;
        }
        List<Payment> payments = new ArrayList<>(side.payments);
        payments.removeIf(payment -> removed.contains(payment.id));
        return new Ledger(entries, new ArrayList<>(wallets.values()), payments, side.topUps, side.attachments);
    }

    /** What decides when and how much a subscription charges. */
    private static List<Object> terms(Subscription entry) {
        return Arrays.asList(entry.amount, entry.currency, entry.mode, entry.anchor, entry.cycle, entry.every,
                entry.cost, entry.costCurrency, entry.splitWays, entry.walletId);
    }

    private Ledger run() {
        // Owners that got a new file on one side survive a deletion on the other.
        Set<String> localFiles = newFileOwners(local);
        Set<String> remoteFiles = newFileOwners(remote);

        Map<String, Subscription> subscriptions = join(base.subscriptions, local.subscriptions, remote.subscriptions,
                entry -> entry.id, new Rule<Subscription>() {
                    public boolean survives(Subscription before, Subscription now, boolean isLocal) {
                        return !edits(before).equals(edits(now))
                                || (isLocal ? localFiles : remoteFiles).contains(now.id);
                    }

                    public Subscription both(Subscription before, Subscription mine, Subscription theirs) {
                        return combine(before, mine, theirs);
                    }
                });

        Map<String, Payment> payments = join(base.payments, local.payments, remote.payments,
                payment -> payment.id, new Rule<Payment>() {
                    public boolean survives(Payment before, Payment now, boolean isLocal) {
                        return !facts(before).equals(facts(now))
                                || (isLocal ? localFiles : remoteFiles).contains(now.id);
                    }

                    public Payment both(Payment before, Payment mine, Payment theirs) {
                        return choose(before, mine, theirs);
                    }
                });

        Map<String, TopUp> topUps = join(base.topUps, local.topUps, remote.topUps, topUp -> topUp.id,
                new Rule<TopUp>() {
                    public boolean survives(TopUp before, TopUp now, boolean isLocal) {
                        // Gone together with its wallet, which may be kept after all.
                        return (isLocal ? remote : local).wallet(now.walletId) == null
                                || (isLocal ? localFiles : remoteFiles).contains(now.id);
                    }

                    public TopUp both(TopUp before, TopUp mine, TopUp theirs) {
                        if (before == null) {
                            twice.merge(theirs.walletId, theirs.amount.negate(), BigDecimal::add);
                        }
                        return theirs;
                    }
                });
        for (TopUp topUp : base.topUps) {
            if (!topUps.containsKey(topUp.id)
                    && local.wallet(topUp.walletId) != null && remote.wallet(topUp.walletId) != null
                    && !contains(local, topUp) && !contains(remote, topUp)) {
                twice.merge(topUp.walletId, topUp.amount, BigDecimal::add);
            }
        }

        Map<String, Wallet> wallets = join(base.wallets, local.wallets, remote.wallets, wallet -> wallet.id,
                new Rule<Wallet>() {
                    public boolean survives(Wallet before, Wallet now, boolean isLocal) {
                        if (!before.name.equals(now.name)) {
                            return true;
                        }
                        for (TopUp topUp : (isLocal ? local : remote).topUpsOf(now.id)) {
                            if (!contains(base, topUp)) {
                                return true;
                            }
                        }
                        return false;
                    }

                    public Wallet both(Wallet before, Wallet mine, Wallet theirs) {
                        if (before == null) {
                            return theirs;
                        }
                        boolean costChanged = !cost(mine).equals(cost(before));
                        Wallet cost = costChanged ? mine : theirs;
                        BigDecimal balance = theirs.balance.add(mine.balance).subtract(before.balance)
                                .add(twice.getOrDefault(mine.id, BigDecimal.ZERO));
                        return new Wallet(mine.id, field(before.name, mine.name, theirs.name), mine.currency,
                                balance, cost.unitCost, cost.costCurrency);
                    }
                });

        Map<String, Attachment> attachments = join(base.attachments, local.attachments, remote.attachments,
                attachment -> attachment.id, new Rule<Attachment>() {
                    public boolean survives(Attachment before, Attachment now, boolean isLocal) {
                        // Moved here, or gone there only because its owner is; orphans are dropped below.
                        return !before.ownerId.equals(now.ownerId) || !owns(isLocal ? remote : local, before.ownerId);
                    }

                    public Attachment both(Attachment before, Attachment mine, Attachment theirs) {
                        return before == null || mine.ownerId.equals(before.ownerId) ? theirs : mine;
                    }
                });

        List<Subscription> entries = new ArrayList<>();
        for (Subscription entry : subscriptions.values()) {
            if (entry.walletId != null && !wallets.containsKey(entry.walletId)) {
                Subscription.Builder b = entry.toBuilder();
                b.walletId = null;
                entry = b.build();
            }
            entries.add(entry);
        }
        return new Ledger(entries, new ArrayList<>(wallets.values()), new ArrayList<>(payments.values()),
                new ArrayList<>(topUps.values()), new ArrayList<>(attachments.values()));
    }

    // --- Records ------------------------------------------------------------------------------

    private Subscription combine(Subscription before, Subscription mine, Subscription theirs) {
        Subscription.Builder b = theirs.toBuilder();
        if (before != null) {
            b.title = field(before.title, mine.title, theirs.title);
            b.payment = field(before.payment, mine.payment, theirs.payment);
            b.note = field(before.note, mine.note, theirs.note);
            b.category = field(before.category, mine.category, theirs.category);
            b.mode = field(before.mode, mine.mode, theirs.mode);
            b.reminderDays = field(before.reminderDays, mine.reminderDays, theirs.reminderDays);
            b.trial = field(before.trial, mine.trial, theirs.trial);
            b.splitWays = field(before.splitWays, mine.splitWays, theirs.splitWays);
            b.walletId = field(before.walletId, mine.walletId, theirs.walletId);
            b.anchor = field(before.anchor, mine.anchor, theirs.anchor);
            if (mine.mode == Subscription.Mode.MANUAL && theirs.mode == Subscription.Mode.MANUAL
                    && !mine.anchor.equals(before.anchor) && theirs.anchor.isAfter(mine.anchor)) {
                // Both recorded renewals: the one further ahead.
                b.anchor = theirs.anchor;
            }
            // Fields that only make sense together come from one side.
            if (!period(mine).equals(period(before))) {
                b.cycle = mine.cycle;
                b.every = mine.every;
            }
            if (!price(mine).equals(price(before))) {
                b.amount = mine.amount;
                b.currency = mine.currency;
                b.prices = new ArrayList<>(mine.prices);
            }
            if (!cost(mine).equals(cost(before))) {
                b.cost = mine.cost;
                b.costCurrency = mine.costCurrency;
            }
            if (!icon(mine).equals(icon(before))) {
                b.iconText = mine.iconText;
                b.iconColor = mine.iconColor;
                b.iconSymbol = mine.iconSymbol;
                b.iconImage = mine.iconImage;
            }
        }
        b.recordedThrough = later(mine.recordedThrough, theirs.recordedThrough);
        return b.build();
    }

    private Payment choose(Payment before, Payment mine, Payment theirs) {
        if (before != null) {
            return facts(mine).equals(facts(before)) ? theirs : mine;
        }
        // The same renewal recorded on both devices. Normally the cloud's stays; this device's does
        // when only it knew the current price. The other one's deduction is given back.
        Subscription old = base.subscription(mine.subscriptionId);
        Subscription here = local.subscription(mine.subscriptionId);
        Subscription there = remote.subscription(mine.subscriptionId);
        boolean keepMine = old != null && here != null && there != null
                && !terms(here).equals(terms(old)) && terms(there).equals(terms(old));
        Payment dropped = keepMine ? theirs : mine;
        if (dropped.walletId != null) {
            twice.merge(dropped.walletId, dropped.amount, BigDecimal::add);
        }
        return keepMine ? mine : theirs;
    }

    private static List<Object> price(Subscription entry) {
        List<Object> values = new ArrayList<>(Arrays.asList(entry.amount, entry.currency));
        for (Subscription.PricePoint price : entry.prices) {
            values.addAll(Arrays.asList(price.until, price.amount, price.currency));
        }
        return values;
    }

    private static List<Object> period(Subscription entry) {
        return Arrays.asList(entry.cycle, entry.every);
    }

    private static List<Object> cost(Subscription entry) {
        return Arrays.asList(entry.cost, entry.costCurrency);
    }

    private static List<Object> cost(Wallet wallet) {
        return Arrays.asList(wallet.unitCost, wallet.costCurrency);
    }

    private static List<Object> icon(Subscription entry) {
        return Arrays.asList(entry.iconText, entry.iconColor, entry.iconSymbol, entry.iconImage);
    }

    /** What the user edits; leaves out {@code recordedThrough} and {@code trial}, which also change by themselves. */
    private static List<Object> edits(Subscription entry) {
        return Arrays.asList(terms(entry), price(entry), icon(entry), entry.title, entry.payment, entry.note,
                entry.category, entry.reminderDays);
    }

    private static List<Object> facts(Payment payment) {
        return Arrays.asList(payment.subscriptionId, payment.title, payment.date, payment.amount, payment.currency,
                payment.cost, payment.costCurrency, payment.splitWays, payment.walletId, payment.auto);
    }

    private Set<String> newFileOwners(Ledger side) {
        Set<String> owners = new HashSet<>();
        for (Attachment attachment : side.attachments) {
            Attachment before = base.attachment(attachment.id);
            if (before == null || !before.ownerId.equals(attachment.ownerId)) {
                owners.add(attachment.ownerId);
            }
        }
        return owners;
    }

    private static boolean contains(Ledger ledger, TopUp topUp) {
        for (TopUp other : ledger.topUps) {
            if (other.id.equals(topUp.id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean owns(Ledger ledger, String owner) {
        if (ledger.subscription(owner) != null || ledger.payment(owner) != null) {
            return true;
        }
        for (TopUp topUp : ledger.topUps) {
            if (topUp.id.equals(owner)) {
                return true;
            }
        }
        return false;
    }

    // --- Generic ------------------------------------------------------------------------------

    private interface Key<T> {
        String of(T value);
    }

    private interface Rule<T> {
        /** Whether a record the other side deleted stays because of what happened to it here. */
        boolean survives(T before, T now, boolean isLocal);

        /** Combines a record both sides have; {@code before} is null when both added it. */
        T both(T before, T mine, T theirs);
    }

    /** In the cloud's order, then what only this device has, so that all devices end up with the same order. */
    private static <T> Map<String, T> join(List<T> base, List<T> local, List<T> remote, Key<T> key, Rule<T> rule) {
        Map<String, T> before = byId(base, key);
        Map<String, T> mine = byId(local, key);
        Map<String, T> theirs = byId(remote, key);
        Map<String, T> result = new LinkedHashMap<>();
        for (Map.Entry<String, T> entry : theirs.entrySet()) {
            String id = entry.getKey();
            if (mine.containsKey(id)) {
                result.put(id, rule.both(before.get(id), mine.get(id), entry.getValue()));
            } else if (!before.containsKey(id) || rule.survives(before.get(id), entry.getValue(), false)) {
                result.put(id, entry.getValue());
            }
        }
        for (Map.Entry<String, T> entry : mine.entrySet()) {
            String id = entry.getKey();
            if (!theirs.containsKey(id)
                    && (!before.containsKey(id) || rule.survives(before.get(id), entry.getValue(), true))) {
                result.put(id, entry.getValue());
            }
        }
        return result;
    }

    private static <T> Map<String, T> byId(List<T> list, Key<T> key) {
        Map<String, T> map = new LinkedHashMap<>();
        for (T value : list) {
            map.put(key.of(value), value);
        }
        return map;
    }

    private static <T> T field(T before, T mine, T theirs) {
        return Objects.equals(before, mine) ? theirs : mine;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a == null ? b : b == null || a.isAfter(b) ? a : b;
    }
}
