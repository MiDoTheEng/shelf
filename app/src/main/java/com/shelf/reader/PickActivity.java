package com.shelf.reader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * "What should I read?": the unread books in the Library, best rated first. Ratings come from
 * readers on Open Library and Google Books, combined, and are kept for a month so the list
 * comes back at once and without using the network (or the battery) each time.
 *
 * <p>Books are ranked by a weighted rating: a few perfect scores count for less than thousands
 * of good ones, so a much-loved book isn't beaten by one only three people have rated.
 */
public class PickActivity extends Activity {
    private static final long DAY = 24L * 60 * 60 * 1000;
    /** Ratings are kept a month; "none found" two weeks; half a result (one site answered) a day. */
    private static final long KEEP = 30 * DAY, KEEP_NONE = 14 * DAY, KEEP_HALF = DAY;
    /** Results saved before failed lookups were told apart from books with no ratings are ignored. */
    private static final int VERSION = 2;
    /** The weighted rating starts every book at an ordinary 3.8, as if 50 readers had said so. */
    private static final double PRIOR = 3.8, PRIOR_COUNT = 50;

    /** One book on the list, with what's known of its rating. */
    private static final class Pick {
        final Book book;
        double average;
        long count;
        boolean checked;
        /** Neither rating site could be reached for this book: it will be tried again. */
        boolean failed;

        Pick(Book b) {
            book = b;
        }

        double score() {
            if (count <= 0) return -1;
            return (PRIOR * PRIOR_COUNT + average * count) / (PRIOR_COUNT + count);
        }
    }

