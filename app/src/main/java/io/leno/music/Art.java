package io.leno.music;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;

final class Art {
    // Luxury Obsidian Midnight + Electric Coral-Rose palette
    static final int PAPER = 0xff0B0D13,     // app backdrop
        WHITE = 0xff131722,                  // elevated card surface
        CARD_HI = 0xff1A2030,                // raised dock/mini-player surface
        WASH = 0xff1B2130,                   // input / chip / placeholder surface
        LINE = 0xff273044,                   // hairline border
        INK = 0xffF4F6FB,                    // primary text
        MUTED = 0xff8B95A9,                  // secondary text
        DIM = 0xff616B80,                    // subtle text
        GREEN = 0xffFF4D6D,                  // primary accent (Electric Coral-Rose)
        ACCENT_2 = 0xffFF8552,               // secondary gradient accent (Sunset Coral)
        PALE = 0xff2D1824,                   // soft rose-tinted accent surface
        GOLD = 0xffFFB84D,                   // popularity badge accent
        DANGER = 0xffFF6B6B,
        DANGER_BG = 0xff2E161A,
        PURE_WHITE = Color.WHITE;

    static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    static GradientDrawable roundStroke(int color, int strokeColor, int strokePx, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setStroke(strokePx, strokeColor);
        d.setCornerRadius(radius);
        return d;
    }

