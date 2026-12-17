package com.subledger.mobile;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

/**
 * Finds subscriptions in a bill exported from 支付宝 or 微信支付 for personal reconciliation: the
 * CSV (支付宝, GBK), the CSV or XLSX (微信支付), or the password-protected ZIP they are mailed in
 * (traditional ZIP encryption). Columns are found by their header names, so older and newer
 * layouts both read. Expenses are grouped by merchant and description; a group whose dates repeat
 * weekly to yearly, or whose description says 连续包月 and the like, becomes a {@link Candidate}.
 * Everything happens on the device. Uses only {@code java.*}, {@code javax.xml} and SAX.
 */
final class BillImport {
    /** Largest bill file read into memory. */
    static final int MAX_FILE = 20 * 1024 * 1024;
    private static final int MAX_ENTRY = 60 * 1024 * 1024;
    static final String CURRENCY = "CNY";

    /** The bill is in an encrypted ZIP and needs its password, or the one given was wrong. */
    static final class PasswordNeeded extends IOException {
        final boolean wrong;

        PasswordNeeded(boolean wrong) {
            super(wrong ? "解压密码不对" : "需要解压密码");
            this.wrong = wrong;
        }
    }

    /** One row of the bill. */
    static final class Txn {
        final LocalDateTime time;
        final String counterparty, item, kind, method, status;
        final BigDecimal amount;
        final boolean expense;

        Txn(LocalDateTime time, String counterparty, String item, String kind, String method, String status,
            BigDecimal amount, boolean expense) {
            this.time = time;
            this.counterparty = counterparty;
            this.item = item;
            this.kind = kind;
            this.method = method;
            this.status = status;
            this.amount = amount;
            this.expense = expense;
        }
    }

    static final class Bill {
        /** 支付宝, 微信支付, or 账单 when the file does not say. */
        final String source;
        final LocalDate from, to;
        final List<Txn> rows;

        Bill(String source, LocalDate from, LocalDate to, List<Txn> rows) {
            this.source = source;
            this.from = from;
            this.to = to;
            this.rows = rows;
        }

        int expenses() {
            int count = 0;
            for (Txn row : rows) {
                if (row.expense) {
                    count++;
                }
            }
            return count;
        }
    }

    /** One charge of a candidate: a day and what was paid. */
    static final class Charge {
        final LocalDate date;
        final BigDecimal amount;

        Charge(LocalDate date, BigDecimal amount) {
            this.date = date;
            this.amount = amount;
        }
    }

    /** A possible subscription found in the bill. */
    static final class Candidate {
        final String counterparty, item, source, method;
        /** Suggested name: a known service's, else from the description or merchant. */
        final String title;
        final String category;
        /** The latest charge, in {@link #CURRENCY}. */
        final BigDecimal amount;
        final Subscription.Cycle cycle;
        /** The charges found, oldest first, one per day. */
        final List<Charge> charges;
        /** The cycle comes from the description (包月, 包年…), not from repeated charges. */
        final boolean guessed;
        /** The bill covers the next expected charge, and it did not happen. */
        final boolean stopped;
        /** The next expected charge on or after today; when stopped, the one that did not come. */
        final LocalDate next;
        /** An existing subscription this is, or null for a new one. */
        final String matchId;
        /** Charges not recorded yet (for a match: none of its payments within a few days). */
        final List<Charge> unrecorded;
        /** Looks like a household bill (水电燃气, 话费, 宽带, 物业, 房租) rather than a subscription. */
        final boolean utility;
        /** Worth ticking by default: clearly recurring, still running and with something to add. */
        final boolean likely;

        Candidate(String counterparty, String item, String source, String method, String title, String category,
                  BigDecimal amount, Subscription.Cycle cycle, List<Charge> charges, boolean guessed, boolean stopped,
                  LocalDate next, String matchId, List<Charge> unrecorded, boolean utility, boolean likely) {
            this.counterparty = counterparty;
            this.item = item;
            this.source = source;
            this.method = method;
            this.title = title;
            this.category = category;
            this.amount = amount;
            this.cycle = cycle;
            this.charges = charges;
            this.guessed = guessed;
            this.stopped = stopped;
            this.next = next;
            this.matchId = matchId;
            this.unrecorded = unrecorded;
            this.utility = utility;
            this.likely = likely;
        }

        LocalDate last() {
            return charges.get(charges.size() - 1).date;
        }

        /** 付款渠道 for a new subscription: the app, plus the card or balance it was paid with. */
        String paymentLabel() {
            String channel = method.replaceAll("\\s+", " ").trim();
            if (channel.isEmpty() || "/".equals(channel) || channel.length() > 30) {
                return source;
            }
            return source + " · " + channel;
        }
    }

    /** A candidate the user chose, with the name they gave it (ignored for a match). */
    static final class Choice {
        final Candidate candidate;
        final String title;

        Choice(Candidate candidate, String title) {
            this.candidate = candidate;
            this.title = title;
        }
    }

    private BillImport() {
    }

    // --- Reading ----------------------------------------------------------------------------

