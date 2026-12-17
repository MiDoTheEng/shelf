package com.shelf.reader;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import com.shelf.reader.core.Util;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The X queue: saved quotes waiting to be posted on X, one a day.
 * Nothing is posted automatically: the app opens X with the quote already typed and the
 * user presses Post. The daily reminder is a single inexact alarm that never wakes the
 * phone, so it costs no battery.
 */
final class XQueue {
    static final int LIMIT = 280;
    private static final String CHANNEL = "xqueue";
    private static final int NOTE_ID = 7301;

    /** A quote in the queue, with the book it came from. */
    static final class Item {
        String text = "";
        String title = "";
        String author = "";
        long saved;
        long posted;
        long skipped;

        String key() {
            return text;
        }

        String post() {
            return Quotes.shareText(title, author, text);
        }

        int length() {
            String p = post();
            return p.codePointCount(0, p.length());
        }
    }

    private XQueue() {}

    // -------------------------------------------------------------- posted / skipped

    private static File file(Context c, String kind) {
        return new File(c.getFilesDir(), "x-" + kind + ".json");
    }

    static HashMap<String, Long> load(Context c, String kind) {
        HashMap<String, Long> map = new HashMap<>();
        File f = file(c, kind);
        if (!f.exists()) return map;
        try {
            JSONObject o = new JSONObject(new String(Util.readAll(new FileInputStream(f)), StandardCharsets.UTF_8));
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                map.put(k, o.optLong(k, 0));
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    static void save(Context c, String kind, Map<String, Long> map) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, Long> e : map.entrySet()) o.put(e.getKey(), (long) e.getValue());
            FileOutputStream out = new FileOutputStream(file(c, kind));
            try {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Posted quotes are kept on every device (through sync), so a quote posted from the
     * phone never comes up again on the tablet. A value of 0 or less means "put back".
     */
    static void markPosted(Context c, String key, boolean posted) {
        HashMap<String, Long> map = load(c, "posted");
        long now = System.currentTimeMillis();
        map.put(key, posted ? now : -now);
        save(c, "posted", map);
        HashMap<String, Long> skip = load(c, "skipped");
        if (skip.remove(key) != null) save(c, "skipped", skip);
        Sync.request(c);
    }

    /** Moves a quote to the end of the queue (on this device only). */
    static void skip(Context c, String key) {
        HashMap<String, Long> map = load(c, "skipped");
        map.put(key, System.currentTimeMillis());
        save(c, "skipped", map);
    }

    /** Combines posted marks from another device: the later change wins. Returns true if this side changed. */
    static boolean mergePosted(Map<String, Long> mine, Map<String, Long> theirs) {
        boolean changed = false;
        for (Map.Entry<String, Long> e : theirs.entrySet()) {
            Long m = mine.get(e.getKey());
            if (m == null || Math.abs(e.getValue()) > Math.abs(m)) {
                mine.put(e.getKey(), e.getValue());
                changed = true;
            }
        }
        for (Map.Entry<String, Long> e : mine.entrySet()) {
            Long t = theirs.get(e.getKey());
            if (t == null || Math.abs(e.getValue()) > Math.abs(t)) theirs.put(e.getKey(), e.getValue());
        }
        return changed;
    }

    // ------------------------------------------------------------------- the queue

    /** Every saved quote; waiting ones first (oldest saved first, skipped at the end), then posted ones. */
    static List<Item> all(Context c) {
        HashMap<String, Long> posted = load(c, "posted"), skipped = load(c, "skipped");
        ArrayList<Item> out = new ArrayList<>();
        HashMap<String, Boolean> seen = new HashMap<>();
        for (Quotes.BookQuotes s : Quotes.all(c)) {
            for (Quotes.Quote q : s.quotes) {
                if (seen.containsKey(q.text)) continue;
                seen.put(q.text, true);
                Item i = new Item();
                i.text = q.text;
                i.title = s.title;
                i.author = s.author;
                i.saved = q.time;
                Long p = posted.get(q.text);
                i.posted = p == null || p <= 0 ? 0 : p;
                Long k = skipped.get(q.text);
                i.skipped = k == null ? 0 : k;
                out.add(i);
            }
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                if ((a.posted > 0) != (b.posted > 0)) return a.posted > 0 ? 1 : -1;
                if (a.posted > 0) return Long.compare(b.posted, a.posted);
                if (a.skipped != b.skipped) return Long.compare(a.skipped, b.skipped);
                return Long.compare(a.saved, b.saved);
            }
        });
        return out;
    }

