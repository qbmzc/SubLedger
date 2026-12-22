package com.subledger.mobile;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.text.TextPaint;
import android.text.TextUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@link MonthlyReport} as one PDF to hand in or print: optionally a table of the records, then
 * their invoices in the same order, each with a bookmark. Blocking; call off the main thread.
 */
final class PdfReport {
    /** Most pages of a file that has to be rendered; they are held in memory until all succeeded. */
    private static final int MAX_RENDERED = 100;
    private static final int WIDTH = (int) PdfBook.A4_WIDTH, HEIGHT = (int) PdfBook.A4_HEIGHT;
    // The table, in points. A document's own ink and paper, not UI colours.
    private static final int LEFT = 40, NAME = 108, AMOUNT = 392, MINE = 478, RIGHT = 555;
    private static final int HEAD = 104, ROW = 22, ROWS = 30;
    private static final int INK = Color.BLACK, FAINT = 0xFF666666, RULE = 0xFFCCCCCC;

    /** Pages written (0: one file handed over as it is), and invoices left out because they cannot be read. */
    final int pages, skipped;

    private PdfReport(int pages, int skipped) {
        this.pages = pages;
        this.skipped = skipped;
    }

    static PdfReport write(MonthlyReport report, boolean table, File folder, OutputStream out) throws IOException {
        if (!table && report.invoices() == 1) {
            Attachment only = report.files.keySet().iterator().next();
            File source = new File(folder, only.fileName());
            if (only.isPdf() && source.isFile()) {
                // A single PDF is handed over untouched, so its digital signature stays valid.
                Files.copy(source.toPath(), out);
                out.flush();
                return new PdfReport(0, 0);
            }
        }
        PdfBook book = new PdfBook(out);
        // First and last page of each record's invoices, counted from the first invoice.
        Map<String, int[]> places = new HashMap<>();
        int skipped = 0;
        for (Map.Entry<Attachment, String> entry : report.files.entrySet()) {
            Attachment attachment = entry.getKey();
            int before = book.pages();
            String name = entry.getValue();
            if (!add(book, new File(folder, attachment.fileName()), attachment.isPdf(),
                    name.substring(0, name.lastIndexOf('.')))) {
                skipped++;
                places.putIfAbsent(attachment.ownerId, null);
                continue;
            }
            int[] place = places.get(attachment.ownerId);
            places.put(attachment.ownerId, new int[]{place == null ? before + 1 : place[0], book.pages()});
        }
        if (table) {
            addTable(book, report, places);
        }
        if (book.pages() == 0) {
            throw new PdfBook.Unreadable("勾选的发票文件都无法读取");
        }
        book.finish("账单 " + report.label());
        return new PdfReport(book.pages(), skipped);
    }

    /** Adds one stored file; false when it is missing or cannot be read. Failing to write still throws. */
    private static boolean add(PdfBook book, File file, boolean pdf, String title) throws IOException {
        byte[] data;
        try {
            data = Files.readAllBytes(file.toPath());
        } catch (IOException ex) {
            return false;
        }
        try {
            if (pdf) {
                book.append(data, title, false);
            } else {
                book.image(data, title);
            }
            return true;
        } catch (PdfBook.Unreadable ex) {
            return pdf && render(book, file, title);
        }
    }