    /** Reads a bill from a CSV, XLSX or ZIP file. {@code password} opens an encrypted ZIP (may be null). */
    static Bill read(byte[] data, String password) throws IOException {
        return table(rows(data, password, 0));
    }

    private static List<List<String>> rows(byte[] data, String password, int depth) throws IOException {
        if (!isZip(data)) {
            return csv(decode(data));
        }
        List<ZipItem> entries = zipEntries(data);
        for (ZipItem entry : entries) {
            if (entry.name.equals("xl/workbook.xml")) {
                return xlsx(data, entries);
            }
        }
        if (depth > 0) {
            throw new IOException("压缩包里没有账单文件");
        }
        ZipItem bill = null;
        for (ZipItem entry : entries) {
            String name = entry.name.toLowerCase(Locale.ROOT);
            if (name.endsWith("/") || name.startsWith("__macosx/") || name.contains("/._")) {
                continue;
            }
            if (name.endsWith(".csv") || name.endsWith(".xlsx")) {
                bill = entry;
                break;
            }
        }
        if (bill == null) {
            throw new IOException("压缩包里没有找到 .csv 或 .xlsx 账单");
        }
        return rows(extract(data, bill, password), null, depth + 1);
    }

    private static boolean isZip(byte[] data) {
        return data.length >= 4 && data[0] == 'P' && data[1] == 'K' && data[2] == 3 && data[3] == 4;
    }

