package com.subledger.mobile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Common services offered when adding a subscription: the name, category, usual billing currency
 * and cycle. Never a price (prices differ by plan and region and change; the user types theirs).
 * Every name matches an {@link Icons#PRESETS} keyword, so the badge shows the brand colour.
 */
final class Services {
    static final class Service {
        final String title, category, currency;
        final Subscription.Cycle cycle;

        Service(String title, String category, String currency, Subscription.Cycle cycle) {
            this.title = title;
            this.category = category;
            this.currency = currency;
            this.cycle = cycle;
        }
    }

    private static final Subscription.Cycle MONTH = Subscription.Cycle.MONTHLY;
    private static final Subscription.Cycle YEAR = Subscription.Cycle.YEARLY;

    static final List<Service> ALL = Collections.unmodifiableList(Arrays.asList(
            new Service("爱奇艺 VIP", "影音", "CNY", MONTH),
            new Service("腾讯视频 VIP", "影音", "CNY", MONTH),
            new Service("优酷 VIP", "影音", "CNY", MONTH),
            new Service("芒果 TV", "影音", "CNY", MONTH),
            new Service("哔哩哔哩大会员", "影音", "CNY", MONTH),
            new Service("Netflix", "影音", "USD", MONTH),
            new Service("YouTube Premium", "影音", "USD", MONTH),
            new Service("Disney+", "影音", "USD", MONTH),
            new Service("QQ 音乐", "音乐", "CNY", MONTH),
            new Service("网易云音乐", "音乐", "CNY", MONTH),
            new Service("Apple Music", "音乐", "CNY", MONTH),
            new Service("Spotify", "音乐", "USD", MONTH),
            new Service("iCloud+", "云存储", "CNY", MONTH),
            new Service("百度网盘", "云存储", "CNY", MONTH),
            new Service("Google One", "云存储", "USD", MONTH),
            new Service("Dropbox", "云存储", "USD", MONTH),
            new Service("ChatGPT Plus", "AI", "USD", MONTH),
            new Service("Claude Pro", "AI", "USD", MONTH),
            new Service("Gemini", "AI", "USD", MONTH),
            new Service("Perplexity Pro", "AI", "USD", MONTH),
            new Service("Midjourney", "AI", "USD", MONTH),
            new Service("Cursor", "AI", "USD", MONTH),
            new Service("GitHub Copilot", "AI", "USD", MONTH),
            new Service("WPS 会员", "办公", "CNY", YEAR),
            new Service("Microsoft 365", "办公", "CNY", YEAR),
            new Service("Notion", "办公", "USD", MONTH),
            new Service("Adobe Creative Cloud", "工具", "CNY", MONTH),
            new Service("JetBrains", "工具", "USD", YEAR),
            new Service("Telegram Premium", "工具", "USD", MONTH),
            new Service("京东 PLUS", "其他", "CNY", YEAR),
            new Service("淘宝 88VIP", "其他", "CNY", YEAR),
            new Service("Xbox Game Pass", "游戏", "CNY", MONTH),
            new Service("PlayStation Plus", "游戏", "CNY", YEAR),
            new Service("Nintendo Switch Online", "游戏", "CNY", YEAR),
            new Service("Duolingo", "学习", "CNY", YEAR)));

    private Services() {
    }

    /** The services grouped by category, in catalogue order. */
    static Map<String, List<Service>> byCategory() {
        Map<String, List<Service>> groups = new LinkedHashMap<>();
        for (Service service : ALL) {
            groups.computeIfAbsent(service.category, key -> new ArrayList<>()).add(service);
        }
        return groups;
    }
}
