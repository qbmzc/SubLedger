package com.subledger.mobile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Writes one PDF out of JPEG pictures and the pages of other PDFs. Pages are copied as they are
 * (text, fonts and vectors stay sharp and searchable), and JPEG data is embedded without encoding
 * it again. Stamps and signatures, which electronic invoices often keep as annotations that some
 * viewers do not draw, become part of the page. Pure Java: the framework can only draw new PDFs.
 *
 * <p>Nothing of a source is written until all of it was read, so a source that throws
 * {@link Unreadable} leaves the book as it was and the caller can add it some other way.
 */
final class PdfBook {
    /** The source cannot be copied (encrypted, damaged, or uses hidden layers). */
    static final class Unreadable extends IOException {
        Unreadable(String message) {
            super(message);
        }
    }

    /** A4 in points, and the margin around a picture. */
    static final float A4_WIDTH = 595, A4_HEIGHT = 842, MARGIN = 28;
    private static final int CATALOG = 1, PAGES = 2;
    private static final int MAX_PAGES = 1000;

    private final OutputStream out;
    private long written;
    /** File offset of each object by number; index 0 is unused. */
    private final List<Long> offsets = new ArrayList<>(Arrays.asList(0L, 0L, 0L));
    /** Page objects in reading order. */
    private final List<Integer> pages = new ArrayList<>();
    /** Bookmarks in reading order: title and page object. */
    private final List<Bookmark> bookmarks = new ArrayList<>();

    private static final class Bookmark {
        final String title;
        final int page;

        Bookmark(String title, int page) {
            this.title = title;
            this.page = page;
        }
    }

    PdfBook(OutputStream out) throws IOException {
        this.out = out;
        // The comment marks the file as binary for tools that look at the first bytes.
        write("%PDF-1.7\n%\u00E2\u00E3\u00CF\u00D3\n");
    }

    int pages() {
        return pages.size();
    }

    // --- Writing ----------------------------------------------------------------------------

    /** Adds a picture centred on an A4 page, upright or lying to match it. */
    void image(byte[] jpeg, String title) throws IOException {
        int[] size = jpegSize(jpeg);
        boolean wide = size[0] > size[1];
        image(jpeg, size, wide ? A4_HEIGHT : A4_WIDTH, wide ? A4_WIDTH : A4_HEIGHT, MARGIN, title);
    }

    /** Adds a picture that fills a page of the given size in points (a page rendered elsewhere). */
    void image(byte[] jpeg, float width, float height, String title) throws IOException {
        image(jpeg, jpegSize(jpeg), width, height, 0, title);
    }

    private void image(byte[] jpeg, int[] size, float width, float height, float margin, String title) throws IOException {
        float scale = Math.min((width - 2 * margin) / size[0], (height - 2 * margin) / size[1]);
        if (margin > 0) {
            // A small picture is not blown up beyond one pixel per point.
            scale = Math.min(scale, 1);
        }
        float w = size[0] * scale, h = size[1] * scale;
        int picture = number();
        object(picture, "<</Type/XObject/Subtype/Image/Width " + size[0] + "/Height " + size[1]
                + "/BitsPerComponent 8/ColorSpace/" + (size[2] == 1 ? "DeviceGray" : "DeviceRGB")
                + "/Filter/DCTDecode/Length " + jpeg.length + ">>", jpeg, 0, jpeg.length);
        int content = number();
        byte[] draw = latin("q " + decimal(w) + " 0 0 " + decimal(h) + " " + decimal((width - w) / 2) + " "
                + decimal((height - h) / 2) + " cm /Im0 Do Q\n");
        object(content, "<</Length " + draw.length + ">>", draw, 0, draw.length);
        int page = number();
        object(page, "<</Type/Page/Parent " + PAGES + " 0 R/MediaBox[0 0 " + decimal(width) + " " + decimal(height)
                + "]/Resources<</XObject<</Im0 " + picture + " 0 R>>>>/Contents " + content + " 0 R>>", null, 0, 0);
        if (title != null) {
            bookmarks.add(new Bookmark(title, page));
        }
        pages.add(page);
    }

