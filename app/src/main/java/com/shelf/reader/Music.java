package com.shelf.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Reading music: calm pieces free to use, downloaded into the app so they play offline.
 *
 * <p>Piano and ambient pieces are by Kevin MacLeod (incompetech.com), licensed under Creative
 * Commons Attribution 4.0, which asks only that he is credited. The classical recordings are
 * from Wikimedia Commons: public domain or CC0, except the Moonlight Sonata (CC BY-SA 2.0 DE).
 */
final class Music {
    private Music() {}

    static final String KEVIN = "Kevin MacLeod (incompetech.com) · CC BY 4.0";
    private static final String IC = "https://incompetech.com/music/royalty-free/mp3-royaltyfree/";
    private static final String WM = "https://upload.wikimedia.org/wikipedia/commons/";

    /** One piece of music. */
    static final class Track {
        final String id, title, group, url, credit;
        final long bytes;

        Track(String id, String title, String group, String url, long bytes, String credit) {
            this.id = id;
            this.title = title;
            this.group = group;
            this.url = url;
            this.bytes = bytes;
            this.credit = credit;
        }

        String extension() {
            return url.endsWith(".ogg") ? ".ogg" : ".mp3";
        }
    }

    static final List<Track> ALL;

    static {
        List<Track> t = new ArrayList<>();
        String piano = "Quiet piano", calm = "Calm & ambient", classic = "Classical";
        kevin(t, "Gymnopedie No 1", "Gymnopédie No. 1", piano, 7487656);
        kevin(t, "Meditation Impromptu 01", "Meditation Impromptu I", piano, 7042622);
        kevin(t, "Meditation Impromptu 02", "Meditation Impromptu II", piano, 8261798);
        kevin(t, "Meditation Impromptu 03", "Meditation Impromptu III", piano, 8423717);
        kevin(t, "Dreamer", "Dreamer", piano, 6532428);
        kevin(t, "At Rest", "At Rest", piano, 8264831);
        kevin(t, "Peaceful Desolation", "Peaceful Desolation", piano, 3648906);
        kevin(t, "Wallpaper", "Wallpaper", piano, 8804339);
        kevin(t, "Frost Waltz", "Frost Waltz", piano, 5526812);
        kevin(t, "Lasting Hope", "Lasting Hope", piano, 5866781);
        kevin(t, "Thinking Music", "Thinking Music", piano, 6270785);
        kevin(t, "Bathed in the Light", "Bathed in the Light", piano, 6765750);
        kevin(t, "Somewhere Sunny", "Somewhere Sunny", piano, 2482004);
        kevin(t, "Relaxing Piano Music", "Relaxing Piano Music (long)", piano, 47812614);
        kevin(t, "Healing", "Healing", calm, 20805074);
        kevin(t, "Clean Soul", "Clean Soul", calm, 12271405);
        kevin(t, "Floating Cities", "Floating Cities", calm, 5892113);
        kevin(t, "Lightless Dawn", "Lightless Dawn", calm, 15197957);
        kevin(t, "Dream Culture", "Dream Culture", calm, 8576659);
        kevin(t, "Comfortable Mystery", "Comfortable Mystery", calm, 7808360);
        kevin(t, "Ascending the Vale", "Ascending the Vale", calm, 7926743);
        kevin(t, "Reawakening", "Reawakening", calm, 8565155);
        kevin(t, "Long Note One", "Long Note One", calm, 17761954);
        kevin(t, "Ethereal Relaxation", "Ethereal Relaxation (long)", calm, 33723695);
        t.add(new Track("clair-de-lune", "Debussy — Clair de lune", classic,
                WM + "b/be/Clair_de_lune_%28Claude_Debussy%29_Suite_bergamasque.ogg", 15740765,
                "Wikimedia Commons · public domain"));
        t.add(new Track("chopin-nocturne", "Chopin — Nocturne Op. 9 No. 2", classic,
                WM + "5/5c/Frederic_Chopin_-_Nocturne_Eb_major_Opus_9%2C_number_2.ogg", 13541182,
                "Wikimedia Commons · public domain"));
        t.add(new Track("satie-gymnopedie", "Satie — Gymnopédie No. 1", classic,
                WM + "9/90/Erik_Satie_-_gymnopedies_-_la_1_ere._lent_et_douloureux.ogg", 3696351,
                "Robin Alciatore · public domain"));
        t.add(new Track("bach-air", "Bach — Air", classic,
                WM + "1/1e/Air_%28Bach%29.ogg", 2758350, "Wikimedia Commons · public domain"));
        t.add(new Track("bach-prelude", "Bach — Prelude in C major", classic,
                WM + "b/b6/Kimiko_Ishizaka_-_Bach_-_Well-Tempered_Clavier%2C_Book_1_-_01_Prelude_No._1_in_C_major%2C_BWV_846.ogg",
                3574637, "Kimiko Ishizaka · CC0"));
        t.add(new Track("moonlight", "Beethoven — Moonlight Sonata, 1st movement", classic,
                WM + "e/eb/Beethoven_Moonlight_1st_movement.ogg", 6633329,
                "Wikimedia Commons · CC BY-SA 2.0 DE"));
        ALL = Collections.unmodifiableList(t);
    }

