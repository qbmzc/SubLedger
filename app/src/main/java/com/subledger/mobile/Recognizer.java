package com.subledger.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

/**
 * Reads subscriptions and charges from a picture with a vision model the user sets up (opt-in, with
 * their own endpoint and key), through either of two request formats that most providers offer:
 * OpenAI-compatible Chat Completions, or the Anthropic Messages API. Only the picture and the
 * names of existing subscriptions are sent, and only when the user picks a picture to recognise.
 * The answer only fills drafts that the user checks and saves; it never changes the ledger itself.
 * Uses only {@code java.*} and {@code org.json} apart from the settings, so the request and parsing
 * can be tested off the device.
 */
final class Recognizer {
    enum Protocol {
        OPENAI("OpenAI 兼容"), ANTHROPIC("Anthropic");

        final String label;

        Protocol(String label) {
            this.label = label;
        }
    }

    static final class Config {
        final boolean enabled;
        final Protocol protocol;
        /** e.g. {@code https://api.openai.com/v1} or {@code https://api.anthropic.com}. */
        final String baseUrl;
        final String apiKey;
        final String model;

        Config(boolean enabled, Protocol protocol, String baseUrl, String apiKey, String model) {
            this.enabled = enabled;
            this.protocol = protocol;
            this.baseUrl = baseUrl.trim();
            this.apiKey = apiKey.trim();
            this.model = model.trim();
        }

        boolean complete() {
            return !baseUrl.isEmpty() && !apiKey.isEmpty() && !model.isEmpty();
        }

        boolean ready() {
            return enabled && complete();
        }

        /** The endpoint's host name, shown to the user as where pictures go. */
        String host() {
            try {
                return new URL(baseUrl).getHost();
            } catch (MalformedURLException ex) {
                return baseUrl;
            }
        }
    }

    /** One subscription or charge found in the picture; every field may be missing. */
    static final class Item {
        final String title;
        /** Index into the known subscriptions sent with the request, or null. */
        final Integer match;
        final BigDecimal amount;
        final String currency;
        /** Date of the charge or bill. */
        final LocalDate date;
        /** Next renewal (or end of a trial). */
        final LocalDate next;
        final Subscription.Cycle cycle;
        final int every;
        final boolean trial;
        final String category;
        final String note;

        Item(String title, Integer match, BigDecimal amount, String currency, LocalDate date, LocalDate next,
             Subscription.Cycle cycle, int every, boolean trial, String category, String note) {
            this.title = title;
            this.match = match;
            this.amount = amount;
            this.currency = currency;
            this.date = date;
            this.next = next;
            this.cycle = cycle;
            this.every = every;
            this.trial = trial;
            this.category = category;
            this.note = note;
        }
    }

    static final class Result {
        final List<Item> items;
        /** The model's note to the user, e.g. why nothing was found; may be null. */
        final String message;

        Result(List<Item> items, String message) {
            this.items = Collections.unmodifiableList(items);
            this.message = message;
        }
    }

    /** A request in flight; {@link #cancel} aborts it from another thread. */
    static final class Call {
        private volatile HttpURLConnection connection;
        private volatile boolean cancelled;

        void cancel() {
            cancelled = true;
            HttpURLConnection open = connection;
            if (open != null) {
                open.disconnect();
            }
        }

        boolean cancelled() {
            return cancelled;
        }
    }

    static final int MAX_ITEMS = 10;
    /** Enough for the short JSON answer plus a reasoning model's thinking. */
    private static final int MAX_TOKENS = 8192;
    private static final int MAX_REPLY_BYTES = 2 * 1024 * 1024;
    private static final String OFFICIAL_ANTHROPIC = "api.anthropic.com";
    /** Models that take server-side refusal fallbacks on the official endpoint. */
    private static final List<String> FALLBACK_MODELS = Arrays.asList(
            "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5", "claude-fable-5-1", "claude-fable-5-2");