    /** Adds every page of another PDF at the end, or before everything else; returns how many. */
    int append(byte[] pdf, String title, boolean front) throws IOException {
        // Read everything the pages use before writing the first byte.
        int free = offsets.size();
        Copy copy;
        List<Integer> numbers = new ArrayList<>();
        try {
            Source source = new Source(pdf);
            copy = new Copy(source);
            for (Map<String, Object> page : source.pages()) {
                numbers.add(copy.add(page));
            }
            copy.collect();
            if (numbers.isEmpty()) {
                throw new Unreadable("没有页面");
            }
        } catch (IOException | RuntimeException ex) {
            // Only reading so far: give the numbers back, so the index has no holes.
            offsets.subList(free, offsets.size()).clear();
            throw ex instanceof Unreadable ? (Unreadable) ex : new Unreadable("文件损坏");
        }
        for (Map.Entry<Integer, Object> object : copy.objects.entrySet()) {
            StringBuilder text = new StringBuilder();
            Object value = object.getValue();
            if (value instanceof Stream) {
                Stream stream = (Stream) value;
                copy.write(text, stream.dict);
                object(object.getKey(), text.toString(), stream.data, stream.start, stream.length);
            } else {
                copy.write(text, value);
                object(object.getKey(), text.toString(), null, 0, 0);
            }
        }
        pages.addAll(front ? 0 : pages.size(), numbers);
        if (title != null) {
            bookmarks.add(front ? 0 : bookmarks.size(), new Bookmark(title, numbers.get(0)));
        }
        return numbers.size();
    }

