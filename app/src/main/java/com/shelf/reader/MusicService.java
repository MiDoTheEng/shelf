package com.shelf.reader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays the downloaded reading music, one piece after another round the list, and keeps
 * playing while you read, turn pages, switch books or lock the screen. Pause, next and stop
 * are in the notification. It steps aside for calls and other sounds, and stops using the
 * battery as soon as it's stopped.
 */
public class MusicService extends Service implements MediaPlayer.OnCompletionListener,
        AudioManager.OnAudioFocusChangeListener {
    private static final String CHANNEL = "music";
    private static final int NOTE = 7101;
    private static final String PLAY = "play", TOGGLE = "toggle", NEXT = "next", STOP = "stop";

    /** What's playing, for the screens that show it: null when nothing is. */
    static volatile String current;
    static volatile boolean playing;
    private static final List<Runnable> watchers = new ArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private MediaPlayer player;
    private AudioManager audio;
    private AudioFocusRequest focus;

    // ------------------------------------------------------------ for the screens

    static void play(Context c, String id) {
        send(c, PLAY, id);
    }

    static void toggle(Context c) {
        if (current == null) {
            List<Music.Track> ready = Music.ready(c);
            if (!ready.isEmpty()) play(c, ready.get(0).id);
            return;
        }
        send(c, TOGGLE, null);
    }

    static void next(Context c) {
        send(c, NEXT, null);
    }

    static void stop(Context c) {
        if (current != null) send(c, STOP, null);
    }

    private static void send(Context c, String action, String id) {
        Intent i = new Intent(c, MusicService.class).setAction(action);
        if (id != null) i.putExtra("id", id);
        if (PLAY.equals(action) && Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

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

    // ------------------------------------------------------------ the service

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (PLAY.equals(action)) {
            start(Music.find(intent.getStringExtra("id")));
        } else if (TOGGLE.equals(action)) {
            if (player == null) {
                stopEverything();
            } else if (playing) {
                player.pause();
                playing = false;
                show();
                changed();
            } else if (askFocus()) {
                player.start();
                playing = true;
                show();
                changed();
            }
        } else if (NEXT.equals(action)) {
            start(after(current));
        } else {
            stopEverything();
        }
        return START_NOT_STICKY;
    }

    /** The downloaded piece after this one, round to the start again. */
    private Music.Track after(String id) {
        List<Music.Track> ready = Music.ready(this);
        if (ready.isEmpty()) return null;
        for (int i = 0; i < ready.size(); i++) {
            if (ready.get(i).id.equals(id)) return ready.get((i + 1) % ready.size());
        }
        return ready.get(0);
    }

    private void start(Music.Track t) {
        if (t == null || !Music.downloaded(this, t)) {
            // Android expects the notification even when there turns out to be nothing to play.
            playing = true;
            show();
            stopEverything();
            return;
        }
        current = t.id;
        // Shown at once (Android expects it the moment playing starts), corrected below.
        playing = true;
        show();
        try {
            if (player == null) {
                player = new MediaPlayer();
                player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
                player.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                player.setOnCompletionListener(this);
            } else {
                player.reset();
            }
            File f = Music.file(this, t);
            player.setDataSource(f.getPath());
            player.prepare();
            if (askFocus()) {
                player.start();
                playing = true;
            } else {
                playing = false;
            }
        } catch (Exception e) {
            playing = false;
            Ui.toast(this, "Couldn't play “" + t.title + "”");
        }
        show();
        changed();
    }

    @Override public void onCompletion(MediaPlayer mp) {
        start(after(current));
    }

    private boolean askFocus() {
        if (audio == null) audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audio == null) return true;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focus == null) {
                focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setOnAudioFocusChangeListener(this).build();
            }
            return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        return true;
    }

    /** A call or another sound: pause, and carry on when it's done if it was brief. */
    private boolean pausedForOther;

    @Override public void onAudioFocusChange(int change) {
        if (player == null) return;
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (pausedForOther && !playing) {
                player.start();
                playing = true;
            }
            player.setVolume(1f, 1f);
            pausedForOther = false;
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            player.setVolume(0.25f, 0.25f);
            return;
        } else if (playing) {
            player.pause();
            playing = false;
            pausedForOther = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
        }
        show();
        changed();
    }

    private void stopEverything() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        if (audio != null && focus != null && Build.VERSION.SDK_INT >= 26) audio.abandonAudioFocusRequest(focus);
        current = null;
        playing = false;
        stopForeground(true);
        stopSelf();
        changed();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        if (player != null) {
            player.release();
            player = null;
        }
        current = null;
        playing = false;
        changed();
    }

    // ------------------------------------------------------------ notification

    private PendingIntent action(String what, int code) {
        Intent i = new Intent(this, MusicService.class).setAction(what);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void show() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Reading music", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Music.Track t = current == null ? null : Music.find(current);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MusicActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(t == null ? "Reading music" : t.title)
                .setContentText(playing ? "Playing" : "Paused")
                .setContentIntent(open)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, playing ? "Pause" : "Play", action(TOGGLE, 1)).build())
                .addAction(new Notification.Action.Builder(null, "Next", action(NEXT, 2)).build())
                .addAction(new Notification.Action.Builder(null, "Stop", action(STOP, 3)).build())
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1))
                .build();
        if (playing) {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTE, n);
        } else {
            // Paused: no longer kept running in the foreground, but the controls stay.
            stopForeground(false);
            if (nm != null) nm.notify(NOTE, n);
        }
    }
}