    static GradientDrawable gradient(int startColor, int endColor, float radius) {
        GradientDrawable d = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR, new int[]{startColor, endColor});
        d.setCornerRadius(radius);
        return d;
    }

    static GradientDrawable accentPill(float radius) {
        return gradient(GREEN, ACCENT_2, radius);
    }

    static GradientDrawable playerBackdrop() {
        return new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0xff271320, 0xff111420, PAPER});
    }

    enum Mark {
        ORDER, SHUFFLE, REPEAT, REPEAT_ONE, FIRE,
        LOGO, HISTORY, SEARCH, LIST, DOWN, ADD, CHECK, CIRCLE, IMPORT, MORE, RIGHT, BACK, CLOSE,
        PAUSE, PLAY, NEXT, PREV, REFRESH, COLLAPSE, NOTE, PENDING, RETRY, PLUS, EDIT, TRASH
    }

    static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private Mark mark;
        private int color;
        private final int size;

        Icon(Context c, Mark mark, int color, int size) {
            super(c);
            this.mark = mark;
            this.color = color;
            this.size = size;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setMark(Mark next) {
            if (this.mark != next) { this.mark = next; invalidate(); }
        }

        void setColor(int next) {
            if (this.color != next) { this.color = next; invalidate(); }
        }

        void set(Mark nextMark, int nextColor) {
            if (this.mark != nextMark || this.color != nextColor) {
                this.mark = nextMark;
                this.color = nextColor;
                invalidate();
            }
        }

        @Override protected void onDraw(Canvas c) {
            paint.setColor(color);
            paint.setStrokeWidth(1.9f);
            paint.setStyle(Paint.Style.STROKE);
            float scale = getResources().getDisplayMetrics().density * size / 24f;
            c.save();
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(scale, scale);
            c.translate(-12, -12);
            switch (mark) {
                case FIRE:
                    paint.setStyle(Paint.Style.FILL);
                    path.reset();
                    path.moveTo(12, 2);
                    path.cubicTo(14.5f, 6.2f, 19, 8.8f, 19, 14);
                    path.cubicTo(19, 18.2f, 15.8f, 21.5f, 12, 21.5f);
                    path.cubicTo(8.2f, 21.5f, 5, 18.2f, 5, 14);
                    path.cubicTo(5, 11.4f, 6.4f, 9.2f, 8.1f, 7.6f);
                    path.cubicTo(7.9f, 9.6f, 8.8f, 11, 10.2f, 11.3f);
                    path.cubicTo(9.4f, 8.1f, 10.2f, 4.7f, 12, 2);
                    path.close();
                    c.drawPath(path, paint);
                    break;
                case ORDER:
                    line(c, 3, 5, 14, 5); line(c, 3, 12, 12, 12); line(c, 3, 19, 10, 19);
                    line(c, 18, 5, 18, 19); line(c, 14, 15, 18, 19, 22, 15); break;
                case SHUFFLE:
                    line(c, 3, 6, 7, 6, 16, 18, 21, 18); line(c, 18, 15, 21, 18, 18, 21);
                    line(c, 3, 18, 7, 18, 10, 14); line(c, 14, 9, 16, 6, 21, 6); line(c, 18, 3, 21, 6, 18, 9); break;
                case REPEAT:
                case REPEAT_ONE:
                    line(c, 3, 13, 3, 6, 20, 6); line(c, 17, 3, 20, 6, 17, 9);
                    line(c, 21, 11, 21, 18, 4, 18); line(c, 7, 15, 4, 18, 7, 21);
                    if (mark == Mark.REPEAT_ONE) line(c, 10, 11, 12, 9, 12, 15);
                    break;
                case CIRCLE:
                    c.drawCircle(12, 12, 9, paint); break;
                case IMPORT:
                    line(c, 10, 4, 4, 4, 4, 20, 20, 20, 20, 14);
                    line(c, 14, 4, 20, 4, 20, 10);
                    c.drawLine(20, 4, 10, 14, paint); break;
                case LOGO:
                    paint.setStrokeWidth(3.2f);
                    c.drawLine(2, 10, 2, 15, paint); c.drawLine(7, 5, 7, 19, paint); c.drawLine(12, 8, 12, 16, paint);
                    c.drawLine(17, 3, 17, 21, paint); c.drawLine(22, 9, 22, 15, paint); break;
                case HISTORY:
                    c.drawArc(3, 3, 21, 21, 215, 300, false, paint);
                    line(c, 2, 4, 2, 9, 7, 9); line(c, 12, 7, 12, 12, 16, 14); break;
                case SEARCH:
                    c.drawCircle(10.5f, 10.5f, 7.5f, paint); c.drawLine(16, 16, 21, 21, paint); break;
                case LIST:
                    c.drawLine(3, 5, 20, 5, paint); c.drawLine(3, 11, 11, 11, paint); c.drawLine(3, 17, 8, 17, paint);
                    line(c, 17, 17, 17, 10, 21, 11); c.drawOval(11, 15, 17, 20, paint); break;
                case DOWN:
                    line(c, 6, 10, 12, 16, 18, 10); c.drawLine(12, 3, 12, 15, paint);
                    line(c, 3, 16, 3, 19, 4, 20, 20, 20, 21, 19, 21, 16); break;
                case CHECK:
                    c.drawCircle(12, 12, 9, paint); line(c, 8, 12, 11, 15, 16, 9); break;
                case ADD:
                    c.drawCircle(12, 12, 9, paint);
                case PLUS:
                    float r = mark == Mark.ADD ? 4 : 7;
                    c.drawLine(12 - r, 12, 12 + r, 12, paint); c.drawLine(12, 12 - r, 12, 12 + r, paint); break;
                case MORE:
                    paint.setStyle(Paint.Style.FILL);
                    for (int x = 5; x <= 19; x += 7) c.drawCircle(x, 12, 1.6f, paint);
                    break;
                case RIGHT: line(c, 9, 5, 16, 12, 9, 19); break;
                case BACK: line(c, 15, 4, 7, 12, 15, 20); break;
                case COLLAPSE: line(c, 4, 8, 12, 16, 20, 8); break;
                case CLOSE: c.drawLine(6, 6, 18, 18, paint); c.drawLine(6, 18, 18, 6, paint); break;
                case PAUSE:
                    paint.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5, 4, 10, 20, 1.6f, 1.6f, paint);
                    c.drawRoundRect(14, 4, 19, 20, 1.6f, 1.6f, paint); break;
                case PREV: c.rotate(180, 12, 12);
                case NEXT:
                    paint.setStyle(Paint.Style.FILL_AND_STROKE);
                    line(c, 5, 5, 15, 12, 5, 19, 5, 5); c.drawLine(19, 5, 19, 19, paint); break;
                case PLAY:
                    paint.setStyle(Paint.Style.FILL_AND_STROKE); line(c, 6, 4, 19, 12, 6, 20, 6, 4); break;
                case RETRY:
                case REFRESH:
                    c.drawArc(3, 3, 21, 21, 195, 130, false, paint);
                    c.drawArc(3, 3, 21, 21, 15, 130, false, paint);
                    line(c, 20, 3, 20, 8, 15, 8); line(c, 4, 21, 4, 16, 9, 16); break;
                case PENDING:
                    c.drawArc(3, 3, 21, 21, 10, 265, false, paint); c.drawRect(10, 10, 14, 14, paint); break;
                case NOTE:
                    line(c, 9, 16, 9, 6, 20, 3, 20, 14);
                    c.drawOval(3, 15, 9, 20, paint); c.drawOval(14, 13, 20, 18, paint); break;
                case EDIT: line(c, 4, 16, 17, 3, 21, 7, 8, 20, 3, 21, 4, 16); break;
                case TRASH:
                    line(c, 5, 6, 6, 21, 18, 21, 19, 6); c.drawLine(3, 6, 21, 6, paint);
                    c.drawLine(9, 3, 15, 3, paint); c.drawLine(10, 10, 10, 17, paint); c.drawLine(14, 10, 14, 17, paint); break;
            }
            c.restore();
        }

        private void line(Canvas c, float... points) {
            path.reset();
            path.moveTo(points[0], points[1]);
            for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
            c.drawPath(path, paint);
        }
    }

    private static final LruCache<String, Bitmap> covers = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getByteCount(); }
    };
    private static final ExecutorService images = Executors.newFixedThreadPool(4);
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<String, List<ImageView>> pending = new HashMap<>();

    private static byte[] coverData(File directory, Song song) throws IOException {
        File file = new File(directory, song.key().replaceAll("[^a-zA-Z0-9_-]", "_") + ".jpg");
        if (file.isFile() && file.length() > 0) {
            try { return Files.readAllBytes(file.toPath()); }
            catch (IOException ignored) { /* Evicted by OS. */ }
        }
        String url = Providers.coverUrl(song);
        if (url == null || !url.startsWith("https://")) throw new IOException("封面暂不可用");
        byte[] data = Catalog.get(url, 2 * 1024 * 1024);
        if (directory.isDirectory() || directory.mkdirs()) {
            try {
                File temp = File.createTempFile("cover", ".tmp", directory);
                Files.write(temp.toPath(), data);
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                File[] files = directory.listFiles((dir, name) -> name.endsWith(".jpg"));
                if (files != null && files.length > 220) {
                    Arrays.sort(files, Comparator.comparingLong(File::lastModified));
                    for (int i = 0; i < files.length - 180; i++) files[i].delete();
                }
            } catch (IOException ignored) { /* Display even if cache full. */ }
        }
        return data;
    }

    static void cover(ImageView view, Song song) {
        cover(view, song, 240);
    }

    static void cover(ImageView view, Song song, int maxDim) {
        if (song == null || (song.cover.isEmpty() && song.source != Song.Source.KUGOU)) {
            view.animate().cancel();
            view.setTag(null);
            view.setImageDrawable(null);
            view.setAlpha(1f);
            return;
        }
        String cacheKey = song.key() + "@" + maxDim;
        if (cacheKey.equals(view.getTag()) && view.getDrawable() != null) return;
        view.animate().cancel();
        view.setTag(cacheKey);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap cached = covers.get(cacheKey);
        if (cached != null) {
            view.setImageBitmap(cached);
            view.setAlpha(1f);
            return;
        }
        view.setImageDrawable(null);
        view.setAlpha(1f);
        List<ImageView> waiting = pending.get(cacheKey);
        if (waiting != null) { if (!waiting.contains(view)) waiting.add(view); return; }
        List<ImageView> targets = new ArrayList<>();
        targets.add(view);
        pending.put(cacheKey, targets);
        File directory = new File(view.getContext().getCacheDir(), "art");
        images.execute(() -> {
            Bitmap decoded = null;
            try {
                byte[] data = coverData(directory, song);
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, options);
                int sample = 1;
                while (Math.max(options.outWidth, options.outHeight) / sample > maxDim * 2) sample *= 2;
                options.inSampleSize = sample;
                options.inJustDecodeBounds = false;
                decoded = BitmapFactory.decodeByteArray(data, 0, data.length, options);
                if (decoded != null) {
                    decoded.prepareToDraw();
                    covers.put(cacheKey, decoded);
                }
            } catch (Exception ignored) { /* Keep default note cover. */ }
            Bitmap ready = decoded;
            main.post(() -> {
                List<ImageView> list = pending.remove(cacheKey);
                if (ready == null || list == null) return;
                for (ImageView image : list) {
                    if (cacheKey.equals(image.getTag())) {
                        image.setAlpha(.4f);
                        image.setImageBitmap(ready);
                        image.animate().alpha(1f).setDuration(120).start();
                    }
                }
            });
        });
    }
}