    static final String SYSTEM = "你是「订阅账本」App 的账单识别助手。用户会发来一张图片，可能是 App Store 或 Google Play 的收据、"
            + "支付宝或微信的账单详情、银行扣款短信、订阅管理页面、电子发票或纸质小票的照片或截图。\n"
            + "找出图片里的订阅或周期性扣款，只输出一个 JSON 对象，不要输出任何其他文字或代码块标记。格式：\n"
            + "{\"items\":[{\"title\":\"服务名称\",\"match\":已有订阅的编号或null,\"amount\":\"金额\",\"currency\":\"币种代码\","
            + "\"date\":\"YYYY-MM-DD\",\"next\":\"YYYY-MM-DD\"或null,\"cycle\":\"周期\"或null,\"every\":1,\"trial\":false,"
            + "\"category\":\"分类\"或null,\"note\":\"备注\"或null}],\"message\":\"给用户的一句话说明\"或null}\n"
            + "字段说明：\n"
            + "- title：服务的常用名称，例如 Netflix、Spotify Premium、网易云音乐黑胶VIP。\n"
            + "- match：如果和用户已有的某个订阅是同一项服务，填它的编号，否则 null。\n"
            + "- amount：这一次实际扣款或应付的金额，只写数字，例如 \"25.00\"，不要正负号、货币符号和千位分隔符。\n"
            + "- currency：ISO 4217 三字母代码，例如 CNY、USD、HKD、JPY；只有 ¥ 或 ￥ 且没有其他线索时用 CNY。\n"
            + "- date：这次扣款或账单的日期。next：图片里写明的下次续费日或试用结束日。\n"
            + "- cycle：DAILY、WEEKLY、MONTHLY、QUARTERLY、HALF_YEARLY、YEARLY 之一；every 是倍数，例如每 2 个月为 MONTHLY 和 2。\n"
            + "- trial：图片表明正处于免费试用时为 true。category：简短分类，例如 影音、AI、云存储、工具。\n"
            + "规则：看不清或图片里没有的信息填 null，不要猜测；一张图里有多项时逐项列出，最多 " + MAX_ITEMS + " 项；"
            + "图片里没有订阅或扣款时 items 为空数组，并在 message 里说明原因。";

    private static final String PREFS = "ai";

    private Recognizer() {
    }