    /** UTF-8 (with or without BOM) when the bytes are valid UTF-8, else GB18030 (支付宝 writes GBK). */
    static String decode(byte[] data) {
        int start = data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, start, data.length - start)).toString();
        } catch (CharacterCodingException ex) {
            return new String(data, Charset.forName("GB18030"));
        }
    }

    /** Comma-separated rows; quotes as in RFC 4180. Cells are trimmed of spaces and tabs. */
    static List<List<String>> csv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"' && clean(cell.toString()).isEmpty()) {
                quoted = true;
                cell.setLength(0);
            } else if (c == ',') {
                row.add(clean(cell.toString()));
                cell.setLength(0);
            } else if (c == '\n') {
                row.add(clean(cell.toString()));
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else if (c != '\r') {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(clean(cell.toString()));
            rows.add(row);
        }
        return rows;
    }

    private static String clean(String cell) {
        return cell.replaceAll("^[\\s\\u3000\\uFEFF]+|[\\s\\u3000]+$", "");
    }

    /** Finds the header row and turns the rows under it into transactions. */
    static Bill table(List<List<String>> rows) throws IOException {
        int header = -1;
        Map<String, Integer> columns = new HashMap<>();
        for (int i = 0; i < rows.size() && header < 0; i++) {
            Map<String, Integer> names = new HashMap<>();
            List<String> row = rows.get(i);
            for (int j = 0; j < row.size(); j++) {
                names.putIfAbsent(row.get(j).replace('（', '(').replace('）', ')').replace(" ", ""), j);
            }
            if ((names.containsKey("交易时间") || names.containsKey("付款时间") || names.containsKey("交易创建时间"))
                    && names.containsKey("收/支")
                    && (names.containsKey("金额") || names.containsKey("金额(元)"))) {
                header = i;
                columns = names;
            }
        }
        if (header < 0) {
            throw new IOException("没有找到账单明细。请选择支付宝或微信支付导出的账单文件");
        }
        StringBuilder preamble = new StringBuilder();
        for (int i = 0; i < header; i++) {
            preamble.append(String.join(" ", rows.get(i))).append('\n');
        }
        String intro = preamble.toString();
        String source = intro.contains("微信") ? "微信支付" : intro.contains("支付宝") ? "支付宝"
                : columns.containsKey("当前状态") ? "微信支付" : columns.containsKey("商品说明") ? "支付宝" : "账单";

        int[] time = indexes(columns, "交易时间", "付款时间", "交易创建时间");
        int[] amount = indexes(columns, "金额", "金额(元)");
        int[] direction = indexes(columns, "收/支");
        int[] counterparty = indexes(columns, "交易对方");
        int[] item = indexes(columns, "商品说明", "商品名称", "商品");
        int[] kind = indexes(columns, "交易分类", "交易类型", "类型");
        int[] method = indexes(columns, "收/付款方式", "支付方式");
        int[] status = indexes(columns, "交易状态", "当前状态");
        List<Txn> txns = new ArrayList<>();
        for (int i = header + 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            LocalDateTime when = time(first(row, time));
            BigDecimal paid = amount(first(row, amount));
            if (when == null || paid == null) {
                continue;
            }
            txns.add(new Txn(when, first(row, counterparty), first(row, item), first(row, kind), first(row, method),
                    first(row, status), paid, first(row, direction).contains("支出")));
        }
        if (txns.isEmpty()) {
            throw new IOException("账单里没有交易记录");
        }
        LocalDate from = null, to = null;
        Matcher range = Pattern.compile("起始时间[:：]\\s*\\[([^\\]]+)\\].*?终止时间[:：]\\s*\\[([^\\]]+)\\]").matcher(intro);
        if (range.find()) {
            LocalDateTime start = time(range.group(1)), end = time(range.group(2));
            if (start != null && end != null) {
                from = start.toLocalDate();
                to = end.toLocalDate();
            }
        }
        if (from == null) {
            for (Txn txn : txns) {
                LocalDate day = txn.time.toLocalDate();
                from = from == null || day.isBefore(from) ? day : from;
                to = to == null || day.isAfter(to) ? day : to;
            }
        }
        return new Bill(source, from, to, txns);
    }

    private static int[] indexes(Map<String, Integer> columns, String... names) {
        List<Integer> found = new ArrayList<>();
        for (String name : names) {
            Integer index = columns.get(name);
            if (index != null) {
                found.add(index);
            }
        }
        int[] result = new int[found.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = found.get(i);
        }
        return result;
    }

    /** The first non-blank cell among {@code indexes}, or "". */
    private static String first(List<String> row, int[] indexes) {
        for (int index : indexes) {
            if (index < row.size() && !row.get(index).isEmpty()) {
                return row.get(index);
            }
        }
        return "";
    }

    private static final Pattern DATE_TIME = Pattern.compile(
            "^(\\d{4})[-/.年](\\d{1,2})[-/.月](\\d{1,2})日?(?:[ T]+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?");

    /** A date and time as the bills write it, or an Excel serial number (XLSX date cells). */
    static LocalDateTime time(String text) {
        String value = text.trim();
        if (value.matches("[0-9]{5}(\\.[0-9]+)?")) {
            double serial = Double.parseDouble(value);
            if (serial < 2 || serial > 2958465) {
                return null;
            }
            return LocalDateTime.of(1899, 12, 30, 0, 0).plusSeconds(Math.round(serial * 86400));
        }
        Matcher m = DATE_TIME.matcher(value);
        if (!m.find()) {
            return null;
        }
        try {
            return LocalDateTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    m.group(4) == null ? 0 : Integer.parseInt(m.group(4)), m.group(5) == null ? 0 : Integer.parseInt(m.group(5)),
                    m.group(6) == null ? 0 : Integer.parseInt(m.group(6)));
        } catch (DateTimeException ex) {
            return null;
        }
    }

    /** "¥12.50", "12.5" or "1,280.00" as yuan with two decimals; null when it is not an amount. */
    static BigDecimal amount(String text) {
        String value = text.replaceAll("[¥￥,，\\s元]", "");
        if (value.startsWith("+") || value.startsWith("-")) {
            value = value.substring(1);
        }
        if (!value.matches("[0-9]+(\\.[0-9]+)?") || value.length() > 20) {
            return null;
        }
        BigDecimal amount = new BigDecimal(value).setScale(2, RoundingMode.HALF_UP);
        return amount.signum() > 0 ? amount : null;
    }

    // --- ZIP --------------------------------------------------------------------------------

    private static final class ZipItem {
        String name;
        int flags, method, crc, modTime;
        long compressed, size, offset;
    }

    private static int u16(byte[] data, int at) throws IOException {
        if (at < 0 || at + 2 > data.length) {
            throw new IOException("压缩包已损坏");
        }
        return (data[at] & 0xFF) | (data[at + 1] & 0xFF) << 8;
    }

    private static long u32(byte[] data, int at) throws IOException {
        if (at < 0 || at + 4 > data.length) {
            throw new IOException("压缩包已损坏");
        }
        return (data[at] & 0xFFL) | (data[at + 1] & 0xFFL) << 8 | (data[at + 2] & 0xFFL) << 16 | (data[at + 3] & 0xFFL) << 24;
    }

    /** The central directory: names, sizes and where each entry starts. */
    private static List<ZipItem> zipEntries(byte[] data) throws IOException {
        int end = -1;
        for (int i = data.length - 22; i >= Math.max(0, data.length - 22 - 65535); i--) {
            if (u32(data, i) == 0x06054b50L) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            throw new IOException("压缩包已损坏");
        }
        int count = u16(data, end + 10);
        long at = u32(data, end + 16);
        List<ZipItem> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (at > data.length || u32(data, (int) at) != 0x02014b50L) {
                throw new IOException("压缩包已损坏");
            }
            int p = (int) at;
            ZipItem entry = new ZipItem();
            entry.flags = u16(data, p + 8);
            entry.method = u16(data, p + 10);
            entry.modTime = u16(data, p + 12);
            entry.crc = (int) u32(data, p + 16);
            entry.compressed = u32(data, p + 20);
            entry.size = u32(data, p + 24);
            int nameLength = u16(data, p + 28), extra = u16(data, p + 30), comment = u16(data, p + 32);
            entry.offset = u32(data, p + 42);
            if (p + 46 + nameLength > data.length) {
                throw new IOException("压缩包已损坏");
            }
            entry.name = new String(data, p + 46, nameLength, (entry.flags & 0x800) != 0
                    ? StandardCharsets.UTF_8 : Charset.forName("GB18030")).replace('\\', '/');
            entries.add(entry);
            at = (long) p + 46 + nameLength + extra + comment;
        }
        return entries;
    }

    /** Unpacks one entry, decrypting traditional ZIP encryption with {@code password}. */
    private static byte[] extract(byte[] data, ZipItem entry, String password) throws IOException {
        int p = (int) Math.min(Integer.MAX_VALUE, entry.offset);
        if (u32(data, p) != 0x04034b50L) {
            throw new IOException("压缩包已损坏");
        }
        long start = (long) p + 30 + u16(data, p + 26) + u16(data, p + 28);
        if (start + entry.compressed > data.length || entry.size > MAX_ENTRY) {
            throw new IOException("压缩包已损坏或文件太大");
        }
        byte[] body = new byte[(int) entry.compressed];
        System.arraycopy(data, (int) start, body, 0, body.length);
        boolean encrypted = (entry.flags & 1) != 0;
        if (encrypted) {
            if (entry.method == 99 || (entry.flags & 0x40) != 0) {
                throw new IOException("这个压缩包用的是 AES 加密，暂不支持。请先用文件管理器解压，再选择里面的 .csv 或 .xlsx 文件");
            }
            if (password == null || password.isEmpty()) {
                throw new PasswordNeeded(false);
            }
            int check = (entry.flags & 8) != 0 ? (entry.modTime >>> 8) & 0xFF : (entry.crc >>> 24) & 0xFF;
            body = zipCrypto(body, password, check);
            if (body == null) {
                throw new PasswordNeeded(true);
            }
        }
        byte[] out;
        if (entry.method == 0) {
            out = body;
        } else if (entry.method == 8) {
            try {
                out = inflate(body);
            } catch (IOException ex) {
                if (encrypted) {
                    throw new PasswordNeeded(true);
                }
                throw ex;
            }
        } else {
            throw new IOException("不支持这种压缩方式，请先解压再选择账单文件");
        }
        CRC32 crc = new CRC32();
        crc.update(out, 0, out.length);
        if ((int) crc.getValue() != entry.crc) {
            if (encrypted) {
                throw new PasswordNeeded(true);
            }
            throw new IOException("压缩包已损坏");
        }
        return out;
    }

    private static byte[] inflate(byte[] body) throws IOException {
        Inflater inflater = new Inflater(true);
        // With nowrap, zlib wants one extra byte after the data.
        byte[] input = new byte[body.length + 1];
        System.arraycopy(body, 0, input, 0, body.length);
        inflater.setInput(input);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, body.length * 4));
        byte[] buffer = new byte[64 * 1024];
        try {
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new IOException("压缩包已损坏");
                }
                out.write(buffer, 0, count);
                if (out.size() > MAX_ENTRY) {
                    throw new IOException("账单文件太大");
                }
            }
        } catch (DataFormatException ex) {
            throw new IOException("压缩包已损坏");
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int n = 0; n < 256; n++) {
            int c = n;
            for (int k = 0; k < 8; k++) {
                c = (c & 1) != 0 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1;
            }
            CRC_TABLE[n] = c;
        }
    }

    /**
     * Traditional PKWARE decryption. Returns the plain bytes without the 12-byte header, or null
     * when the header's check byte shows the password is wrong.
     */
    private static byte[] zipCrypto(byte[] body, String password, int check) {
        if (body.length < 12) {
            return null;
        }
        int[] keys = {0x12345678, 0x23456789, 0x34567890};
        for (byte b : password.getBytes(StandardCharsets.UTF_8)) {
            updateKeys(keys, b & 0xFF);
        }
        byte[] out = new byte[body.length - 12];
        int last = 0;
        for (int i = 0; i < body.length; i++) {
            int temp = (keys[2] | 2) & 0xFFFF;
            int plain = (body[i] & 0xFF) ^ ((temp * (temp ^ 1)) >>> 8 & 0xFF);
            updateKeys(keys, plain);
            if (i < 12) {
                last = plain;
            } else {
                out[i - 12] = (byte) plain;
            }
        }
        return last == check ? out : null;
    }

    private static void updateKeys(int[] keys, int b) {
        keys[0] = CRC_TABLE[(keys[0] ^ b) & 0xFF] ^ (keys[0] >>> 8);
        keys[1] = (keys[1] + (keys[0] & 0xFF)) * 134775813 + 1;
        keys[2] = CRC_TABLE[(keys[2] ^ (keys[1] >>> 24)) & 0xFF] ^ (keys[2] >>> 8);
    }

    // --- XLSX -------------------------------------------------------------------------------

    /** The first worksheet's cells as text (shared and inline strings resolved). */
    private static List<List<String>> xlsx(byte[] data, List<ZipItem> entries) throws IOException {
        ZipItem strings = null, sheet = null;
        for (ZipItem entry : entries) {
            if (entry.name.equals("xl/sharedStrings.xml")) {
                strings = entry;
            } else if (entry.name.matches("xl/worksheets/sheet[0-9]*\\.xml")
                    && (sheet == null || sheetNumber(entry.name) < sheetNumber(sheet.name))) {
                sheet = entry;
            }
        }
        if (sheet == null) {
            throw new IOException("表格里没有工作表");
        }
        List<String> shared = new ArrayList<>();
        if (strings != null) {
            parse(extract(data, strings, null), new DefaultHandler() {
                private StringBuilder text;
                private boolean inText;
                private int phonetic;

                @Override
                public void startElement(String uri, String localName, String qName, Attributes attributes) {
                    String name = local(qName);
                    if (name.equals("si")) {
                        text = new StringBuilder();
                    } else if (name.equals("rPh")) {
                        phonetic++;
                    } else if (name.equals("t") && text != null && phonetic == 0) {
                        inText = true;
                    }
                }

                @Override
                public void characters(char[] chars, int start, int length) {
                    if (inText) {
                        text.append(chars, start, length);
                    }
                }

                @Override
                public void endElement(String uri, String localName, String qName) {
                    String name = local(qName);
                    if (name.equals("t")) {
                        inText = false;
                    } else if (name.equals("rPh")) {
                        phonetic--;
                    } else if (name.equals("si") && text != null) {
                        shared.add(text.toString());
                        text = null;
                    }
                }
            });
        }
        List<List<String>> rows = new ArrayList<>();
        parse(extract(data, sheet, null), new DefaultHandler() {
            private TreeMap<Integer, String> row;
            private String type;
            private int column, next;
            private StringBuilder value;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes attributes) {
                String name = local(qName);
                if (name.equals("row")) {
                    row = new TreeMap<>();
                    next = 0;
                } else if (name.equals("c") && row != null) {
                    type = attributes.getValue("t");
                    String ref = attributes.getValue("r");
                    column = ref == null ? next : columnIndex(ref);
                    next = column + 1;
                    value = null;
                } else if ((name.equals("v") || name.equals("t")) && row != null) {
                    value = value == null ? new StringBuilder() : value;
                }
            }

            @Override
            public void characters(char[] chars, int start, int length) {
                if (value != null) {
                    value.append(chars, start, length);
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String name = local(qName);
                if (name.equals("c") && row != null) {
                    String text = value == null ? "" : value.toString();
                    if ("s".equals(type)) {
                        try {
                            int index = Integer.parseInt(text.trim());
                            text = index >= 0 && index < shared.size() ? shared.get(index) : "";
                        } catch (NumberFormatException ex) {
                            text = "";
                        }
                    }
                    if (column >= 0 && column < 200) {
                        row.put(column, clean(text));
                    }
                    value = null;
                } else if (name.equals("row") && row != null) {
                    List<String> cells = new ArrayList<>();
                    for (Map.Entry<Integer, String> cell : row.entrySet()) {
                        while (cells.size() < cell.getKey()) {
                            cells.add("");
                        }
                        cells.add(cell.getValue());
                    }
                    rows.add(cells);
                    row = null;
                }
            }
        });
        return rows;
    }

    private static int sheetNumber(String name) {
        String digits = name.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits.substring(0, Math.min(6, digits.length())));
    }

    private static String local(String qName) {
        int colon = qName.indexOf(':');
        return colon < 0 ? qName : qName.substring(colon + 1);
    }

    /** "C12" → 2. */
    private static int columnIndex(String ref) {
        int index = 0;
        int i = 0;
        for (; i < ref.length() && Character.isLetter(ref.charAt(i)); i++) {
            index = index * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1);
            if (index > 1000) {
                return -1;
            }
        }
        return i == 0 ? -1 : index - 1;
    }

    private static void parse(byte[] xml, DefaultHandler handler) throws IOException {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            feature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
            feature(factory, "http://xml.org/sax/features/external-general-entities", false);
            feature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            SAXParser parser = factory.newSAXParser();
            parser.parse(new InputSource(new ByteArrayInputStream(xml)), handler);
        } catch (SAXException | javax.xml.parsers.ParserConfigurationException ex) {
            throw new IOException("表格文件已损坏");
        }
    }

    private static void feature(SAXParserFactory factory, String name, boolean value) {
        try {
            factory.setFeature(name, value);
        } catch (Exception ex) {
            // Not every parser knows every feature; Android's does not load external entities anyway.
        }
    }

    // --- Detection --------------------------------------------------------------------------

    /** Wording that marks a charge as a subscription even when it appears only once. */
    private static final Pattern SUBSCRIPTION_WORDS = Pattern.compile(
            "自动续费|连续包[月季年]|包[月季年]|订阅|[月季年]卡|会员费|续费|自动扣费|(vip|会员).*[月季年]|[月季年].*(vip|会员)");
    private static final Pattern YEAR_WORDS = Pattern.compile("包年|年卡|年费|年度|12个月|一年|年会员|会员年");
    private static final Pattern QUARTER_WORDS = Pattern.compile("包季|季卡|季度|3个月|三个月");
    private static final Pattern MONTH_WORDS = Pattern.compile("包月|月卡|月度|1个月|一个月|月会员|会员月");
    /** Membership wording that lets a single charge from a known service count (but not a 芒果 from the fruit stall). */
    private static final Pattern MEMBER_WORDS = Pattern.compile("会员|vip|premium|plus|pass|online|订阅|subscription|membership");
    /**
     * Household bills: regular, but not subscriptions, so never ticked by default. (Not 支付宝's 充值缴费
     * category, which also files memberships.)
     */
    private static final Pattern UTILITY_WORDS = Pattern.compile(
            "电费|水费|燃气|天然气|煤气|暖气|供暖|采暖|电网|自来水|水务|物业|话费|手机充值|宽带|房租|租金|生活缴费");
    private static final Subscription.Cycle[] FITS = {Subscription.Cycle.WEEKLY, Subscription.Cycle.MONTHLY,
            Subscription.Cycle.QUARTERLY, Subscription.Cycle.HALF_YEARLY, Subscription.Cycle.YEARLY};

    /** Days a charge may drift from its schedule and still count as the same cycle. */
    private static int tolerance(Subscription.Cycle cycle) {
        switch (cycle) {
            case WEEKLY:
                return 1;
            case MONTHLY:
                return 3;
            case QUARTERLY:
                return 5;
            case HALF_YEARLY:
                return 7;
            default:
                return 10;
        }
    }

    private static LocalDate step(LocalDate date, Subscription.Cycle cycle, long times) {
        return cycle.byDays() ? date.plusDays(times * cycle.days()) : date.plusMonths(times * cycle.months());
    }

    /**
     * The shortest cycle that every gap between {@code dates} follows (one or two periods, so a
     * skipped charge is fine, but at least one gap of exactly one period), or null.
     */
    static Subscription.Cycle fit(List<LocalDate> dates) {
        if (dates.size() < 2) {
            return null;
        }
        for (Subscription.Cycle cycle : FITS) {
            boolean all = true, single = false;
            for (int i = 1; i < dates.size() && all; i++) {
                LocalDate previous = dates.get(i - 1), current = dates.get(i);
                boolean matched = false;
                for (int k = 1; k <= 2 && !matched; k++) {
                    if (Math.abs(ChronoUnit.DAYS.between(step(previous, cycle, k), current)) <= tolerance(cycle)) {
                        matched = true;
                        single |= k == 1;
                    }
                }
                all = matched;
            }
            if (all && single) {
                return cycle;
            }
        }
        return null;
    }

    /** Cycle named in a description such as 连续包年, or null. */
    static Subscription.Cycle cycleFromWords(String text) {
        String value = text.toLowerCase(Locale.ROOT);
        if (YEAR_WORDS.matcher(value).find()) {
            return Subscription.Cycle.YEARLY;
        }
        if (QUARTER_WORDS.matcher(value).find()) {
            return Subscription.Cycle.QUARTERLY;
        }
        if (MONTH_WORDS.matcher(value).find()) {
            return Subscription.Cycle.MONTHLY;
        }
        return null;
    }

    private static boolean counts(Txn txn) {
        if (!txn.expense) {
            return false;
        }
        String status = txn.status;
        if (status.contains("关闭") || status.contains("退款") || status.contains("失败") || status.contains("撤销")
                || status.contains("取消")) {
            return false;
        }
        String kind = txn.kind + " " + txn.item;
        return !kind.contains("红包") && !kind.contains("转账");
    }

    /** Lower case without digits, spaces and punctuation, for comparing names. */
    static String norm(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[0-9\\s\\p{P}\\p{S}]+", "");
    }

    /** Finds possible subscriptions in {@code bill}, matched against what {@code ledger} already has. */
    static List<Candidate> detect(Bill bill, Ledger ledger, LocalDate today) {
        Map<String, List<Txn>> buckets = new LinkedHashMap<>();
        for (Txn txn : bill.rows) {
            if (counts(txn)) {
                buckets.computeIfAbsent(norm(txn.counterparty) + "|" + norm(cleanItem(txn.item)),
                        key -> new ArrayList<>()).add(txn);
            }
        }
        List<Candidate> found = new ArrayList<>();
        for (List<Txn> bucket : buckets.values()) {
            bucket.sort(Comparator.comparing((Txn txn) -> txn.time));
            List<Charge> merged = charges(bucket);
            // One merchant with several subscriptions (different prices) charges more than once a
            // day or out of step; a single price change keeps one schedule.
            if (merged != null && fit(dates(merged)) != null) {
                addCandidate(found, bucket, merged, false, bill, ledger, today);
                continue;
            }
            Map<String, List<Txn>> byAmount = new LinkedHashMap<>();
            for (Txn txn : bucket) {
                byAmount.computeIfAbsent(txn.amount.stripTrailingZeros().toPlainString(), key -> new ArrayList<>()).add(txn);
            }
            for (List<Txn> group : byAmount.values()) {
                addCandidate(found, group, charges(group), bucket.size() == 1, bill, ledger, today);
            }
        }
        found.sort(Comparator.comparing((Candidate candidate) -> !candidate.likely)
                .thenComparing(candidate -> candidate.matchId != null && candidate.unrecorded.isEmpty())
                .thenComparing(candidate -> candidate.title, String.CASE_INSENSITIVE_ORDER));
        return found;
    }

    /** One charge per day, oldest first; null when one day has charges of different amounts. */
    private static List<Charge> charges(List<Txn> txns) {
        Map<LocalDate, BigDecimal> byDay = new TreeMap<>();
        for (Txn txn : txns) {
            BigDecimal previous = byDay.put(txn.time.toLocalDate(), txn.amount);
            if (previous != null && previous.compareTo(txn.amount) != 0) {
                return null;
            }
        }
        List<Charge> charges = new ArrayList<>();
        for (Map.Entry<LocalDate, BigDecimal> day : byDay.entrySet()) {
            charges.add(new Charge(day.getKey(), day.getValue()));
        }
        return charges;
    }

    private static List<LocalDate> dates(List<Charge> charges) {
        List<LocalDate> dates = new ArrayList<>();
        for (Charge charge : charges) {
            dates.add(charge.date);
        }
        return dates;
    }

    /**
     * Adds {@code charges} as a candidate when they look like a subscription. {@code alone}: the only
     * charge with this merchant and description in the whole bill.
     */
    private static void addCandidate(List<Candidate> found, List<Txn> txns, List<Charge> charges, boolean alone,
                                     Bill bill, Ledger ledger, LocalDate today) {
        if (charges == null || charges.isEmpty()) {
            return;
        }
        Txn latest = txns.get(txns.size() - 1);
        String counterparty = latest.counterparty, item = latest.item;
        String lowered = item.toLowerCase(Locale.ROOT);
        boolean worded = SUBSCRIPTION_WORDS.matcher(lowered).find();
        boolean utility = UTILITY_WORDS.matcher(latest.kind + " " + counterparty + " " + item).find();
        Services.Service service = service(item);
        if (service == null) {
            service = service(counterparty);
        }
        LocalDate last = charges.get(charges.size() - 1).date;
        Subscription.Cycle cycle = fit(dates(charges));
        boolean guessed = false;
        boolean likely;
        if (cycle != null) {
            likely = charges.size() >= 3 || worded || service != null;
        } else if (worded) {
            Subscription.Cycle named = cycleFromWords(item);
            cycle = named != null ? named : service != null ? service.cycle : Subscription.Cycle.MONTHLY;
            guessed = true;
            likely = named != null && charges.size() == 1;
        } else if (alone && service != null && (norm(counterparty + item).contains(norm(service.title))
                || MEMBER_WORDS.matcher((counterparty + " " + item).toLowerCase(Locale.ROOT)).find())) {
            // One plain charge from a known service: a yearly plan, or a one-off purchase. When the bill
            // goes on past the service's usual next charge without one, the plan was longer: say a year.
            cycle = service.cycle;
            if (step(last, cycle, 1).plusDays(tolerance(cycle)).isBefore(bill.to)) {
                cycle = Subscription.Cycle.YEARLY;
            }
            guessed = true;
            likely = false;
        } else {
            return;
        }
        LocalDate expected = step(last, cycle, 1);
        boolean stopped = expected.plusDays(tolerance(cycle)).isBefore(bill.to);
        LocalDate next = expected;
        while (!stopped && next.isBefore(today)) {
            next = step(next, cycle, 1);
        }
        String title = service != null ? service.title : title(item, counterparty);
        Subscription match = match(ledger, title, counterparty + " " + item, service, charges);
        List<Charge> unrecorded = new ArrayList<>();
        for (Charge charge : charges) {
            if (match == null || !recorded(ledger, match.id, charge.date)) {
                unrecorded.add(charge);
            }
        }
        if (match != null) {
            likely &= !unrecorded.isEmpty();
        } else {
            // A household bill already tracked as a subscription stays ticked; a new one never is.
            likely &= !stopped && !utility;
        }
        found.add(new Candidate(counterparty, item, bill.source, latest.method, title,
                service != null ? service.category : "", charges.get(charges.size() - 1).amount, cycle,
                Collections.unmodifiableList(charges), guessed, stopped, next,
                match == null ? null : match.id, Collections.unmodifiableList(unrecorded), utility, likely));
    }

    /** A catalogue service named in {@code text}; the broad 京东 and 淘宝 need their membership's name. */
    static Services.Service service(String text) {
        Icons.Preset preset = Icons.preset(text);
        if (preset == null) {
            return null;
        }
        String lowered = text.toLowerCase(Locale.ROOT);
        for (Services.Service service : Services.ALL) {
            if (Icons.preset(service.title) != preset) {
                continue;
            }
            if (service.title.startsWith("京东") && !lowered.contains("plus")
                    || service.title.startsWith("淘宝") && !lowered.contains("88vip")) {
                return null;
            }
            return service;
        }
        return null;
    }

    private static final Pattern NOISE = Pattern.compile(
            "自动续费|连续包[月季年]|自动扣费|自动扣款|代扣|扣款|订单号?[:：]?\\s*[0-9A-Za-z]*|(?=[0-9A-Za-z]*[0-9])[0-9A-Za-z]{12,}|[0-9]{4,}");
    private static final Set<String> GENERIC = new HashSet<>(java.util.Arrays.asList(
            "", "/", "商品", "消费", "付款", "收款", "充值", "支付", "交易", "商户消费", "扫二维码付款", "二维码收款",
            "其他", "其它", "订单", "服务"));

    /** The description without renewal wording and order numbers. */
    static String cleanItem(String item) {
        return NOISE.matcher(item).replaceAll("").replaceAll("^[\\s\\-—_/|·:：,，.。()（）]+|[\\s\\-—_/|·:：,，.。()（）]+$", "");
    }

    /** A readable name: the cleaned description when it says something, else the merchant without its company suffix. */
    static String title(String item, String counterparty) {
        String cleaned = cleanItem(item);
        String name;
        if (!GENERIC.contains(cleaned) && cleaned.length() >= 2 && cleaned.length() <= 30
                && !cleaned.matches("[0-9\\p{Punct}\\s]+")) {
            name = cleaned;
        } else {
            name = counterparty.replaceAll("[（(]中国[）)]", "")
                    .replaceAll("(股份有限公司|有限责任公司|有限公司|公司)$", "")
                    .replaceAll("(网络科技|信息科技|信息技术|网络技术|电子商务|文化传媒|科技|技术|传媒|文化|网络|信息|商贸|贸易)+$", "")
                    .replaceAll("^(北京|上海|深圳|杭州|广州|南京|成都|武汉|天津|重庆|苏州|西安|厦门)市?", "")
                    .trim();
            if (name.length() < 2) {
                name = !counterparty.trim().isEmpty() ? counterparty.trim() : item.trim();
            }
        }
        if (name.isEmpty()) {
            name = "订阅";
        }
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    /**
     * The existing subscription this is: one that already has a payment of the same amount within
     * two days of a charge, else one whose name appears in the bill text or that is the same
     * catalogue service.
     */
    private static Subscription match(Ledger ledger, String title, String text, Services.Service service,
                                      List<Charge> charges) {
        for (Payment payment : ledger.payments) {
            Subscription entry = ledger.subscription(payment.subscriptionId);
            if (entry == null || !CURRENCY.equals(payment.currency)) {
                continue;
            }
            for (Charge charge : charges) {
                if (payment.amount.compareTo(charge.amount) == 0
                        && Math.abs(ChronoUnit.DAYS.between(payment.date, charge.date)) <= 2) {
                    return entry;
                }
            }
        }
        String haystack = norm(text);
        String name = norm(title);
        Icons.Preset preset = service == null ? null : Icons.preset(service.title);
        for (Subscription entry : ledger.subscriptions) {
            String other = norm(entry.title);
            if (other.length() >= 2 && (haystack.contains(other) || other.equals(name))
                    || preset != null && Icons.preset(entry.title) == preset) {
                return entry;
            }
        }
        return null;
    }

    /** Whether {@code subscriptionId} has a payment within five days of {@code date}. */
    private static boolean recorded(Ledger ledger, String subscriptionId, LocalDate date) {
        for (Payment payment : ledger.paymentsOf(subscriptionId)) {
            if (Math.abs(ChronoUnit.DAYS.between(payment.date, date)) <= 5) {
                return true;
            }
        }
        return false;
    }

    // --- Applying ---------------------------------------------------------------------------

    /**
     * Adds the chosen candidates: a new subscription (自动续费, or 已停止 when it stopped) for each
     * one without a match, then their unrecorded charges as payments ({@code Payment.idFor}, so a
     * second import of the same bill adds nothing). Never touches wallets.
     */
    static Ledger apply(Ledger ledger, List<Choice> choices, Rates rates, LocalDate today) {
        Ledger next = ledger;
        for (Choice choice : choices) {
            Candidate candidate = choice.candidate;
            Subscription target = candidate.matchId == null ? null : next.subscription(candidate.matchId);
            if (target == null) {
                Subscription.Builder builder = new Subscription.Builder();
                builder.title = choice.title.trim();
                builder.amount = candidate.amount;
                builder.currency = CURRENCY;
                builder.cycle = candidate.cycle;
                builder.anchor = candidate.next;
                builder.mode = candidate.stopped ? Subscription.Mode.ENDED : Subscription.Mode.AUTO;
                builder.reminderDays = candidate.stopped ? -1 : 3;
                builder.payment = candidate.paymentLabel();
                builder.category = candidate.category;
                Subscription created = builder.build();
                next = next.upsert(created, today);
                target = next.subscription(created.id);
            }
            for (Charge charge : candidate.unrecorded) {
                if (recorded(next, target.id, charge.date)) {
                    continue;
                }
                Subscription.Builder priced = target.toBuilder();
                priced.amount = charge.amount;
                priced.currency = CURRENCY;
                Ledger.Money cost = next.costForManualPayment(priced.build(), rates);
                next = next.addPayment(new Payment(Payment.idFor(target.id, charge.date), target.id, target.title,
                        charge.date, charge.amount, CURRENCY, cost.amount, cost.currency, target.splitWays, null, false));
            }
        }
        return next;
    }
}
