package com.shelf.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.shelf.reader.core.BookContent;
import com.shelf.reader.core.EpubBook;
import com.shelf.reader.core.MobiBook;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * How many pages a book has, for the badge on its cover. A PDF knows its pages. An EPUB or
 * Kindle book has none of its own, so it is estimated from its text the way a printed copy
 * would run, about 1,700 characters to a page. Each book is counted once, one at a time in
 * the background, and the number is kept with the book.
 */
final class PageCount {
    private static final int CHARS_PER_PAGE = 1700;
    private static final ExecutorService ONE = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final HashSet<String> asked = new HashSet<>();

    private PageCount() {}

    /** Counts the book's pages if they aren't known yet, then calls {@code done} on the main thread. */
    static void need(final Context context, final Book b, final Runnable done) {
        if (b.pages > 0 || b.onlineOnly() || b.file == null) return;
        synchronized (asked) {
            if (!asked.add(b.id)) return;
        }
        final Context app = context.getApplicationContext();
        ONE.execute(new Runnable() {
            @Override public void run() {
                File f = new File(b.file);
                if (!f.exists()) return;
                int pages;
                boolean approx = false;
                if (b.format.equals("pdf")) {
                    pages = Library.pdfPageCount(f);
                } else {
                    long chars = textLength(b, f);
                    pages = chars <= 0 ? 0 : (int) Math.max(1, Math.round(chars / (double) CHARS_PER_PAGE));
                    approx = true;
                }
                if (pages <= 0) return;
                final int n = pages;
                final boolean est = approx;
                MAIN.post(new Runnable() {
                    @Override public void run() {
                        Library lib = Library.get(app);
                        Book kept = lib.find(b.id);
                        if (kept == null) return;
                        kept.pages = n;
                        kept.pagesApprox = est;
                        b.pages = n;
                        b.pagesApprox = est;
                        lib.save();
                        if (done != null) done.run();
                    }
                });
            }
        });
    }

    /** The number of characters of readable text in an EPUB or Kindle book. */
    private static long textLength(Book b, File f) {
        BookContent c = null;
        try {
            c = b.format.equals("epub") ? new EpubBook(f) : new MobiBook(f);
            long total = 0;
            for (int i = 0; i < c.chapterCount(); i++) {
                BookContent.Res res = c.open(c.chapterPath(i));
                if (res == null) continue;
                String html = read(res.in, res.charset);
                total += visible(html);
            }
            return total;
        } catch (Exception | OutOfMemoryError e) {
            return 0;
        } finally {
            try {
                if (c != null) c.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String read(InputStream in, String charset) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            Charset cs;
            try {
                cs = charset == null || charset.isEmpty() ? Charset.forName("UTF-8") : Charset.forName(charset);
            } catch (Exception e) {
                cs = Charset.forName("UTF-8");
            }
            return new String(out.toByteArray(), cs);
        } finally {
            in.close();
        }
    }

    /** Characters a reader would see: no markup, scripts or styles, spaces collapsed. */
    static long visible(String html) {
        String t = html.replaceAll("(?is)<(script|style|head)[^>]*>.*?</\\1>", " ");
        t = t.replaceAll("(?s)<[^>]*>", " ");
        t = t.replaceAll("&[#a-zA-Z0-9]+;", "x");
        t = t.replaceAll("\\s+", " ").trim();
        return t.length();
    }
}