    /** Writes the page tree, bookmarks and index. The book cannot be used afterwards. */
    void finish(String title) throws IOException {
        StringBuilder kids = new StringBuilder();
        for (int page : pages) {
            kids.append(page).append(" 0 R ");
        }
        object(PAGES, "<</Type/Pages/Count " + pages.size() + "/Kids[" + kids.toString().trim() + "]>>", null, 0, 0);
        String outline = "";
        if (!bookmarks.isEmpty()) {
            int root = number(), first = offsets.size(), count = bookmarks.size();
            for (int i = 0; i < count; i++) {
                int item = number();
                object(item, "<</Title " + text(bookmarks.get(i).title) + "/Parent " + root + " 0 R/Dest["
                        + bookmarks.get(i).page + " 0 R/Fit]" + (i > 0 ? "/Prev " + (item - 1) + " 0 R" : "")
                        + (i < count - 1 ? "/Next " + (item + 1) + " 0 R" : "") + ">>", null, 0, 0);
            }
            object(root, "<</Type/Outlines/First " + first + " 0 R/Last " + (first + count - 1) + " 0 R/Count "
                    + count + ">>", null, 0, 0);
            outline = "/Outlines " + root + " 0 R";
        }
        object(CATALOG, "<</Type/Catalog/Pages " + PAGES + " 0 R" + outline + ">>", null, 0, 0);
        int info = number();
        object(info, "<</Title " + text(title) + ">>", null, 0, 0);
        long start = written;
        StringBuilder index = new StringBuilder("xref\n0 " + offsets.size() + "\n0000000000 65535 f \n");
        for (int i = 1; i < offsets.size(); i++) {
            index.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets.get(i)));
        }
        write(index + "trailer\n<</Size " + offsets.size() + "/Root " + CATALOG + " 0 R/Info " + info
                + " 0 R>>\nstartxref\n" + start + "\n%%EOF\n");
        out.flush();
    }

    private int number() {
        offsets.add(0L);
        return offsets.size() - 1;
    }

    private void object(int number, String value, byte[] stream, int start, int length) throws IOException {
        offsets.set(number, written);
        write(number + " 0 obj\n" + value);
        if (stream != null) {
            write("\nstream\n");
            out.write(stream, start, length);
            written += length;
            write("\nendstream");
        }
        write("\nendobj\n");
    }

    private void write(String text) throws IOException {
        byte[] bytes = latin(text);
        out.write(bytes);
        written += bytes.length;
    }

    private static byte[] latin(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** A text string any viewer reads: UTF-16 with a byte order mark, in hex. */
    private static String text(String value) {
        StringBuilder hex = new StringBuilder("<FEFF");
        for (int i = 0; i < value.length(); i++) {
            hex.append(String.format(Locale.ROOT, "%04X", (int) value.charAt(i)));
        }
        return hex.append('>').toString();
    }

    /** PDF numbers have no exponent. */
    private static String decimal(double value) throws Unreadable {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new Unreadable("数值无效");
        }
        return new BigDecimal(value).setScale(5, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    /** Width, height and number of colour components (1 or 3) from the JPEG's frame header. */
    static int[] jpegSize(byte[] data) throws Unreadable {
        if (data.length < 4 || (data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) {
            throw new Unreadable("不是 JPEG 图片");
        }
        int at = 2;
        while (at + 9 < data.length) {
            if ((data[at] & 0xFF) != 0xFF) {
                break;
            }
            int marker = data[at + 1] & 0xFF;
            if (marker == 0xFF) {
                at++;
                continue;
            }
            if (marker >= 0xC0 && marker <= 0xC2) {
                int height = (data[at + 5] & 0xFF) << 8 | data[at + 6] & 0xFF;
                int width = (data[at + 7] & 0xFF) << 8 | data[at + 8] & 0xFF;
                int parts = data[at + 9] & 0xFF;
                if (width == 0 || height == 0 || (data[at + 4] & 0xFF) != 8 || parts != 1 && parts != 3) {
                    break;
                }
                return new int[]{width, height, parts};
            }
            at += 2 + ((data[at + 2] & 0xFF) << 8 | data[at + 3] & 0xFF);
        }
        throw new Unreadable("无法识别的 JPEG 图片");
    }

    // --- Copying pages ----------------------------------------------------------------------

    /** The objects some pages of one source need, renumbered for this book. */
    private final class Copy {
        final Source source;
        /** New object number → value, in writing order. */
        final Map<Integer, Object> objects = new LinkedHashMap<>();
        /** Source object number → new one. */
        private final Map<Integer, Integer> numbers = new HashMap<>();
        private final List<Object> pending = new ArrayList<>();

        Copy(Source source) {
            this.source = source;
        }

        private int put(Object value) {
            int number = number();
            objects.put(number, value);
            pending.add(value);
            return number;
        }

        /** Adds a page that has its inherited attributes filled in. */
        int add(Map<String, Object> page) throws IOException {
            Map<String, Object> copy = new LinkedHashMap<>();
            copy.put("/Type", "/Page");
            for (String key : new String[]{"/MediaBox", "/CropBox", "/Rotate", "/UserUnit", "/Group", "/Resources", "/Contents"}) {
                if (page.get(key) != null) {
                    copy.put(key, page.get(key));
                }
            }
            flatten(page, copy);
            copy.put("/Parent", new Own(PAGES));
            return put(copy);
        }

        /**
         * Draws the appearance of each visible annotation (stamps, signatures, filled fields) as part
         * of the page, the way ISO 32000 12.5.5 places it.
         */
        private void flatten(Map<String, Object> page, Map<String, Object> copy) throws IOException {
            Object annotations = source.resolve(page.get("/Annots"));
            if (!(annotations instanceof List)) {
                return;
            }
            StringBuilder draw = new StringBuilder();
            Map<String, Object> forms = new LinkedHashMap<>();
            for (Object item : (List<?>) annotations) {
                Map<String, Object> annotation = source.dict(item);
                if (annotation == null || "/Popup".equals(source.resolve(annotation.get("/Subtype")))) {
                    continue;
                }
                int flags = annotation.get("/F") == null ? 0 : (int) source.real(annotation.get("/F"));
                Map<String, Object> looks = source.dict(annotation.get("/AP"));
                // Hidden (2) and NoView (32) annotations are not shown on screen either.
                if ((flags & (2 | 32)) != 0 || looks == null) {
                    continue;
                }
                Object look = source.resolve(looks.get("/N"));
                if (look instanceof Map) {
                    Object state = source.resolve(annotation.get("/AS"));
                    look = state == null ? null : source.resolve(((Map<?, ?>) look).get(state));
                }
                if (!(look instanceof Stream)) {
                    continue;
                }
                Stream form = (Stream) look;
                double[] rect = source.box(annotation.get("/Rect")), box = source.box(form.dict.get("/BBox"));
                if (rect == null || box == null) {
                    continue;
                }
                double[] m = {1, 0, 0, 1, 0, 0};
                Object matrix = source.resolve(form.dict.get("/Matrix"));
                if (matrix instanceof List && ((List<?>) matrix).size() == 6) {
                    for (int i = 0; i < 6; i++) {
                        m[i] = source.real(((List<?>) matrix).get(i));
                    }
                }
                double left = Double.MAX_VALUE, bottom = Double.MAX_VALUE, right = -Double.MAX_VALUE, top = -Double.MAX_VALUE;
                for (int corner = 0; corner < 4; corner++) {
                    double x = box[(corner & 1) == 0 ? 0 : 2], y = box[(corner & 2) == 0 ? 1 : 3];
                    double px = m[0] * x + m[2] * y + m[4], py = m[1] * x + m[3] * y + m[5];
                    left = Math.min(left, px);
                    right = Math.max(right, px);
                    bottom = Math.min(bottom, py);
                    top = Math.max(top, py);
                }
                if (right - left < 1e-6 || top - bottom < 1e-6 || rect[2] - rect[0] < 1e-6 || rect[3] - rect[1] < 1e-6) {
                    // An invisible signature.
                    continue;
                }
                double sx = (rect[2] - rect[0]) / (right - left), sy = (rect[3] - rect[1]) / (top - bottom);
                Map<String, Object> dict = new LinkedHashMap<>(form.dict);
                dict.put("/Type", "/XObject");
                dict.put("/Subtype", "/Form");
                String name = "/SubLedgerNote" + forms.size();
                forms.put(name, new Own(put(new Stream(dict, form.data, form.start, form.length))));
                draw.append("q ").append(decimal(sx)).append(" 0 0 ").append(decimal(sy)).append(' ')
                        .append(decimal(rect[0] - left * sx)).append(' ').append(decimal(rect[1] - bottom * sy))
                        .append(" cm ").append(name).append(" Do Q\n");
            }
            if (forms.isEmpty()) {
                return;
            }
            Map<String, Object> resources = new LinkedHashMap<>();
            Map<String, Object> inherited = source.dict(page.get("/Resources"));
            if (inherited != null) {
                resources.putAll(inherited);
            }
            Map<String, Object> drawn = source.dict(resources.get("/XObject"));
            if (drawn != null) {
                for (Map.Entry<String, Object> entry : drawn.entrySet()) {
                    forms.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
            resources.put("/XObject", forms);
            copy.put("/Resources", resources);
            // The page's own content is fenced off, so its transformations do not move the stamps.
            List<Object> contents = new ArrayList<>();
            contents.add(new Own(put(plain("q\n"))));
            Object original = page.get("/Contents");
            Object resolved = source.resolve(original);
            if (resolved instanceof List) {
                contents.addAll((List<?>) resolved);
            } else if (resolved instanceof Stream) {
                contents.add(original);
            }
            contents.add(new Own(put(plain("\nQ\n" + draw))));
            copy.put("/Contents", contents);
        }

        private Stream plain(String content) {
            byte[] bytes = latin(content);
            return new Stream(new LinkedHashMap<>(), bytes, 0, bytes.length);
        }

        /** Follows every reference from the pages, giving each object found a new number. */
        void collect() throws IOException {
            // Breadth first over a growing list; documents nest deeper than the call stack allows.
            for (int i = 0; i < pending.size(); i++) {
                Object value = pending.get(i);
                if (value instanceof Stream) {
                    value = ((Stream) value).dict;
                }
                if (value instanceof Map) {
                    pending.addAll(((Map<?, ?>) value).values());
                } else if (value instanceof List) {
                    pending.addAll((List<?>) value);
                } else if (value instanceof Ref && !numbers.containsKey(((Ref) value).number)) {
                    Object target = source.resolve(value);
                    if (target instanceof Map) {
                        Object type = ((Map<?, ?>) target).get("/Type");
                        if ("/Page".equals(type) || "/Pages".equals(type) || "/Catalog".equals(type)) {
                            // A way back into the source's page tree would drag in the whole document.
                            target = null;
                        }
                    }
                    numbers.put(((Ref) value).number, target == null ? 0 : put(target));
                }
                pending.set(i, null);
            }
        }

        void write(StringBuilder text, Object value) {
            if (value instanceof Map) {
                text.append("<<");
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                    text.append(entry.getKey()).append(' ');
                    write(text, entry.getValue());
                    text.append('\n');
                }
                text.append(">>");
            } else if (value instanceof List) {
                text.append('[');
                for (Object item : (List<?>) value) {
                    write(text, item);
                    text.append(' ');
                }
                text.append(']');
            } else if (value instanceof Own) {
                text.append(((Own) value).number).append(" 0 R");
            } else if (value instanceof Ref) {
                int number = numbers.get(((Ref) value).number);
                text.append(number == 0 ? "null" : number + " 0 R");
            } else {
                text.append(value);
            }
        }
    }

    // --- Reading PDFs -----------------------------------------------------------------------

    /** A reference inside the source. */
    private static final class Ref {
        final int number;

        Ref(int number) {
            this.number = number;
        }
    }

    /** A reference to an object of the book being written. */
    private static final class Own {
        final int number;

        Own(int number) {
            this.number = number;
        }
    }

    /** A stream's dictionary and its data as stored (still compressed). */
    private static final class Stream {
        final Map<String, Object> dict;
        final byte[] data;
        final int start, length;

        Stream(Map<String, Object> dict, byte[] data, int start, int length) {
            this.dict = new LinkedHashMap<>(dict);
            this.dict.put("/Length", Integer.toString(length));
            this.data = data;
            this.start = start;
            this.length = length;
        }
    }

    /**
     * Reads the objects of a PDF. Dictionaries are maps, arrays lists, and everything that is copied
     * unchanged (numbers, strings, names with their slash, true, false, null) is its own text in
     * Latin-1. Damaged files are not repaired.
     */
    private static final class Source {
        private static final int MAX_DEPTH = 200, MAX_INFLATED = 64 * 1024 * 1024;
        private final byte[] data;
        /** Object number → {1, offset}, {2, object stream, index} or {0} when deleted. */
        private final Map<Integer, long[]> index = new HashMap<>();
        private final Map<Integer, Object> loaded = new HashMap<>();
        private final Map<Integer, List<Object>> packed = new HashMap<>();
        private final Set<Integer> loading = new HashSet<>();
        private Map<String, Object> trailer;

        Source(byte[] data) throws IOException {
            this.data = data;
            int mark = lastIndexOf("startxref");
            if (mark < 0) {
                throw new Unreadable("没有索引");
            }
            Lexer lexer = new Lexer(data, mark + 9);
            Set<Long> visited = new HashSet<>();
            long next = whole(lexer.read());
            while (next >= 0 && visited.add(next)) {
                next = section(next, visited);
            }
            if (trailer.get("/Encrypt") != null) {
                throw new Unreadable("文件已加密");
            }
        }

        private int lastIndexOf(String word) {
            byte[] key = latin(word);
            for (int i = data.length - key.length; i >= 0; i--) {
                int j = 0;
                while (j < key.length && data[i + j] == key[j]) {
                    j++;
                }
                if (j == key.length) {
                    return i;
                }
            }
            return -1;
        }

        /** Reads one index section; newer sections come first, so known objects stay. Returns the previous one's offset or -1. */
        private long section(long offset, Set<Long> visited) throws IOException {
            Lexer lexer = new Lexer(data, position(offset));
            Map<String, Object> dict;
            if (lexer.take("xref")) {
                List<Integer> deleted = new ArrayList<>();
                while (!lexer.take("trailer")) {
                    int first = (int) whole(lexer.read()), count = (int) whole(lexer.read());
                    for (int i = 0; i < count; i++) {
                        long at = whole(lexer.read());
                        lexer.read();
                        boolean used = lexer.take("n");
                        if (!used && !lexer.take("f")) {
                            throw new Unreadable("索引损坏");
                        }
                        if (used) {
                            index.putIfAbsent(first + i, new long[]{1, at});
                        } else {
                            deleted.add(first + i);
                        }
                    }
                }
                dict = map(lexer.read());
                if (trailer == null) {
                    trailer = dict;
                }
                Object hybrid = dict.get("/XRefStm");
                if (hybrid != null && visited.add(whole(hybrid))) {
                    // Word writes both kinds of index: the table calls the packed objects deleted.
                    section(whole(hybrid), visited);
                }
                for (int number : deleted) {
                    index.putIfAbsent(number, new long[]{0});
                }
            } else {
                Object value = indirect(position(offset), -1);
                if (!(value instanceof Stream)) {
                    throw new Unreadable("索引损坏");
                }
                Stream stream = (Stream) value;
                dict = stream.dict;
                if (trailer == null) {
                    trailer = dict;
                }
                packedIndex(stream);
            }
            return dict.get("/Prev") == null ? -1 : whole(dict.get("/Prev"));
        }

        private void packedIndex(Stream stream) throws IOException {
            byte[] table = inflate(stream);
            List<Object> widths = list(stream.dict.get("/W"));
            int[] w = {(int) whole(widths.get(0)), (int) whole(widths.get(1)), (int) whole(widths.get(2))};
            int entry = w[0] + w[1] + w[2];
            if (w[0] < 0 || w[1] < 0 || w[2] < 0 || w[0] > 8 || w[1] > 8 || w[2] > 8 || entry == 0) {
                throw new Unreadable("索引损坏");
            }
            List<Object> ranges = stream.dict.get("/Index") == null
                    ? Arrays.asList("0", stream.dict.get("/Size")) : list(stream.dict.get("/Index"));
            int at = 0;
            for (int r = 0; r + 1 < ranges.size(); r += 2) {
                int first = (int) whole(ranges.get(r)), count = (int) whole(ranges.get(r + 1));
                for (int i = 0; i < count && at + entry <= table.length; i++) {
                    long[] fields = new long[3];
                    for (int f = 0; f < 3; f++) {
                        for (int b = 0; b < w[f]; b++) {
                            fields[f] = fields[f] << 8 | table[at++] & 0xFF;
                        }
                    }
                    long type = w[0] == 0 ? 1 : fields[0];
                    index.putIfAbsent(first + i, type == 1 ? new long[]{1, fields[1]}
                            : type == 2 ? new long[]{2, fields[1], fields[2]} : new long[]{0});
                }
            }
        }

        private int position(long offset) throws Unreadable {
            if (offset < 0 || offset >= data.length) {
                throw new Unreadable("索引损坏");
            }
            return (int) offset;
        }

        /** The object at an offset; {@code expected} is the number it must have, or -1 for any. */
        private Object indirect(int offset, int expected) throws IOException {
            Lexer lexer = new Lexer(data, offset);
            long number = whole(lexer.read());
            whole(lexer.read());
            if (!lexer.take("obj") || expected >= 0 && number != expected) {
                throw new Unreadable("索引损坏");
            }
            Object value = lexer.read();
            if (!(value instanceof Map) || !lexer.take("stream")) {
                return value;
            }
            int start = lexer.at;
            if (start < data.length && data[start] == '\r') {
                start++;
            }
            if (start < data.length && data[start] == '\n') {
                start++;
            }
            Map<String, Object> dict = map(value);
            int length = (int) Math.max(0, Math.min(Integer.MAX_VALUE, whole(resolve(dict.get("/Length")))));
            if (length > data.length - start || !new Lexer(data, start + length).take("endstream")) {
                throw new Unreadable("数据长度不对");
            }
            return new Stream(dict, data, start, length);
        }

        /** Follows references; a missing object is null, as the format defines. */
        Object resolve(Object value) throws IOException {
            for (int hops = 0; value instanceof Ref; hops++) {
                if (hops > 20) {
                    throw new Unreadable("引用循环");
                }
                value = load(((Ref) value).number);
            }
            return "null".equals(value) ? null : value;
        }

        private Object load(int number) throws IOException {
            if (loaded.containsKey(number)) {
                return loaded.get(number);
            }
            long[] entry = index.get(number);
            Object value = null;
            if (entry != null && entry[0] != 0) {
                if (!loading.add(number)) {
                    throw new Unreadable("引用循环");
                }
                if (entry[0] == 1) {
                    value = indirect(position(entry[1]), number);
                } else {
                    List<Object> objects = unpack((int) entry[1]);
                    // Pairs of object number and value.
                    for (int i = 0; i < objects.size(); i += 2) {
                        if (objects.get(i).equals(number)) {
                            value = objects.get(i + 1);
                        }
                    }
                }
                loading.remove(number);
            }
            loaded.put(number, value);
            return value;
        }

        private List<Object> unpack(int container) throws IOException {
            List<Object> objects = packed.get(container);
            if (objects == null) {
                Object value = load(container);
                if (!(value instanceof Stream)) {
                    throw new Unreadable("对象流损坏");
                }
                Stream stream = (Stream) value;
                byte[] content = inflate(stream);
                int count = (int) whole(resolve(stream.dict.get("/N")));
                int first = (int) whole(resolve(stream.dict.get("/First")));
                Lexer head = new Lexer(content, 0);
                objects = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    int number = (int) whole(head.read());
                    long at = first + whole(head.read());
                    if (at < 0 || at > content.length) {
                        throw new Unreadable("对象流损坏");
                    }
                    objects.add(number);
                    objects.add(new Lexer(content, (int) at).read());
                }
                packed.put(container, objects);
            }
            return objects;
        }

        /** Decompresses an index or object stream (page data is never decompressed). */
        private byte[] inflate(Stream stream) throws IOException {
            Object filter = resolve(stream.dict.get("/Filter")), options = resolve(stream.dict.get("/DecodeParms"));
            if (filter instanceof List) {
                List<?> filters = (List<?>) filter;
                if (filters.size() > 1) {
                    throw new Unreadable("不支持的压缩方式");
                }
                filter = filters.isEmpty() ? null : resolve(filters.get(0));
                options = options instanceof List && !((List<?>) options).isEmpty()
                        ? resolve(((List<?>) options).get(0)) : options;
            }
            if (filter == null) {
                return Arrays.copyOfRange(stream.data, stream.start, stream.start + stream.length);
            }
            if (!"/FlateDecode".equals(filter)) {
                throw new Unreadable("不支持的压缩方式");
            }
            Inflater inflater = new Inflater();
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            try {
                inflater.setInput(stream.data, stream.start, stream.length);
                byte[] buffer = new byte[16 * 1024];
                while (!inflater.finished()) {
                    int count = inflater.inflate(buffer);
                    if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                        break;
                    }
                    plain.write(buffer, 0, count);
                    if (plain.size() > MAX_INFLATED) {
                        throw new Unreadable("数据过大");
                    }
                }
            } catch (DataFormatException ex) {
                throw new Unreadable("数据损坏");
            } finally {
                inflater.end();
            }
            return options instanceof Map ? unpredict(plain.toByteArray(), map(options)) : plain.toByteArray();
        }

        /** Undoes the PNG row filters that index streams are usually stored with. */
        private byte[] unpredict(byte[] rows, Map<String, Object> options) throws IOException {
            int predictor = option(options, "/Predictor", 1);
            if (predictor == 1) {
                return rows;
            }
            int step = Math.max(1, option(options, "/Colors", 1) * option(options, "/BitsPerComponent", 8) / 8);
            int width = (option(options, "/Columns", 1) * option(options, "/Colors", 1)
                    * option(options, "/BitsPerComponent", 8) + 7) / 8;
            if (predictor < 10 || width <= 0 || width > rows.length) {
                throw new Unreadable("不支持的压缩方式");
            }
            byte[] plain = new byte[rows.length / (width + 1) * width];
            for (int row = 0, from = 0, to = 0; to < plain.length; row++) {
                int filter = rows[from++];
                for (int i = 0; i < width; i++, to++) {
                    int left = i < step ? 0 : plain[to - step] & 0xFF;
                    int up = row == 0 ? 0 : plain[to - width] & 0xFF;
                    int corner = row == 0 || i < step ? 0 : plain[to - width - step] & 0xFF;
                    int guess;
                    switch (filter) {
                        case 0:
                            guess = 0;
                            break;
                        case 1:
                            guess = left;
                            break;
                        case 2:
                            guess = up;
                            break;
                        case 3:
                            guess = (left + up) / 2;
                            break;
                        case 4:
                            int p = left + up - corner;
                            int a = Math.abs(p - left), b = Math.abs(p - up), c = Math.abs(p - corner);
                            guess = a <= b && a <= c ? left : b <= c ? up : corner;
                            break;
                        default:
                            throw new Unreadable("数据损坏");
                    }
                    plain[to] = (byte) (rows[from++] + guess);
                }
            }
            return plain;
        }

        private int option(Map<String, Object> options, String key, int fallback) throws IOException {
            Object value = resolve(options.get(key));
            return value == null ? fallback : (int) whole(value);
        }

        /** Every page in order, with the attributes it inherits from the page tree. */
        List<Map<String, Object>> pages() throws IOException {
            Map<String, Object> catalog = dict(trailer.get("/Root"));
            if (catalog == null) {
                throw new Unreadable("没有页面");
            }
            Map<String, Object> layers = dict(catalog.get("/OCProperties"));
            Map<String, Object> shown = layers == null ? null : dict(layers.get("/D"));
            if (shown != null) {
                Object off = resolve(shown.get("/OFF"));
                if (off instanceof List && !((List<?>) off).isEmpty() || "/OFF".equals(resolve(shown.get("/BaseState")))) {
                    // Which layers are hidden is kept outside the pages, so a copy would show them.
                    throw new Unreadable("含有隐藏图层");
                }
            }
            List<Map<String, Object>> pages = new ArrayList<>();
            walk(catalog.get("/Pages"), new LinkedHashMap<>(), new HashSet<>(), pages, 0);
            return pages;
        }

        private void walk(Object node, Map<String, Object> inherited, Set<Integer> visited,
                          List<Map<String, Object>> pages, int depth) throws IOException {
            if (node instanceof Ref && !visited.add(((Ref) node).number) || depth > MAX_DEPTH) {
                throw new Unreadable("页面结构损坏");
            }
            Map<String, Object> dict = dict(node);
            if (dict == null) {
                throw new Unreadable("页面结构损坏");
            }
            Map<String, Object> attributes = new LinkedHashMap<>(inherited);
            Object kids = resolve(dict.get("/Kids"));
            if (kids instanceof List) {
                for (String key : new String[]{"/Resources", "/MediaBox", "/CropBox", "/Rotate"}) {
                    if (dict.get(key) != null) {
                        attributes.put(key, dict.get(key));
                    }
                }
                for (Object kid : (List<?>) kids) {
                    walk(kid, attributes, visited, pages, depth + 1);
                }
                return;
            }
            attributes.putAll(dict);
            if (box(attributes.get("/MediaBox")) == null || pages.size() >= MAX_PAGES) {
                throw new Unreadable("页面结构损坏");
            }
            pages.add(attributes);
        }

        /** The dictionary behind a value (for a stream, its own), or null. */
        Map<String, Object> dict(Object value) throws IOException {
            Object resolved = resolve(value);
            return resolved instanceof Map ? map(resolved) : null;
        }

        /** A rectangle as left, bottom, right, top, or null. */
        double[] box(Object value) throws IOException {
            Object resolved = resolve(value);
            if (!(resolved instanceof List) || ((List<?>) resolved).size() != 4) {
                return null;
            }
            double[] c = new double[4];
            for (int i = 0; i < 4; i++) {
                c[i] = real(((List<?>) resolved).get(i));
            }
            return new double[]{Math.min(c[0], c[2]), Math.min(c[1], c[3]), Math.max(c[0], c[2]), Math.max(c[1], c[3])};
        }

        double real(Object value) throws IOException {
            Object resolved = resolve(value);
            try {
                return Double.parseDouble((String) resolved);
            } catch (RuntimeException ex) {
                throw new Unreadable("数值无效");
            }
        }

        private static long whole(Object value) throws Unreadable {
            try {
                return Long.parseLong((String) value);
            } catch (RuntimeException ex) {
                throw new Unreadable("数值无效");
            }
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> map(Object value) throws Unreadable {
            if (!(value instanceof Map)) {
                throw new Unreadable("结构损坏");
            }
            return (Map<String, Object>) value;
        }

        @SuppressWarnings("unchecked")
        private List<Object> list(Object value) throws IOException {
            Object resolved = resolve(value);
            if (!(resolved instanceof List) || ((List<?>) resolved).size() < 2) {
                throw new Unreadable("结构损坏");
            }
            return (List<Object>) resolved;
        }
    }

    /** Splits PDF syntax into values; see {@link Source} for how they are represented. */
    private static final class Lexer {
        private final byte[] data;
        int at;
        private int depth;

        Lexer(byte[] data, int at) {
            this.data = data;
            this.at = at;
        }

        private static boolean space(int c) {
            return c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0;
        }

        private static boolean delimiter(int c) {
            return c == '/' || c == '<' || c == '>' || c == '[' || c == ']' || c == '(' || c == ')' || c == '%'
                    || c == '{' || c == '}';
        }

        private void skip() {
            while (at < data.length) {
                if (data[at] == '%') {
                    while (at < data.length && data[at] != '\n' && data[at] != '\r') {
                        at++;
                    }
                } else if (space(data[at])) {
                    at++;
                } else {
                    return;
                }
            }
        }

        /** Consumes {@code word} when it comes next. */
        boolean take(String word) {
            skip();
            int end = at + word.length();
            if (end > data.length || end < data.length && !space(data[end]) && !delimiter(data[end])) {
                return false;
            }
            for (int i = 0; i < word.length(); i++) {
                if (data[at + i] != word.charAt(i)) {
                    return false;
                }
            }
            at = end;
            return true;
        }

        private String since(int start) {
            return new String(data, start, at - start, StandardCharsets.ISO_8859_1);
        }

        private String word() {
            int start = at;
            while (at < data.length && !space(data[at]) && !delimiter(data[at])) {
                at++;
            }
            return since(start);
        }

        Object read() throws Unreadable {
            skip();
            if (at >= data.length || ++depth > 200) {
                throw new Unreadable("结构损坏");
            }
            try {
                int c = data[at];
                if (c == '/') {
                    at++;
                    return "/" + word();
                }
                if (c == '(') {
                    return string();
                }
                if (c == '[') {
                    at++;
                    List<Object> items = new ArrayList<>();
                    while (!ends(']')) {
                        items.add(read());
                    }
                    at++;
                    return items;
                }
                if (c == '<') {
                    if (at + 1 < data.length && data[at + 1] == '<') {
                        return dict();
                    }
                    int start = at;
                    while (at < data.length && data[at] != '>') {
                        at++;
                    }
                    at = Math.min(data.length, at + 1);
                    return since(start);
                }
                String word = word();
                if (word.matches("[0-9]{1,9}")) {
                    int after = at;
                    skip();
                    String generation = word();
                    if (generation.matches("[0-9]{1,5}") && take("R")) {
                        return new Ref(Integer.parseInt(word));
                    }
                    at = after;
                    return word;
                }
                if (word.matches("[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)") || word.equals("true") || word.equals("false")
                        || word.equals("null")) {
                    return word;
                }
                throw new Unreadable("结构损坏");
            } finally {
                depth--;
            }
        }

        private boolean ends(char c) throws Unreadable {
            skip();
            if (at >= data.length) {
                throw new Unreadable("结构损坏");
            }
            return data[at] == c;
        }

        private Map<String, Object> dict() throws Unreadable {
            at += 2;
            Map<String, Object> dict = new LinkedHashMap<>();
            while (!ends('>')) {
                Object key = read();
                if (!(key instanceof String) || !((String) key).startsWith("/")) {
                    throw new Unreadable("结构损坏");
                }
                Object value = read();
                if (!"null".equals(value)) {
                    dict.put((String) key, value);
                }
            }
            at += 2;
            return dict;
        }

        private String string() throws Unreadable {
            int start = at, open = 0;
            while (at < data.length) {
                int c = data[at++];
                if (c == '\\') {
                    at++;
                } else if (c == '(') {
                    open++;
                } else if (c == ')' && --open == 0) {
                    return since(start);
                }
            }
            throw new Unreadable("结构损坏");
        }
    }
}