    static Config load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Protocol protocol;
        try {
            protocol = Protocol.valueOf(prefs.getString("protocol", Protocol.OPENAI.name()));
        } catch (IllegalArgumentException ex) {
            protocol = Protocol.OPENAI;
        }
        return new Config(prefs.getBoolean("enabled", false), protocol, prefs.getString("baseUrl", ""),
                prefs.getString("apiKey", ""), prefs.getString("model", ""));
    }

    static void save(Context context, Config config) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", config.enabled)
                .putString("protocol", config.protocol.name())
                .putString("baseUrl", config.baseUrl)
                .putString("apiKey", config.apiKey)
                .putString("model", config.model)
                .apply();
    }

    /** Sends {@code jpeg} for recognition. Blocking; call off the main thread. */
    static Result recognize(Config config, byte[] jpeg, List<Subscription> known, LocalDate today, Call call)
            throws IOException {
        JSONObject body = request(config, SYSTEM, prompt(known, today),
                Base64.getEncoder().encodeToString(jpeg));
        String reply = send(config, body, call);
        try {
            return parse(reply, known.size());
        } catch (JSONException ex) {
            throw new IOException("模型没有按要求返回结果，可以重试或换一个模型");
        }
    }

    /** A short text-only request that checks the address, key and model name; returns the reply. */
    static String test(Config config, Call call) throws IOException {
        return send(config, request(config, "只回复 OK 两个字母。", "测试连接", null), call);
    }

    /** The user turn: today's date and the known subscriptions, numbered for {@code match}. */
    static String prompt(List<Subscription> known, LocalDate today) {
        StringBuilder text = new StringBuilder("今天是 ").append(today).append("。\n");
        if (known.isEmpty()) {
            text.append("用户还没有已有订阅。\n");
        } else {
            text.append("用户已有的订阅（编号. 名称 | 币种 | 周期）：\n");
            for (int i = 0; i < known.size(); i++) {
                Subscription entry = known.get(i);
                text.append(i + 1).append(". ").append(entry.title.replace('\n', ' ')).append(" | ")
                        .append(entry.currency).append(" | ").append(entry.cycleLabel()).append('\n');
            }
        }
        return text.append("请识别这张图片。").toString();
    }

    static String endpoint(Config config) {
        String base = config.baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (config.protocol == Protocol.OPENAI) {
            return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        }
        if (base.endsWith("/v1/messages")) {
            return base;
        }
        return base.endsWith("/v1") ? base + "/messages" : base + "/v1/messages";
    }

    private static boolean official(Config config) {
        return config.protocol == Protocol.ANTHROPIC && OFFICIAL_ANTHROPIC.equalsIgnoreCase(config.host());
    }

    /** True when the request opts into server-side refusal fallbacks (official Claude API only). */
    static boolean usesFallbacks(Config config) {
        return official(config) && FALLBACK_MODELS.contains(config.model);
    }

    /** The request body; {@code imageBase64} null sends text only. */
    static JSONObject request(Config config, String system, String text, String imageBase64) {
        try {
            JSONObject body = new JSONObject().put("model", config.model);
            if (config.protocol == Protocol.OPENAI) {
                Object content = text;
                if (imageBase64 != null) {
                    content = new JSONArray()
                            .put(new JSONObject().put("type", "image_url").put("image_url",
                                    new JSONObject().put("url", "data:image/jpeg;base64," + imageBase64)))
                            .put(new JSONObject().put("type", "text").put("text", text));
                }
                body.put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", content)));
            } else {
                JSONArray content = new JSONArray();
                if (imageBase64 != null) {
                    // The picture goes before the question.
                    content.put(new JSONObject().put("type", "image").put("source", new JSONObject()
                            .put("type", "base64").put("media_type", "image/jpeg").put("data", imageBase64)));
                }
                content.put(new JSONObject().put("type", "text").put("text", text));
                body.put("max_tokens", MAX_TOKENS).put("system", system)
                        .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
                if (usesFallbacks(config)) {
                    // A declined request is retried server-side on the model Anthropic recommends.
                    body.put("fallbacks", "default");
                }
            }
            return body;
        } catch (JSONException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String send(Config config, JSONObject body, Call call) throws IOException {
        URL url = new URL(endpoint(config));
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("接口地址需要以 https:// 开头");
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        call.connection = connection;
        try {
            if (call.cancelled) {
                throw new IOException("已取消");
            }
            connection.setConnectTimeout(15_000);
            // Vision models, reasoning ones especially, can take a while.
            connection.setReadTimeout(120_000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("User-Agent", "SubLedger-Android");
            if (config.protocol == Protocol.OPENAI) {
                connection.setRequestProperty("Authorization", "Bearer " + config.apiKey);
            } else {
                connection.setRequestProperty("x-api-key", config.apiKey);
                // Compatible third-party endpoints implement the long-standing version.
                connection.setRequestProperty("anthropic-version", official(config) ? "2026-10-21" : "2023-06-01");
                if (usesFallbacks(config)) {
                    connection.setRequestProperty("anthropic-beta", "server-side-fallback-2026-07-01");
                }
            }
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            String reply = read(status >= 400 ? connection.getErrorStream() : connection.getInputStream());
            if (status != 200) {
                throw new IOException(httpError(status, reply));
            }
            try {
                return replyText(config.protocol, new JSONObject(reply));
            } catch (JSONException ex) {
                throw new IOException("服务返回的内容无法识别，请检查接口地址和协议");
            }
        } catch (IOException ex) {
            if (call.cancelled) {
                throw new IOException("已取消");
            }
            throw ex;
        } finally {
            connection.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                out.write(buffer, 0, count);
                if (out.size() > MAX_REPLY_BYTES) {
                    throw new IOException("服务返回的内容过大");
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** A user-facing message for a failed request, with the provider's own message when it gave one. */
    static String httpError(int status, String body) {
        String reason;
        if (status == 401 || status == 403) {
            reason = "API Key 无效或没有权限";
        } else if (status == 404) {
            reason = "接口地址或模型名不对";
        } else if (status == 413) {
            reason = "图片太大";
        } else if (status == 429) {
            reason = "请求太频繁或额度不足";
        } else if (status >= 500) {
            reason = "服务暂时不可用";
        } else {
            reason = "请求被拒绝";
        }
        String detail = null;
        try {
            JSONObject error = new JSONObject(body).optJSONObject("error");
            if (error != null && !error.isNull("message")) {
                detail = error.optString("message").trim();
            }
        } catch (JSONException ignored) {
            // Not JSON: no detail.
        }
        if (detail != null && detail.length() > 200) {
            detail = detail.substring(0, 200) + "…";
        }
        return reason + "（" + status + "）" + (detail == null || detail.isEmpty() ? "" : "：" + detail);
    }

    /** The answer's text, or an error for a declined or cut-off answer. */
    static String replyText(Protocol protocol, JSONObject reply) throws IOException, JSONException {
        StringBuilder text = new StringBuilder();
        if (protocol == Protocol.ANTHROPIC) {
            String stop = reply.optString("stop_reason");
            if ("refusal".equals(stop)) {
                throw new IOException("模型拒绝识别这张图片");
            }
            if ("max_tokens".equals(stop)) {
                throw new IOException("模型的回答太长被截断，请重试");
            }
            JSONArray content = reply.getJSONArray("content");
            // Thinking blocks come before the answer; only text blocks are the answer.
            for (int i = 0; i < content.length(); i++) {
                JSONObject block = content.getJSONObject(i);
                if ("text".equals(block.optString("type"))) {
                    text.append(block.optString("text"));
                }
            }
        } else {
            JSONObject choice = reply.getJSONArray("choices").getJSONObject(0);
            String finish = choice.optString("finish_reason");
            if ("content_filter".equals(finish)) {
                throw new IOException("模型拒绝识别这张图片");
            }
            if ("length".equals(finish)) {
                throw new IOException("模型的回答太长被截断，请重试");
            }
            JSONObject message = choice.getJSONObject("message");
            Object content = message.opt("content");
            if (content instanceof JSONArray) {
                JSONArray parts = (JSONArray) content;
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part != null && "text".equals(part.optString("type"))) {
                        text.append(part.optString("text"));
                    }
                }
            } else if (content instanceof String) {
                text.append((String) content);
            }
        }
        if (text.toString().trim().isEmpty()) {
            throw new IOException("模型没有返回内容");
        }
        return text.toString();
    }

    /** Reads the model's JSON answer, keeping only well-formed values. */
    static Result parse(String reply, int knownCount) throws JSONException {
        String text = reply.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new JSONException("没有 JSON");
        }
        JSONObject root = new JSONObject(text.substring(start, end + 1));
        JSONArray list = root.optJSONArray("items");
        if (list == null && root.has("title")) {
            list = new JSONArray().put(root);
        }
        List<Item> items = new ArrayList<>();
        for (int i = 0; list != null && i < list.length() && items.size() < MAX_ITEMS; i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) {
                continue;
            }
            Integer match = null;
            Object index = row.opt("match");
            if (index instanceof Number && ((Number) index).intValue() >= 1 && ((Number) index).intValue() <= knownCount) {
                match = ((Number) index).intValue() - 1;
            }
            String title = text(row, "title", 100);
            BigDecimal amount = amount(row.opt("amount"));
            if (title == null && match == null && amount == null) {
                continue;
            }
            Subscription.Cycle cycle = null;
            String cycleName = text(row, "cycle", 20);
            if (cycleName != null) {
                try {
                    cycle = Subscription.Cycle.valueOf(cycleName.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                    // Unknown period: leave it to the user.
                }
            }
            int every = row.optInt("every", 1);
            items.add(new Item(title == null ? "" : title, match, amount, currency(text(row, "currency", 10)),
                    date(text(row, "date", 20)), date(text(row, "next", 20)), cycle,
                    every < 1 || every > 999 ? 1 : every, row.optBoolean("trial", false),
                    text(row, "category", 30), text(row, "note", 200)));
        }
        return new Result(items, text(root, "message", 300));
    }

    /** A trimmed string field cut to {@code max} characters, or null when missing, null or blank. */
    private static String text(JSONObject row, String key, int max) {
        if (!row.has(key) || row.isNull(key)) {
            return null;
        }
        String value = row.optString(key).trim();
        if (value.isEmpty() || value.equalsIgnoreCase("null")) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    /** A positive amount from "1,299.00", "¥25", 25.5 and the like, or null. */
    static BigDecimal amount(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return null;
        }
        String digits = value.toString().replaceAll("[^0-9.,]", "");
        if (digits.matches("\\d+,\\d{1,2}")) {
            digits = digits.replace(',', '.');
        } else {
            digits = digits.replace(",", "");
        }
        try {
            BigDecimal amount = new BigDecimal(digits).stripTrailingZeros();
            if (amount.signum() <= 0 || amount.compareTo(Subscription.MAX_AMOUNT) > 0) {
                return null;
            }
            return amount.scale() < 0 ? amount.setScale(0) : amount;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static String currency(String code) {
        if (code == null) {
            return null;
        }
        String upper = code.toUpperCase(Locale.ROOT);
        if (upper.equals("RMB") || upper.equals("¥") || upper.equals("￥") || upper.equals("元")) {
            return "CNY";
        }
        if (!upper.matches("[A-Z]{3}")) {
            return null;
        }
        try {
            return Currency.getInstance(upper).getCurrencyCode();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static LocalDate date(String text) {
        if (text == null) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(text);
            return date.getYear() < 1900 || date.getYear() > 9998 ? null : date;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
