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
    private static final long KEEP = 30L * 24 * 60 * 60 * 1000;
    /** The weighted rating starts every book at an ordinary 3.8, as if 50 readers had said so. */
    private static final double PRIOR = 3.8, PRIOR_COUNT = 50;

    /** One book on the list, with what's known of its rating. */
    private static final class Pick {
        final Book book;
        double average;
        long count;
        boolean checked;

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
                start(true);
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
            if (!fresh && remembered(p)) {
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
        pool = Executors.newFixedThreadPool(3);
        for (final Pick p : toCheck) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    lookUp(p);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (closed) return;
                            p.checked = true;
                            done++;
                            sortAndShow();
                        }
                    });
                }
            });
        }
        pool.shutdown();
    }

    private void sortAndShow() {
        Collections.sort(picks, new Comparator<Pick>() {
            @Override public int compare(Pick a, Pick b) {
                int c = Double.compare(b.score(), a.score());
                return c != 0 ? c : a.book.title.compareToIgnoreCase(b.book.title);
            }
        });
        int rated = 0;
        for (Pick p : picks) if (p.count > 0) rated++;
        if (done < picks.size()) {
            status.setText("Checking ratings…  " + done + " of " + picks.size());
        } else {
            status.setText(rated == 0 ? "No ratings found for these books"
                    : "Best rated first, from readers on Open Library and Google Books. Tap a book to start it.");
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

    private SharedPreferences store() {
        return getSharedPreferences("ratings", MODE_PRIVATE);
    }

    private static String id(Book b) {
        return b.key == null || b.key.isEmpty() ? b.id : b.key;
    }

    /** The search a book's rating was found with: a renamed book gets looked up again. */
    private static String query(Book b) {
        return clean(b.title) + "|" + (b.author == null ? "" : b.author.trim());
    }

    private boolean remembered(Pick p) {
        try {
            String s = store().getString(id(p.book), null);
            if (s == null) return false;
            JSONObject o = new JSONObject(s);
            if (!o.optString("q").equals(query(p.book))) return false;
            if (System.currentTimeMillis() - o.optLong("t", 0) > KEEP) return false;
            p.average = o.optDouble("avg", 0);
            p.count = o.optLong("n", 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void remember(Pick p) {
        try {
            JSONObject o = new JSONObject();
            o.put("q", query(p.book));
            o.put("t", System.currentTimeMillis());
            o.put("avg", p.average);
            o.put("n", p.count);
            store().edit().putString(id(p.book), o.toString()).apply();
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

    private void lookUp(Pick p) {
        String title = clean(p.book.title);
        String author = p.book.author == null ? "" : p.book.author.trim();
        if (title.isEmpty()) return;
        double sum = 0;
        long n = 0;
        try {
            double[] ol = openLibrary(title, author);
            sum += ol[0] * ol[1];
            n += (long) ol[1];
        } catch (Exception ignored) {
        }
        try {
            double[] gb = googleBooks(title, author);
            sum += gb[0] * gb[1];
            n += (long) gb[1];
        } catch (Exception ignored) {
        }
        p.count = n;
        p.average = n > 0 ? sum / n : 0;
        remember(p);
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

    private static String get(String url) throws Exception {
        okhttp3.Request req = new okhttp3.Request.Builder().url(url)
                .header("User-Agent", "Shelf reader (Android)").build();
        try (okhttp3.Response r = http().newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new java.io.IOException("HTTP " + r.code());
            return r.body().string();
        }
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
