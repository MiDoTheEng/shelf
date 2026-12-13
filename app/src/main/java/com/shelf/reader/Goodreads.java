package com.shelf.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * "Update Goodreads": Goodreads no longer lets apps write to people's accounts, so Shelf does
 * the rest of the work and leaves one tap. It finds the book on Goodreads (the first time,
 * you pick the right one of three), works out your page in that edition, copies it, and opens
 * the book on Goodreads, where you tap Update progress and paste.
 */
final class Goodreads {
    private Goodreads() {}

    /** One book found on Goodreads. */
    private static final class Match {
        String id, title, author, image;
        int pages;
    }

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("goodreads", Context.MODE_PRIVATE);
    }

    private static String keyOf(Book b) {
        return b.key == null || b.key.isEmpty() ? b.id : b.key;
    }

    /** True once this book has been matched to a Goodreads book. */
    static boolean matched(Context c, Book b) {
        return store(c).contains(keyOf(b));
    }

    /**
     * Sends the reading progress to Goodreads. {@code fraction} is how far through the book you
     * are (0–1); {@code page} and {@code total} are this copy's own page numbers when it has
     * them (a PDF), else 0.
     */
    static void update(final Activity a, final Book b, final float fraction, final int page, final int total) {
        String saved = store(a).getString(keyOf(b), null);
        if (saved == null) {
            find(a, b, PickActivity.clean(b.title) + (b.author == null || b.author.isEmpty() ? "" : " " + b.author),
                    fraction, page, total);
            return;
        }
        try {
            JSONObject o = new JSONObject(saved);
            open(a, o.optString("id"), o.optInt("pages", 0), fraction, page, total);
        } catch (Exception e) {
            store(a).edit().remove(keyOf(b)).apply();
            update(a, b, fraction, page, total);
        }
    }

    /** Forgets which Goodreads book this is, and asks again. */
    static void rematch(Activity a, Book b, float fraction, int page, int total) {
        store(a).edit().remove(keyOf(b)).apply();
        update(a, b, fraction, page, total);
    }

    // ------------------------------------------------------------ finding the book

    private static void find(final Activity a, final Book b, final String q, final float fraction,
                             final int page, final int total) {
        if (!Sync.connected(a)) {
            Ui.toast(a, "You're offline");
            return;
        }
        Ui.toast(a, "Finding it on Goodreads…");
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Match> found = new ArrayList<>();
                final List<Bitmap> covers = new ArrayList<>();
                try {
                    JSONArray arr = new JSONArray(get("https://www.goodreads.com/book/auto_complete?format=json&q="
                            + URLEncoder.encode(q, "UTF-8")));
                    for (int i = 0; i < arr.length() && found.size() < 3; i++) {
                        JSONObject o = arr.getJSONObject(i);
                        Match m = new Match();
                        m.id = o.optString("bookId", "");
                        if (m.id.isEmpty()) continue;
                        m.title = o.optString("title", o.optString("bookTitleBare", ""));
                        JSONObject au = o.optJSONObject("author");
                        m.author = au == null ? "" : au.optString("name", "");
                        m.pages = o.optInt("numPages", 0);
                        // A sharper copy of the small cover Goodreads sends.
                        m.image = o.optString("imageUrl", "").replaceAll("\\._S[XY]\\d+_", "._SY180_");
                        found.add(m);
                    }
                } catch (Exception ignored) {
                }
                for (Match m : found) covers.add(picture(m.image));
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        choose(a, b, q, found, covers, fraction, page, total);
                    }
                });
            }
        }).start();
    }

    /** The top three matches: tap the right one. Or search with other words, or on Goodreads itself. */
    private static void choose(final Activity a, final Book b, final String q, final List<Match> found,
                               List<Bitmap> covers, final float fraction, final int page, final int total) {
        final AlertDialog[] dialog = new AlertDialog[1];
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), 0);
        if (found.isEmpty()) {
            TextView none = new TextView(a);
            none.setText("Nothing found for “" + q + "”. Try other words, or search on Goodreads.");
            none.setTextSize(14);
            none.setPadding(Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8));
            list.addView(none);
        }
        for (int i = 0; i < found.size(); i++) {
            final Match m = found.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(a, 6), Ui.dp(a, 8), Ui.dp(a, 6), Ui.dp(a, 8));
            row.setClickable(true);
            ImageView cover = new ImageView(a);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (covers.get(i) != null) cover.setImageBitmap(covers.get(i));
            else cover.setBackgroundColor(0x22888888);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 66));
            clp.rightMargin = Ui.dp(a, 12);
            row.addView(cover, clp);
            LinearLayout text = new LinearLayout(a);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(a);
            name.setText(m.title);
            name.setTextSize(15);
            name.setMaxLines(2);
            name.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            text.addView(name);
            TextView more = new TextView(a);
            more.setText(m.author + (m.pages > 0 ? "   ·   " + m.pages + " pages" : ""));
            more.setTextSize(12.5f);
            more.setAlpha(0.7f);
            text.addView(more);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("id", m.id);
                        o.put("pages", m.pages);
                        o.put("title", m.title);
                        store(a).edit().putString(keyOf(b), o.toString()).apply();
                    } catch (Exception ignored) {
                    }
                    if (dialog[0] != null) dialog[0].dismiss();
                    open(a, m.id, m.pages, fraction, page, total);
                }
            });
            list.addView(row);
        }
        dialog[0] = new AlertDialog.Builder(a)
                .setTitle(found.isEmpty() ? "Goodreads" : "Which one is it?")
                .setView(list)
                .setNegativeButton("Other words", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        askWords(a, b, q, fraction, page, total);
                    }
                })
                .setNeutralButton("Search on Goodreads", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        copyProgress(a, 0, fraction, page, total);
                        view(a, "https://www.goodreads.com/search?q=" + enc(q));
                    }
                })
                .show();
    }

    private static void askWords(final Activity a, final Book b, String start, final float fraction,
                                 final int page, final int total) {
        final EditText field = new EditText(a);
        field.setSingleLine(true);
        field.setText(start);
        field.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(a);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
        box.addView(field);
        new AlertDialog.Builder(a)
                .setTitle("Find on Goodreads")
                .setMessage("Book name, and the author if you know it")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Search", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String q = field.getText().toString().trim();
                        if (!q.isEmpty()) find(a, b, q, fraction, page, total);
                    }
                })
                .show();
    }

    // ------------------------------------------------------------ the update itself

    /** Copies the page for that Goodreads edition and opens the book there. */
    private static void open(Activity a, String id, int grPages, float fraction, int page, int total) {
        copyProgress(a, grPages, fraction, page, total);
        view(a, "https://www.goodreads.com/book/show/" + id);
    }

    /**
     * Copies what to type on Goodreads: the page in its edition when its length is known (this
     * copy's page numbers rarely match the printed book's), this copy's own page otherwise, or
     * else a percentage.
     */
    private static void copyProgress(Activity a, int grPages, float fraction, int page, int total) {
        float f = Math.max(0f, Math.min(1f, fraction));
        String copy, say;
        if (grPages > 0) {
            int p = Math.max(1, Math.min(grPages, Math.round(f * grPages)));
            copy = String.valueOf(p);
            say = "Page " + p + " of " + grPages + " copied";
        } else if (page > 0 && total > 0) {
            copy = String.valueOf(page);
            say = "Page " + page + " copied";
        } else {
            int pct = Math.max(1, Math.round(f * 100));
            copy = String.valueOf(pct);
            say = pct + "% copied (choose percent on Goodreads)";
        }
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Progress", copy));
        Ui.toast(a, say + ". On Goodreads tap Update progress, then paste.");
    }

    private static void view(Activity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Ui.toast(a, "No app here can open Goodreads");
        }
    }

    // ------------------------------------------------------------ network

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
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/124.0 Mobile Safari/537.36")
                .build();
        try (okhttp3.Response r = http().newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new java.io.IOException("HTTP " + r.code());
            return r.body().string();
        }
    }

    private static Bitmap picture(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            okhttp3.Request req = new okhttp3.Request.Builder().url(url).build();
            try (okhttp3.Response r = http().newCall(req).execute()) {
                if (!r.isSuccessful() || r.body() == null) return null;
                byte[] data = r.body().bytes();
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }
}
