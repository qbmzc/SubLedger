package com.subledger.mobile;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Attachment files and subscription icon pictures in app-private storage ({@code files/attachments}). Picked documents are first
 * written to {@code cache/incoming} on a background thread and moved in on the UI thread right
 * before the ledger is saved, so {@link #prune} never deletes a file that is still being added.
 */
final class AttachmentStore {
    private static final int MAX_EDGE = 2400;
    static final int ICON_EDGE = 256;
    private static final int ICON_SOURCE_EDGE = 2048;
    private static final int SCAN_EDGE = 1600;
    private static final LruCache<String, Bitmap> THUMBNAILS = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private AttachmentStore() {
    }

    static File folder(Context context) {
        File folder = new File(context.getFilesDir(), "attachments");
        folder.mkdirs();
        return folder;
    }

    static File file(Context context, Attachment attachment) {
        return new File(folder(context), attachment.fileName());
    }

    private static File incoming(Context context) {
        File folder = new File(context.getCacheDir(), "incoming");
        folder.mkdirs();
        return folder;
    }

    /**
     * Copies a picked image or PDF into the incoming folder. Images are re-encoded as JPEG with the
     * longest edge at most {@value #MAX_EDGE} px, transparent parts on white. Blocking; call off the main thread.
     */
    static Attachment copyIn(Context context, Uri uri, String ownerId) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String name = displayName(resolver, uri);
        String type = resolver.getType(uri);
        boolean pdf = Attachment.PDF.equals(type) || name.toLowerCase(Locale.ROOT).endsWith(".pdf");
        String id = UUID.randomUUID().toString();
        File target = new File(incoming(context), id + (pdf ? ".pdf" : ".jpg"));
        try {
            if (pdf) {
                copyPdf(resolver, uri, target);
            } else {
                copyImage(resolver, uri, target);
            }
            return new Attachment(id, ownerId, pdf ? Attachment.PDF : Attachment.JPEG, name,
                    LocalDate.now(), target.length());
        } catch (IOException | RuntimeException ex) {
            target.delete();
            throw ex instanceof IOException ? (IOException) ex : new IOException(ex);
        }
    }

    private static void copyPdf(ContentResolver resolver, Uri uri, File target) throws IOException {
        try (InputStream in = resolver.openInputStream(uri); OutputStream out = new FileOutputStream(target)) {
            if (in == null) {
                throw new IOException("无法打开文件");
            }
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int count;
            boolean first = true;
            while ((count = in.read(buffer)) != -1) {
                if (first && (count < 4 || buffer[0] != '%' || buffer[1] != 'P' || buffer[2] != 'D' || buffer[3] != 'F')) {
                    throw new IOException("不是有效的 PDF");
                }
                first = false;
                total += count;
                if (total > Attachment.MAX_BYTES) {
                    throw new IOException("文件超过 25 MB");
                }
                out.write(buffer, 0, count);
            }
        }
    }

    private static void copyImage(ContentResolver resolver, Uri uri, File target) throws IOException {
        // JPEG keeps no alpha: transparent parts would turn black, so they go on white paper.
        Bitmap bitmap = flatten(load(resolver, uri, MAX_EDGE), 0xFFFFFFFF);
        try (OutputStream out = new FileOutputStream(target)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
                throw new IOException("无法保存图片");
            }
        } finally {
            bitmap.recycle();
        }
        if (target.length() > Attachment.MAX_BYTES) {
            throw new IOException("文件超过 25 MB");
        }
    }

    /** Decodes a picked image upright (EXIF rotation applied), with the longest edge at most {@code maxEdge} px. */
    private static Bitmap load(ContentResolver resolver, Uri uri, int maxEdge) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("不是图片");
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(Math.max(bounds.outWidth, bounds.outHeight), maxEdge);
        Bitmap bitmap;
        try (InputStream in = resolver.openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(in, null, options);
        }
        if (bitmap == null) {
            throw new IOException("无法读取图片");
        }
        int rotation = 0;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in != null) {
                int orientation = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
                rotation = orientation == ExifInterface.ORIENTATION_ROTATE_90 ? 90
                        : orientation == ExifInterface.ORIENTATION_ROTATE_180 ? 180
                        : orientation == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
            }
        } catch (IOException ignored) {
            // Images without EXIF data are stored as decoded.
        }
        float scale = Math.min(1f, maxEdge / (float) Math.max(bitmap.getWidth(), bitmap.getHeight()));
        if (scale < 1f || rotation != 0) {
            Matrix matrix = new Matrix();
            matrix.postScale(scale, scale);
            matrix.postRotate(rotation);
            Bitmap scaled = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (scaled != bitmap) {
                bitmap.recycle();
                bitmap = scaled;
            }
        }
        return bitmap;
    }

    /**
     * Returns {@code bitmap} drawn over an opaque {@code background} (ARGB) when it may have
     * transparent pixels, recycling the original; otherwise {@code bitmap} itself.
     */
    private static Bitmap flatten(Bitmap bitmap, int background) {
        if (!bitmap.hasAlpha()) {
            return bitmap;
        }
        Bitmap flat = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(flat);
        canvas.drawColor(background);
        canvas.drawBitmap(bitmap, 0, 0, null);
        bitmap.recycle();
        return flat;
    }

    /**
     * A picked image as a JPEG for recognition ({@link Recognizer}): upright, longest edge at most
     * {@value #SCAN_EDGE} px (enough to read a receipt, small enough to send), transparent parts on
     * white. Blocking; call off the main thread.
     */
    static byte[] scanImage(Context context, Uri uri) throws IOException {
        Bitmap bitmap = flatten(load(context.getContentResolver(), uri, SCAN_EDGE), 0xFFFFFFFF);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
                throw new IOException("无法读取图片");
            }
            return out.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    /** A picked picture to crop into an icon, with hints for the background behind it. */
    static final class IconSource {
        final Bitmap bitmap;
        /** True when part of the picture is see-through, as in most logo PNGs. */
        final boolean transparent;
        /** Average colour (RGB) of the outermost pixels, to fill around an opaque picture seamlessly. */
        final int edge;
        /**
         * Background (RGB) to start with: the edge colour behind an opaque picture; behind a
         * transparent one, white for dark content and black for light content.
         */
        final int background;

        IconSource(Bitmap bitmap, boolean transparent, int edge, int background) {
            this.bitmap = bitmap;
            this.transparent = transparent;
            this.edge = edge;
            this.background = background;
        }
    }

    /**
     * Decodes a picked image for {@link #saveIcon}, with the longest edge at most
     * {@value #ICON_SOURCE_EDGE} px so a small logo in a screenshot keeps enough detail.
     * Blocking; call off the main thread.
     */
    static IconSource iconSource(Context context, Uri uri) throws IOException {
        Bitmap bitmap = load(context.getContentResolver(), uri, ICON_SOURCE_EDGE);
        int side = 48;
        Bitmap sample = Bitmap.createScaledBitmap(bitmap, side, side, true);
        int[] pixels = new int[side * side];
        sample.getPixels(pixels, 0, side, 0, 0, side, side);
        if (sample != bitmap) {
            sample.recycle();
        }
        int clear = 0;
        double[] content = new double[4];
        double[] border = new double[4];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int pixel = pixels[y * side + x];
                if ((pixel >>> 24) < 0xF0) {
                    clear++;
                }
                add(content, pixel);
                if (x == 0 || y == 0 || x == side - 1 || y == side - 1) {
                    add(border, pixel);
                }
            }
        }
        // A few soft edge pixels do not make a picture transparent.
        boolean transparent = clear > pixels.length / 100;
        int edge = average(border, 0xFFFFFF);
        int background = edge;
        if (transparent) {
            boolean darkContent = new Icons.Badge("", average(content, 0)).textColor() == 0xFFFFFF;
            background = darkContent ? 0xFFFFFF : 0x000000;
        }
        return new IconSource(bitmap, transparent, edge, background);
    }

    /** Adds an ARGB pixel to an alpha-weighted RGB sum {r, g, b, weight}. */
    private static void add(double[] sum, int pixel) {
        double weight = (pixel >>> 24) / 255.0;
        sum[0] += weight * ((pixel >> 16) & 0xFF);
        sum[1] += weight * ((pixel >> 8) & 0xFF);
        sum[2] += weight * (pixel & 0xFF);
        sum[3] += weight;
    }

    private static int average(double[] sum, int fallback) {
        if (sum[3] < 0.5) {
            return fallback;
        }
        return (int) Math.round(sum[0] / sum[3]) << 16 | (int) Math.round(sum[1] / sum[3]) << 8
                | (int) Math.round(sum[2] / sum[3]);
    }

    /**
     * Writes the square {@code region} of {@code source} (in source pixels; it may reach past the
     * picture, where {@code background} shows, as it does through transparent pixels) as a
     * {@value #ICON_EDGE} px JPEG in the incoming folder. Returns the icon id. Blocking; call off
     * the main thread.
     */
    static String saveIcon(Context context, Bitmap source, RectF region, int background) throws IOException {
        String id = UUID.randomUUID().toString();
        File target = incomingIcon(context, id);
        Bitmap icon = Bitmap.createBitmap(ICON_EDGE, ICON_EDGE, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(icon);
            canvas.drawColor(0xFF000000 | background);
            float scale = ICON_EDGE / region.width();
            RectF inside = new RectF(region);
            Rect visible = new Rect();
            if (inside.intersect(0, 0, source.getWidth(), source.getHeight())) {
                inside.roundOut(visible);
            }
            if (visible.intersect(0, 0, source.getWidth(), source.getHeight())) {
                Bitmap part = Bitmap.createBitmap(source, visible.left, visible.top, visible.width(), visible.height());
                // One bilinear step from far above the target size aliases; halve big parts first.
                float shrink = scale;
                while (shrink < 0.5f && part.getWidth() > 1 && part.getHeight() > 1) {
                    Bitmap half = Bitmap.createScaledBitmap(part, part.getWidth() / 2, part.getHeight() / 2, true);
                    if (part != source) {
                        part.recycle();
                    }
                    part = half;
                    shrink *= 2;
                }
                RectF dest = new RectF((visible.left - region.left) * scale, (visible.top - region.top) * scale,
                        (visible.right - region.left) * scale, (visible.bottom - region.top) * scale);
                canvas.drawBitmap(part, null, dest, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
                if (part != source) {
                    part.recycle();
                }
            }
            try (OutputStream out = new FileOutputStream(target)) {
                if (!icon.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                    throw new IOException("无法保存图片");
                }
            }
            return id;
        } catch (IOException | RuntimeException ex) {
            target.delete();
            throw ex instanceof IOException ? (IOException) ex : new IOException(ex);
        } finally {
            icon.recycle();
        }
    }

    private static File incomingIcon(Context context, String id) {
        return new File(incoming(context), id + ".jpg");
    }

    /** Moves a picked icon into storage; call right before saving the subscription that uses it. */
    static boolean moveIcon(Context context, String id) {
        File target = new File(folder(context), id + ".jpg");
        return target.isFile() || incomingIcon(context, id).renameTo(target);
    }

    /** Deletes a picked icon that was not saved. */
    static void discardIcon(Context context, String id) {
        incomingIcon(context, id).delete();
    }

    /**
     * The icon picture for a subscription: a stored one, or a just-picked one still in the
     * incoming folder. Null when there is none or it cannot be read.
     */
    static Bitmap icon(Context context, String id) {
        if (id == null) {
            return null;
        }
        String name = id + ".jpg";
        Bitmap cached = THUMBNAILS.get(name);
        if (cached != null) {
            return cached;
        }
        File file = new File(folder(context), name);
        if (!file.isFile()) {
            file = incomingIcon(context, id);
        }
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath());
        if (bitmap != null) {
            THUMBNAILS.put(name, bitmap);
        }
        return bitmap;
    }

    /** Moves freshly copied files from the incoming folder into attachment storage. */
    static boolean moveIn(Context context, List<Attachment> attachments) {
        boolean all = true;
        for (Attachment attachment : attachments) {
            File source = new File(incoming(context), attachment.fileName());
            all &= source.renameTo(file(context, attachment));
        }
        return all;
    }

    /** Moves files extracted from a backup into attachment storage, replacing same-named files. */
    static void moveFrom(Context context, File staging) {
        File[] files = staging.listFiles();
        for (int i = 0; files != null && i < files.length; i++) {
            File target = new File(folder(context), files[i].getName());
            target.delete();
            THUMBNAILS.remove(files[i].getName());
            files[i].renameTo(target);
        }
    }

    static void deleteTree(File folder) {
        File[] files = folder.listFiles();
        for (int i = 0; files != null && i < files.length; i++) {
            if (files[i].isDirectory()) {
                deleteTree(files[i]);
            } else {
                files[i].delete();
            }
        }
        folder.delete();
    }

    /** Deletes stored files that no attachment or icon in {@code ledger} refers to. */
    static void prune(Context context, Ledger ledger) {
        Set<String> keep = ledger.fileNames();
        File[] files = folder(context).listFiles();
        for (int i = 0; files != null && i < files.length; i++) {
            if (files[i].isFile() && !keep.contains(files[i].getName())) {
                files[i].delete();
                THUMBNAILS.remove(files[i].getName());
            }
        }
    }

    /** Square-ish preview for an image attachment, or null when it cannot be read. */
    static Bitmap thumbnail(Context context, Attachment attachment, int size) {
        Bitmap cached = THUMBNAILS.get(attachment.fileName());
        if (cached != null) {
            return cached;
        }
        Bitmap bitmap = decode(file(context, attachment), size);
        if (bitmap != null) {
            THUMBNAILS.put(attachment.fileName(), bitmap);
        }
        return bitmap;
    }

    /** Decodes an image so its shorter edge is at least {@code minEdge} px when possible. */
    static Bitmap decode(File file, int minEdge) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(Math.min(bounds.outWidth, bounds.outHeight), minEdge);
        return BitmapFactory.decodeFile(file.getPath(), options);
    }

    /** Largest power of two that keeps {@code edge / sample >= target}. */
    private static int sampleSize(int edge, int target) {
        int sample = 1;
        while (edge / (sample * 2) >= target) {
            sample *= 2;
        }
        return sample;
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getString(0);
            }
        } catch (RuntimeException ignored) {
            // Some providers do not support queries; fall back to a generic name.
        }
        return "附件";
    }
}
