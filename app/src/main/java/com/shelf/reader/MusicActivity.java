package com.shelf.reader;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reading music: calm pieces to download into the app and play while reading. Tap a piece to
 * download and play it; long-press a downloaded one to remove it. They play one after another,
 * round the list, until stopped.
 */
public class MusicActivity extends Activity {
    /** The list: a group's heading (a String) or a piece (a Track). */
    private final List<Object> rows = new ArrayList<>();
    private BaseAdapter adapter;
    private TextView nowTitle, playButton, allButton;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
        }
    };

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
        TextView title = Ui.barTitle(this, "Reading music");
        title.setTextSize(17);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        allButton = Ui.pill(this, "⬇  All", false);
        allButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                downloadAll();
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.rightMargin = Ui.dp(this, 12);
        bar.addView(allButton, alp);
        root.addView(bar);

        root.addView(nowPlaying());

        for (Music.Track t : Music.ALL) {
            String group = t.group;
            if (rows.isEmpty() || !groupOf(rows.size() - 1).equals(group)) rows.add(group);
            rows.add(t);
        }
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, Ui.dp(this, 12));
        adapter = new Rows();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Object row = rows.get(position);
                if (row instanceof Music.Track) tap((Music.Track) row);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                Object row = rows.get(position);
                if (!(row instanceof Music.Track) || !Music.downloaded(MusicActivity.this, (Music.Track) row)) {
                    return false;
                }
                remove((Music.Track) row);
                return true;
            }
        });
        list.addFooterView(credits(), null, false);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private String groupOf(int index) {
        for (int i = index; i >= 0; i--) if (rows.get(i) instanceof String) return (String) rows.get(i);
        return "";
    }

    @Override protected void onResume() {
        super.onResume();
        Music.watch(refresh);
        MusicService.watch(refresh);
        update();
    }

    @Override protected void onPause() {
        super.onPause();
        Music.unwatch(refresh);
        MusicService.unwatch(refresh);
    }

    // ------------------------------------------------------------ now playing

    private View nowPlaying() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x2AD4AF6A, 0x10D4AF6A});
        bg.setCornerRadius(Ui.dp(this, 16));
        bg.setStroke(Math.max(1, Ui.dp(this, 1)), 0x55D4AF6A);
        card.setBackground(bg);
        nowTitle = new TextView(this);
        nowTitle.setTextSize(15);
        nowTitle.setTextColor(0xFFEFE8D8);
        nowTitle.setTypeface(Typeface.create(Typeface.SERIF, Typeface.ITALIC));
        nowTitle.setMaxLines(2);
        card.addView(nowTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        playButton = control("▶", new View.OnClickListener() {
            @Override public void onClick(View v) {
                askNotifications();
                if (Music.ready(MusicActivity.this).isEmpty()) {
                    Ui.toast(MusicActivity.this, "Tap a piece below to download it first");
                    return;
                }
                MusicService.toggle(MusicActivity.this);
            }
        });
        card.addView(playButton);
        card.addView(control("⏭", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (MusicService.current != null) MusicService.next(MusicActivity.this);
            }
        }));
        card.addView(control("■", new View.OnClickListener() {
            @Override public void onClick(View v) {
                MusicService.stop(MusicActivity.this);
            }
        }));
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 8));
        wrap.addView(card);
        return wrap;
    }

    private TextView control(String symbol, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(symbol);
        b.setTextSize(20);
        b.setTextColor(BookView.GOLD);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)));
        return b;
    }

    private void update() {
        Music.Track now = MusicService.current == null ? null : Music.find(MusicService.current);
        if (now == null) {
            int ready = Music.ready(this).size();
            nowTitle.setText(ready == 0 ? "Download a few pieces, then play them while you read"
                    : ready + (ready == 1 ? " piece" : " pieces") + " ready to play");
        } else {
            nowTitle.setText((MusicService.playing ? "♪  " : "Paused · ") + now.title);
        }
        playButton.setText(MusicService.playing ? "❚❚" : "▶");
        boolean all = true;
        for (Music.Track t : Music.ALL) if (!Music.downloaded(this, t)) all = false;
        allButton.setVisibility(all ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------ actions

    private void tap(final Music.Track t) {
        askNotifications();
        if (Music.downloaded(this, t)) {
            if (t.id.equals(MusicService.current)) MusicService.toggle(this);
            else MusicService.play(this, t.id);
            return;
        }
        if (Music.progress.containsKey(t.id)) return;
        if (!Sync.connected(this)) {
            Ui.toast(this, "You're offline");
            return;
        }
        // Download, then play it straight away unless something else is already playing.
        Music.download(this, t, new Runnable() {
            @Override public void run() {
                if (!MusicService.playing && !isFinishing()) MusicService.play(MusicActivity.this, t.id);
            }
        });
    }

    private void downloadAll() {
        if (!Sync.connected(this)) {
            Ui.toast(this, "You're offline");
            return;
        }
        long bytes = 0;
        final List<Music.Track> missing = new ArrayList<>();
        for (Music.Track t : Music.ALL) {
            if (!Music.downloaded(this, t)) {
                missing.add(t);
                bytes += t.bytes;
            }
        }
        if (missing.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle("Download all the music?")
                .setMessage(missing.size() + " pieces, about " + mb(bytes) + ". Best on Wi-Fi.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        for (Music.Track t : missing) Music.download(MusicActivity.this, t, null);
                    }
                })
                .show();
    }

    private void remove(final Music.Track t) {
        new AlertDialog.Builder(this)
                .setTitle("Remove “" + t.title + "”?")
                .setMessage("It's deleted from this device (" + mb(t.bytes) + "). You can download it again any time.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Remove", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (t.id.equals(MusicService.current)) MusicService.stop(MusicActivity.this);
                        Music.delete(MusicActivity.this, t);
                        update();
                    }
                })
                .show();
    }

    /** The playing controls sit in the notification, which Android 13+ asks about once. */
    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 71);
        }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, bytes >= 100L << 20 ? "%.0f MB" : "%.1f MB", bytes / 1048576.0);
    }

    // ------------------------------------------------------------ list

    private View credits() {
        TextView t = new TextView(this);
        t.setText("Music credits\n"
                + "Piano and ambient pieces by Kevin MacLeod (incompetech.com), licensed under "
                + "Creative Commons: By Attribution 4.0 (creativecommons.org/licenses/by/4.0).\n"
                + "Classical recordings from Wikimedia Commons: public domain or CC0; the Moonlight "
                + "Sonata recording is CC BY-SA 2.0 DE. Bach's Prelude in C performed by Kimiko "
                + "Ishizaka; Satie's Gymnopédie by Robin Alciatore.");
        t.setTextSize(11.5f);
        t.setTextColor(0x88E8E2D4);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(Ui.dp(this, 22), Ui.dp(this, 18), Ui.dp(this, 22), Ui.dp(this, 10));
        return t;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return rows.get(position) instanceof String ? 0 : 1; }
        @Override public boolean isEnabled(int position) { return rows.get(position) instanceof Music.Track; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Context c = MusicActivity.this;
            Object row = rows.get(position);
            if (row instanceof String) {
                TextView h = new TextView(c);
                h.setText(((String) row).toUpperCase(Locale.ROOT));
                h.setTextSize(12);
                h.setLetterSpacing(0.12f);
                h.setTextColor(0xAAD4AF6A);
                h.setPadding(Ui.dp(c, 22), Ui.dp(c, 18), Ui.dp(c, 22), Ui.dp(c, 6));
                return h;
            }
            Music.Track t = (Music.Track) row;
            boolean have = Music.downloaded(c, t);
            Integer pct = Music.progress.get(t.id);
            boolean now = t.id.equals(MusicService.current);

            LinearLayout r = new LinearLayout(c);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(c, 22), Ui.dp(c, 10), Ui.dp(c, 16), Ui.dp(c, 10));
            if (now) r.setBackgroundColor(0x14D4AF6A);
            LinearLayout text = new LinearLayout(c);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(c);
            name.setText(t.title);
            name.setTextSize(15);
            name.setTextColor(now ? BookView.GOLD : 0xFFEFE8D8);
            name.setTypeface(Typeface.create(Typeface.SERIF, now ? Typeface.BOLD : Typeface.NORMAL));
            text.addView(name);
            TextView sub = new TextView(c);
            sub.setText(mb(t.bytes) + (have ? "  ·  downloaded" : ""));
            sub.setTextSize(11.5f);
            sub.setTextColor(0x88E8E2D4);
            text.addView(sub);
            r.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView state = new TextView(c);
            state.setGravity(Gravity.CENTER);
            state.setTextSize(pct != null ? 13 : 18);
            state.setTextColor(have || pct != null ? BookView.GOLD : 0x99E8E2D4);
            if (pct != null) state.setText(pct + "%");
            else if (!have) state.setText("⬇");
            else if (now && MusicService.playing) state.setText("❚❚");
            else state.setText("▶");
            r.addView(state, new LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 40)));
            return r;
        }
    }

    // ------------------------------------------------------------ from the reader

    /**
     * The reader's ♪ button: play, pause or skip without leaving the book; the full list is a
     * tap away. With nothing downloaded yet it goes straight to the list.
     */
    static void showPanel(final Activity a) {
        if (Music.ready(a).isEmpty()) {
            a.startActivity(new android.content.Intent(a, MusicActivity.class));
            return;
        }
        Music.Track now = MusicService.current == null ? null : Music.find(MusicService.current);
        String status = now == null ? "Not playing" : (MusicService.playing ? "Playing: " : "Paused: ") + now.title;
        String[] items = {MusicService.playing ? "❚❚   Pause" : "▶   Play",
                "⏭   Next piece", "■   Stop", "♪   All music…"};
        new AlertDialog.Builder(a)
                .setTitle(status)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            MusicService.toggle(a);
                        } else if (which == 1) {
                            if (MusicService.current == null) MusicService.toggle(a);
                            else MusicService.next(a);
                        } else if (which == 2) {
                            MusicService.stop(a);
                        } else {
                            a.startActivity(new android.content.Intent(a, MusicActivity.class));
                        }
                    }
                })
                .show();
    }
}