    private static void kevin(List<Track> t, String file, String title, String group, long bytes) {
        t.add(new Track("km-" + file.toLowerCase().replace(' ', '-'), title, group,
                IC + file.replace(" ", "%20") + ".mp3", bytes, KEVIN));
    }

    static Track find(String id) {
        for (Track t : ALL) if (t.id.equals(id)) return t;
        return null;
    }

    // ------------------------------------------------------------ files

    static File file(Context c, Track t) {
        File dir = new File(c.getFilesDir(), "music");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, t.id + t.extension());
    }

    static boolean downloaded(Context c, Track t) {
        return file(c, t).length() > 0;
    }

    /** The downloaded pieces, in list order: what plays. */
    static List<Track> ready(Context c) {
        List<Track> out = new ArrayList<>();
        for (Track t : ALL) if (downloaded(c, t)) out.add(t);
        return out;
    }

    static void delete(Context c, Track t) {
        file(c, t).delete();
    }

    // ------------------------------------------------------------ downloading

    /** How far each download has got, 0–100, while it runs. */
    static final Map<String, Integer> progress = Collections.synchronizedMap(new HashMap<String, Integer>());
    private static final ExecutorService ONE = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> watchers = new ArrayList<>();
    private static okhttp3.OkHttpClient http;

    static void watch(Runnable r) {
        if (!watchers.contains(r)) watchers.add(r);
    }

    static void unwatch(Runnable r) {
        watchers.remove(r);
    }

    private static void changed() {
        MAIN.post(new Runnable() {
            @Override public void run() {
                for (Runnable r : new ArrayList<>(watchers)) r.run();
            }
        });
    }

    private static synchronized okhttp3.OkHttpClient http() {
        if (http == null) {
            http = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build();
        }
        return http;
    }

    /** Downloads a piece (one at a time), then runs {@code then} on the main thread if it worked. */
    static void download(final Context context, final Track t, final Runnable then) {
        if (downloaded(context, t) || progress.containsKey(t.id)) return;
        progress.put(t.id, 0);
        changed();
        final Context app = context.getApplicationContext();
        ONE.execute(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                File dest = file(app, t), part = new File(dest.getPath() + ".part");
                try {
                    okhttp3.Request req = new okhttp3.Request.Builder().url(t.url)
                            .header("User-Agent", "ShelfReader/1.0 (https://github.com/MiDoTheEng/shelf)")
                            .build();
                    try (okhttp3.Response r = http().newCall(req).execute()) {
                        if (r.isSuccessful() && r.body() != null) {
                            long total = r.body().contentLength() > 0 ? r.body().contentLength() : t.bytes;
                            try (InputStream in = r.body().byteStream(); FileOutputStream out = new FileOutputStream(part)) {
                                byte[] buf = new byte[32768];
                                long got = 0;
                                int n, last = -1;
                                while ((n = in.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                    got += n;
                                    int pct = (int) Math.min(99, got * 100 / Math.max(1, total));
                                    if (pct != last) {
                                        last = pct;
                                        progress.put(t.id, pct);
                                        changed();
                                    }
                                }
                            }
                            ok = part.length() > 0 && part.renameTo(dest);
                        }
                    }
                } catch (Exception ignored) {
                }
                if (!ok) part.delete();
                progress.remove(t.id);
                changed();
                final boolean done = ok;
                MAIN.post(new Runnable() {
                    @Override public void run() {
                        if (!done) Ui.toast(app, "Couldn't download “" + t.title + "”");
                        else if (then != null) then.run();
                    }
                });
            }
        });
    }
}