    private final List<Pick> picks = new ArrayList<>();
    private BaseAdapter adapter;
    private TextView status;
    private ExecutorService pool;
    private int done;
    /** Which round of lookups is current: answers from a cancelled round are ignored. */
    private int round;
    private boolean closed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF15151C, 0xFF09090C}));

        LinearLayout bar = Ui.bar(this);
        bar.addView(Ui.barButton(this, "‹", 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
            }
        }));
        TextView title = Ui.barTitle(this, "What to read next");
        title.setTextSize(17);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView again = Ui.barButton(this, "↻", 20, new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Look up whatever isn't known yet; a long press checks every book afresh.
                start(false);
            }
        });
        again.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                start(true);
                return true;
            }
        });
        again.setContentDescription("Check the ratings again");
        bar.addView(again);
        root.addView(bar);

        status = new TextView(this);
        status.setTextSize(12.5f);
        status.setTextColor(0x99D4AF6A);
        status.setPadding(Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 6));
        root.addView(status);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setPadding(0, 0, 0, Ui.dp(this, 24));
        list.setClipToPadding(false);
        adapter = new Rows();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                open(picks.get(position).book);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        start(false);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closed = true;
        if (pool != null) pool.shutdownNow();
    }

    /** The books waiting in the Library: not on the reading shelf and not finished. */
    private List<Book> candidates() {
        HashSet<String> finished = new HashSet<>();
        for (History.Entry e : History.load(this).values()) if (e.finished > 0) finished.add(e.key);
        List<Book> out = new ArrayList<>();
        for (Book b : Library.get(this).all()) {
            if (!b.reading && !finished.contains(History.keyOf(b))) out.add(b);
        }
        return out;
    }

    private void start(boolean fresh) {
        if (pool != null) pool.shutdownNow();
        round++;
        picks.clear();
        done = 0;
        for (Book b : candidates()) picks.add(new Pick(b));
        if (picks.isEmpty()) {
            status.setText("Your Library has no unread books waiting. Add some, or move one back from Reading.");
            adapter.notifyDataSetChanged();
            return;
        }
        // What's already known shows at once.
        final List<Pick> toCheck = new ArrayList<>();
        for (Pick p : picks) {
            if (!fresh && remembered(this, p)) {
                p.checked = true;
                done++;
            } else {
                toCheck.add(p);
            }
        }
        sortAndShow();
        if (toCheck.isEmpty()) return;
        if (!Sync.connected(this)) {
            status.setText(done > 0 ? "Offline: showing ratings found before" : "You're offline. Connect to look up ratings");
            return;
        }
        check(toCheck, true);
    }

    /**
     * Looks the books up, two at a time and gently, so the rating sites don't turn the app
     * away. Books the sites couldn't answer for get one more try a little later.
     */
    private void check(final List<Pick> toCheck, final boolean retryLater) {
        pool = Executors.newFixedThreadPool(4);
        final ExecutorService mine = pool;
        final int now = round;
        final int[] left = {toCheck.size()};
        for (final Pick p : toCheck) {
            mine.execute(new Runnable() {
                @Override public void run() {
                    if (closed) return;
                    lookUp(PickActivity.this, p);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (closed || now != round) return;
                            if (!p.checked) done++;
                            p.checked = true;
                            sortAndShow();
                            if (--left[0] == 0 && retryLater && pool == mine) retryFailed();
                        }
                    });
                }
            });
        }
        mine.shutdown();
    }

    private void retryFailed() {
        final List<Pick> again = new ArrayList<>();
        for (Pick p : picks) if (p.failed) again.add(p);
        if (again.isEmpty()) return;
        status.postDelayed(new Runnable() {
            @Override public void run() {
                if (closed || !Sync.connected(PickActivity.this)) return;
                for (Pick p : again) if (!picks.contains(p)) return;
                status.setText("Trying " + again.size() + " more\u2026");
                check(again, false);
            }
        }, 20000);
    }

    private void sortAndShow() {
        Collections.sort(picks, new Comparator<Pick>() {
            @Override public int compare(Pick a, Pick b) {
                int c = Double.compare(b.score(), a.score());
                return c != 0 ? c : a.book.title.compareToIgnoreCase(b.book.title);
            }
        });
        int rated = 0, failed = 0;
        for (Pick p : picks) {
            if (p.count > 0) rated++;
            if (p.failed) failed++;
        }
        if (done < picks.size()) {
            status.setText("Checking ratings\u2026  " + done + " of " + picks.size());
        } else if (failed > 0) {
            status.setText("All " + picks.size() + " books listed. The rating sites couldn't be reached for "
                    + failed + " of them yet; tap \u21BB to try again.");
        } else {
            status.setText(rated == 0 ? "No ratings found for these books"
                    : "All " + picks.size() + " books, best rated first, from readers on Open Library and Google Books. Tap one to start it.");
        }
        adapter.notifyDataSetChanged();
    }

    private void open(Book b) {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("open", b.id);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    // ------------------------------------------------------------ ratings

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("ratings", MODE_PRIVATE);
    }

    private static String id(Book b) {
        return b.key == null || b.key.isEmpty() ? b.id : b.key;
    }

    /** The search a book's rating was found with: a renamed book gets looked up again. */
    private static String query(Book b) {
        return clean(b.title) + "|" + (b.author == null ? "" : b.author.trim());
    }

    private static boolean remembered(Context c, Pick p) {
        try {
            String s = store(c).getString(id(p.book), null);
            if (s == null) return false;
            JSONObject o = new JSONObject(s);
            long n = o.optLong("n", 0);
            // Older saves of "no ratings" may have been failed lookups; real ratings are fine.
            if (o.optInt("v", 1) < VERSION && n <= 0) return false;
            if (!o.optString("q").equals(query(p.book))) return false;
            long keep = o.optBoolean("half", false) ? KEEP_HALF : n > 0 ? KEEP : KEEP_NONE;
            if (System.currentTimeMillis() - o.optLong("t", 0) > keep) return false;
            p.average = o.optDouble("avg", 0);
            p.count = n;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void remember(Context c, Pick p, boolean half) {
        try {
            JSONObject o = new JSONObject();
            o.put("v", VERSION);
            o.put("half", half);
            o.put("q", query(p.book));
            o.put("t", System.currentTimeMillis());
            o.put("avg", p.average);
            o.put("n", p.count);
            store(c).edit().putString(id(p.book), o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Book titles from file names: "the_great_gatsby (z-lib.org).pdf" becomes "the great gatsby". */
    static String clean(String title) {
        if (title == null) return "";
        String t = title.replaceAll("(?i)\\.(pdf|epub|mobi|azw3?)$", "");
        t = t.replaceAll("[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]", " ");
        t = t.replaceAll("[_]+", " ").replaceAll("\\s+-\\s+.*$", "");
        return t.replaceAll("\\s+", " ").trim();
    }

    /** Asks both sites about a book at the same time, and combines what they say. */
    private static void lookUp(Context c, Pick p) {
        final String title = clean(p.book.title);
        final String author = p.book.author == null ? "" : p.book.author.trim();
        if (title.isEmpty()) return;
        double sum = 0;
        long n = 0;
        int answered = 0;
        java.util.concurrent.Future<double[]> ol = SITES.submit(new java.util.concurrent.Callable<double[]>() {
            @Override public double[] call() throws Exception {
                return openLibrary(title, author);
            }
        });
        try {
            double[] gb = googleBooks(title, author);
            sum += gb[0] * gb[1];
            n += (long) gb[1];
            answered++;
        } catch (Exception ignored) {
        }
        try {
            double[] r = ol.get(60, TimeUnit.SECONDS);
            sum += r[0] * r[1];
            n += (long) r[1];
            answered++;
        } catch (Exception ignored) {
            ol.cancel(true);
        }
        if (answered == 0) {
            // Couldn't reach either site: not the same as "no ratings", so nothing is kept.
            p.failed = true;
            return;
        }
        p.failed = false;
        p.count = n;
        p.average = n > 0 ? sum / n : 0;
        remember(c, p, answered < 2);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static okhttp3.OkHttpClient http;

    private static synchronized okhttp3.OkHttpClient http() {
        if (http == null) {
            http = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build();
        }
        return http;
    }

    /**
     * Fetches a page politely: a short pause before each request, and when a site says "too
     * many requests" (or is briefly unwell) it waits, longer each time, and asks again.
     */
    /** Requests run alongside each other, a few per site at most. */
    private static final ExecutorService SITES = Executors.newCachedThreadPool();
    private static final java.util.concurrent.Semaphore OPEN_LIBRARY = new java.util.concurrent.Semaphore(3);
    private static final java.util.concurrent.Semaphore GOOGLE = new java.util.concurrent.Semaphore(4);
    /** When a site has asked the app to slow down, every request waits until this time. */
    private static volatile long calmUntil;

    private static String get(String url) throws Exception {
        java.util.concurrent.Semaphore gate = url.contains("openlibrary.org") ? OPEN_LIBRARY : GOOGLE;
        okhttp3.Request req = new okhttp3.Request.Builder().url(url)
                .header("User-Agent", "Shelf reader (Android)").build();
        long wait = 2000;
        for (int attempt = 0; ; attempt++) {
            long pause = calmUntil - System.currentTimeMillis();
            if (pause > 0) Thread.sleep(pause);
            gate.acquire();
            int code;
            String after;
            try (okhttp3.Response r = http().newCall(req).execute()) {
                code = r.code();
                if (r.isSuccessful() && r.body() != null) return r.body().string();
                after = r.header("Retry-After");
            } finally {
                gate.release();
            }
            boolean busy = code == 429 || code >= 500;
            if (!busy || attempt >= 3) throw new java.io.IOException("HTTP " + code);
            // Told to slow down: everyone waits a little, longer each time.
            long asked = 0;
            try {
                if (after != null) asked = Long.parseLong(after.trim()) * 1000;
            } catch (NumberFormatException ignored) {
            }
            long hold = Math.min(30000, Math.max(wait, asked));
            calmUntil = Math.max(calmUntil, System.currentTimeMillis() + hold);
            Thread.sleep(hold);
            wait *= 2;
        }
    }

    // ------------------------------------------------------------ ahead of time

    private static boolean warmed;

    /**
     * Rates a few unrated Library books quietly in the background, so the list is ready when
     * it's opened. Once per app start, a dozen books at most, and only when online.
     */
    static void warmUp(final Context context) {
        if (warmed || !Sync.connected(context)) return;
        warmed = true;
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                HashSet<String> finished = new HashSet<>();
                for (History.Entry e : History.load(app).values()) if (e.finished > 0) finished.add(e.key);
                int left = 12;
                for (Book b : Library.get(app).all()) {
                    if (left <= 0) break;
                    if (b.reading || finished.contains(History.keyOf(b))) continue;
                    Pick p = new Pick(b);
                    if (remembered(app, p)) continue;
                    lookUp(app, p);
                    left--;
                }
            }
        }, "ratings").start();
    }

    /** The edition with the most ratings among the best matches: {average, count}. */
    private static double[] openLibrary(String title, String author) throws Exception {
        String url = "https://openlibrary.org/search.json?limit=5&fields=title,ratings_average,ratings_count&title="
                + enc(title) + (author.isEmpty() ? "" : "&author=" + enc(author));
        JSONArray docs = new JSONObject(get(url)).optJSONArray("docs");
        double[] best = {0, 0};
        if (docs == null) return best;
        for (int i = 0; i < docs.length(); i++) {
            JSONObject d = docs.getJSONObject(i);
            long n = d.optLong("ratings_count", 0);
            if (n > best[1] && looksLike(d.optString("title"), title)) {
                best[0] = d.optDouble("ratings_average", 0);
                best[1] = n;
            }
        }
        return best;
    }

    private static double[] googleBooks(String title, String author) throws Exception {
        String q = "intitle:" + title + (author.isEmpty() ? "" : " inauthor:" + author);
        String url = "https://www.googleapis.com/books/v1/volumes?maxResults=8&printType=books&q=" + enc(q);
        JSONArray items = new JSONObject(get(url)).optJSONArray("items");
        double[] best = {0, 0};
        if (items == null) return best;
        for (int i = 0; i < items.length(); i++) {
            JSONObject info = items.getJSONObject(i).optJSONObject("volumeInfo");
            if (info == null) continue;
            long n = info.optLong("ratingsCount", 0);
            if (n > best[1] && looksLike(info.optString("title"), title)) {
                best[0] = info.optDouble("averageRating", 0);
                best[1] = n;
            }
        }
        return best;
    }

    /**
     * True when a found title is plausibly the same book: nearly all the words of the shorter
     * title are in the longer one, so subtitles don't matter but a different book doesn't pass.
     */
    private static boolean looksLike(String found, String wanted) {
        String[] a = words(found), b = words(wanted);
        if (a.length == 0 || b.length == 0) return false;
        String[] shorter = a.length <= b.length ? a : b, longer = a.length <= b.length ? b : a;
        int same = 0;
        for (String w : shorter) {
            for (String x : longer) {
                if (x.equals(w)) {
                    same++;
                    break;
                }
            }
        }
        return same >= Math.max(1, (int) Math.ceil(shorter.length * 0.75));
    }

    private static String[] words(String s) {
        String t = s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ").trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }

    // ------------------------------------------------------------ list

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return picks.size(); }
        @Override public Object getItem(int position) { return picks.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Context c = PickActivity.this;
            Pick p = picks.get(position);
            int side = Math.max(Ui.dp(c, 14), (parent.getWidth() - Ui.dp(c, 720)) / 2);

            FrameLayout outer = new FrameLayout(c);
            outer.setPadding(side, Ui.dp(c, 5), side, Ui.dp(c, 5));
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 12));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(position == 0 && p.count > 0 ? 0x24D4AF6A : 0x12FFFFFF);
            bg.setCornerRadius(Ui.dp(c, 14));
            if (position == 0 && p.count > 0) bg.setStroke(Math.max(1, Ui.dp(c, 1)), 0x66D4AF6A);
            card.setBackground(bg);

            // Its place on the list.
            TextView rank = new TextView(c);
            rank.setText(p.count > 0 ? String.valueOf(position + 1) : "–");
            rank.setTextSize(20);
            rank.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            rank.setTextColor(p.count > 0 ? BookView.GOLD : 0x55FFFFFF);
            rank.setGravity(Gravity.CENTER);
            card.addView(rank, new LinearLayout.LayoutParams(Ui.dp(c, 34), ViewGroup.LayoutParams.WRAP_CONTENT));

            final ImageView cover = new ImageView(c);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable coverBg = new GradientDrawable();
            coverBg.setColor(0x22FFFFFF);
            coverBg.setCornerRadius(Ui.dp(c, 3));
            cover.setBackground(coverBg);
            Bitmap known = CoverCache.cached(p.book);
            if (known != null) {
                cover.setImageBitmap(known);
            } else {
                CoverCache.load(p.book, new CoverCache.Callback() {
                    @Override public void onCover(Bitmap bitmap) {
                        if (bitmap != null) cover.setImageBitmap(bitmap);
                    }
                });
            }
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dp(c, 46), Ui.dp(c, 68));
            clp.leftMargin = Ui.dp(c, 4);
            clp.rightMargin = Ui.dp(c, 14);
            card.addView(cover, clp);

            LinearLayout text = new LinearLayout(c);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(c);
            name.setText(p.book.title);
            name.setTextSize(15.5f);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            name.setTextColor(0xFFEFE8D8);
            text.addView(name);
            if (p.book.author != null && !p.book.author.isEmpty()) {
                TextView by = new TextView(c);
                by.setText(p.book.author);
                by.setTextSize(12);
                by.setTextColor(0x99E8E2D4);
                text.addView(by);
            }
            TextView stars = new TextView(c);
            stars.setTextSize(13);
            stars.setPadding(0, Ui.dp(c, 6), 0, 0);
            if (!p.checked) {
                stars.setText("Checking…");
                stars.setTextColor(0x66FFFFFF);
            } else if (p.failed) {
                stars.setText("Couldn't check yet \u2014 tap \u21BB");
                stars.setTextColor(0x88D4AF6A);
            } else if (p.count <= 0) {
                stars.setText("No ratings found");
                stars.setTextColor(0x66FFFFFF);
            } else {
                stars.setText(starLine(p.average) + "   " + String.format(Locale.US, "%.2f", p.average)
                        + "   ·   " + String.format(Locale.US, "%,d", p.count)
                        + (p.count == 1 ? " rating" : " ratings"));
                stars.setTextColor(BookView.GOLD);
            }
            text.addView(stars);
            card.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            outer.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return outer;
        }
    }

    /** Five stars, as many filled as the rating rounds to. */
    private static String starLine(double avg) {
        int full = (int) Math.round(avg);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 5; i++) s.append(i < full ? '\u2605' : '\u2606');
        return s.toString();
    }
}