    /** Adds a PDF that cannot be copied (e.g. encrypted without a password) as pictures of its pages. */
    private static boolean render(PdfBook book, File file, String title) throws IOException {
        List<byte[]> pictures = new ArrayList<>();
        List<int[]> sizes = new ArrayList<>();
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer renderer = new PdfRenderer(descriptor)) {
            if (renderer.getPageCount() > MAX_RENDERED) {
                return false;
            }
            for (int i = 0; i < renderer.getPageCount(); i++) {
                try (PdfRenderer.Page page = renderer.openPage(i)) {
                    int width = page.getWidth(), height = page.getHeight();
                    // 200 dpi keeps small print and QR codes readable.
                    float scale = Math.min(200 / 72f, 3000f / Math.max(width, height));
                    Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
                    bitmap.eraseColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpeg);
                    bitmap.recycle();
                    pictures.add(jpeg.toByteArray());
                    sizes.add(new int[]{width, height});
                }
            }
        } catch (IOException | RuntimeException ex) {
            // Needs a password, or is damaged.
            return false;
        }
        for (int i = 0; i < pictures.size(); i++) {
            book.image(pictures.get(i), sizes.get(i)[0], sizes.get(i)[1], i == 0 ? title : null);
        }
        return !pictures.isEmpty();
    }

    // --- The table --------------------------------------------------------------------------

    /** Draws the table and puts it in front. It comes last because it names the invoices' pages. */
    private static void addTable(PdfBook book, MonthlyReport report, Map<String, int[]> places) throws IOException {
        List<String> notes = new ArrayList<>();
        if (!report.topUps.isEmpty()) {
            notes.add("充值不计入合计。");
        }
        if (report.unconverted > 0) {
            notes.add(report.unconverted + " 笔扣款缺少汇率，未计入合计。");
        }
        int lines = report.records() + (report.payments.isEmpty() ? 0 : 1) + (notes.isEmpty() ? 0 : 1);
        int sheets = (lines + ROWS - 1) / ROWS;
        List<String[]> rows = new ArrayList<>();
        for (Payment payment : report.payments) {
            BigDecimal mine = report.mine(payment);
            rows.add(new String[]{payment.date.toString(), payment.title,
                    LedgerActivity.money(payment.currency, payment.amount),
                    mine == null ? "缺少汇率" : LedgerActivity.money(report.base(), mine),
                    pagesOf(places, payment.id, sheets)});
        }
        for (TopUp topUp : report.topUps) {
            rows.add(new String[]{topUp.date.toString(), "充值 · " + report.walletName(topUp),
                    LedgerActivity.money(topUp.currency, topUp.amount),
                    topUp.paid == null ? "—" : LedgerActivity.money(topUp.paidCurrency, topUp.paid),
                    pagesOf(places, topUp.id, sheets)});
        }
        if (!report.payments.isEmpty()) {
            rows.add(new String[]{"合计", report.payments.size() + " 笔扣款", "",
                    LedgerActivity.money(report.base(), report.total), ""});
        }
        if (!notes.isEmpty()) {
            rows.add(new String[]{TextUtils.join("", notes)});
        }

        ByteArrayOutputStream drawn = new ByteArrayOutputStream();
        PdfDocument document = new PdfDocument();
        try {
            for (int sheet = 0; sheet < sheets; sheet++) {
                PdfDocument.Page page = document.startPage(
                        new PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, sheet + 1).create());
                draw(page.getCanvas(), report, rows.subList(sheet * ROWS, Math.min(rows.size(), (sheet + 1) * ROWS)),
                        sheet + 1, sheets);
                document.finishPage(page);
            }
            document.writeTo(drawn);
        } finally {
            document.close();
        }
        // PdfDocument writes a plain file that can always be copied.
        book.append(drawn.toByteArray(), "明细表", true);
    }

    /** Where a record's invoices are: 第 3 页, 第 3–4 页, or why there is none. */
    private static String pagesOf(Map<String, int[]> places, String id, int sheets) {
        int[] place = places.get(id);
        if (place == null) {
            return places.containsKey(id) ? "无法读取" : "无";
        }
        int first = place[0] + sheets, last = place[1] + sheets;
        return first == last ? "第 " + first + " 页" : "第 " + first + "–" + last + " 页";
    }

    private static void draw(Canvas canvas, MonthlyReport report, List<String[]> rows, int sheet, int sheets) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        text(canvas, paint, "账单明细", LEFT, 60, 20, INK, true, RIGHT - LEFT, false);
        String count = report.payments.isEmpty() ? "" : report.payments.size() + " 笔扣款";
        if (!report.topUps.isEmpty()) {
            count += (count.isEmpty() ? "" : "、") + report.topUps.size() + " 笔充值";
        }
        text(canvas, paint, report.label() + " · " + count + " · 导出于 " + LocalDate.now(), LEFT, 80, 10, FAINT, false,
                RIGHT - LEFT, false);
        row(canvas, paint, new String[]{"日期", "名称", "账单金额", "我承担", "发票"}, HEAD, FAINT, false);
        for (int i = 0; i < rows.size(); i++) {
            int y = HEAD + (i + 1) * ROW;
            String[] row = rows.get(i);
            if (row.length == 1) {
                text(canvas, paint, row[0], LEFT, y + 15, 9, FAINT, false, RIGHT - LEFT, false);
            } else {
                row(canvas, paint, row, y, INK, "合计".equals(row[0]));
            }
        }
        if (sheets > 1) {
            text(canvas, paint, "明细表 " + sheet + " / " + sheets, RIGHT, HEIGHT - 32, 9, FAINT, false, 120, true);
        }
    }

    /** One line of the table with a rule below it. */
    private static void row(Canvas canvas, TextPaint paint, String[] cells, int top, int color, boolean bold) {
        int base = top + 15;
        text(canvas, paint, cells[0], LEFT, base, 10, color, bold, NAME - LEFT - 6, false);
        text(canvas, paint, cells[1], NAME, base, 10, color, bold, AMOUNT - 90 - NAME, false);
        text(canvas, paint, cells[2], AMOUNT, base, 10, color, bold, 84, true);
        text(canvas, paint, cells[3], MINE, base, 10, color, bold, 80, true);
        text(canvas, paint, cells[4], RIGHT, base, 10, color, bold, RIGHT - MINE - 6, true);
        paint.setColor(RULE);
        paint.setStrokeWidth(0.5f);
        canvas.drawLine(LEFT, top + ROW, RIGHT, top + ROW, paint);
    }

    /** One line of text from {@code x}, or up to it when {@code end}; shortened to {@code width}. */
    private static void text(Canvas canvas, TextPaint paint, String text, float x, float y, float size, int color,
                             boolean bold, float width, boolean end) {
        paint.setTextSize(size);
        paint.setColor(color);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setTextAlign(end ? Paint.Align.RIGHT : Paint.Align.LEFT);
        canvas.drawText(TextUtils.ellipsize(text, paint, width, TextUtils.TruncateAt.END).toString(), x, y, paint);
    }
}