    static Item next(Context c) {
        for (Item i : all(c)) if (i.posted == 0) return i;
        return null;
    }

    static Item find(Context c, String key) {
        if (key == null) return null;
        for (Item i : all(c)) if (i.key().equals(key)) return i;
        return null;
    }

    static int waiting(Context c) {
        int n = 0;
        for (Item i : all(c)) if (i.posted == 0) n++;
        return n;
    }

    // ------------------------------------------------------------------- posting

    /** This device posts through the X website instead of the X app (chosen in the post menu). */
    static boolean useWeb(Context c) {
        return prefs(c).getBoolean("web", false);
    }

    static void setUseWeb(Context c, boolean web) {
        prefs(c).edit().putBoolean("web", web).apply();
    }

    /** True when the X app is installed and switched on. */
    static boolean hasXApp(Context c) {
        try {
            return c.getPackageManager().getApplicationInfo("com.twitter.android", 0).enabled;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Opens X's composer with the post typed in. The post is copied as well, so if X opens
     * without it (signed out, or an app that can't take it) it's one paste away. Uses the X app
     * when it's there, unless this device was set to the website. Returns false when nothing
     * could open X.
     */
    static boolean openX(Context c, String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Post", text));
        Ui.toast(c, "Quote copied too: if X opens empty, just paste it");
        if (!useWeb(c) && hasXApp(c)) {
            Intent app = new Intent(Intent.ACTION_SEND);
            app.setType("text/plain");
            app.putExtra(Intent.EXTRA_TEXT, text);
            app.setPackage("com.twitter.android");
            app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                c.startActivity(app);
                return true;
            } catch (Exception ignored) {
            }
        }
        // No X app (e.g. on the tablet): the website's compose page, signed in through the browser.
        Intent web = new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://x.com/intent/post?text=" + Uri.encode(text)));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(web);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // -------------------------------------------------------------- daily reminder

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("xqueue", Context.MODE_PRIVATE);
    }

    static boolean reminderOn(Context c) {
        return prefs(c).getBoolean("on", false);
    }

    static int hour(Context c) {
        return prefs(c).getInt("hour", 20);
    }

    static int minute(Context c) {
        return prefs(c).getInt("minute", 0);
    }

    static void setReminder(Context c, boolean on, int hour, int minute) {
        prefs(c).edit().putBoolean("on", on).putInt("hour", hour).putInt("minute", minute).apply();
        schedule(c);
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, XReminder.class).setAction(XReminder.FIRE);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** One alarm a day. It never wakes the phone: it is delivered the next time the screen is on. */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmIntent(c);
        am.cancel(pi);
        if (!reminderOn(c)) return;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour(c));
        cal.set(Calendar.MINUTE, minute(c));
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 60_000) cal.add(Calendar.DAY_OF_YEAR, 1);
        am.setWindow(AlarmManager.RTC, cal.getTimeInMillis(), 15 * 60_000L, pi);
    }

    static void channel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Quote of the day for X",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("One reminder a day with the next quote to post on X");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    /** Shows today's quote; tapping it opens X with the quote typed in. */
    static void notifyNext(Context c) {
        Item i = next(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (i == null) {
            nm.cancel(NOTE_ID);
            return;
        }
        channel(c);
        Intent post = new Intent(c, XPostActivity.class).putExtra("key", i.key())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY);
        PendingIntent tap = PendingIntent.getActivity(c, 2, post,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent skip = new Intent(c, XReminder.class).setAction(XReminder.SKIP).putExtra("key", i.key());
        PendingIntent skipPi = PendingIntent.getBroadcast(c, 3, skip,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body = i.post();
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_quote)
                .setColor(0xFFD4AF6A)
                .setContentTitle("Today's quote for X")
                .setContentText(Quotes.quoted(i.text))
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tap)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "Post to X", tap).build())
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "Skip", skipPi).build())
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(NOTE_ID, n);
        } catch (SecurityException ignored) {
            // Notifications are turned off for Shelf.
        }
    }

    static void cancelNote(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTE_ID);
    }
}
