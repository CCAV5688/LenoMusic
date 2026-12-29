package io.leno.music;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;
import java.util.*;
import static android.media.session.PlaybackState.*;

public final class Playback extends Service {
    final class Handle extends Binder { Playback service() { return Playback.this; } }
    @Override public IBinder onBind(Intent intent) { return new Handle(); }

    private static final String CHANNEL = "music";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioAttributes attributes = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private MediaSession session;
    private MediaPlayer player;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private Library library;
    private List<Song> queue = new ArrayList<>();
    private int generation;
    private boolean resumeOnGain, registered, continueOnError, finished;
    Song current;
    Song resolved;
    String activeTag = "";
    boolean loading, playing, ready;
    Runnable changed;

    private final BroadcastReceiver unplug = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) pause();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        library = Library.get(this);
        audio = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(change -> {
                switch (change) {
                    case AudioManager.AUDIOFOCUS_LOSS: pause(); break;
                    case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                        if (playing && player != null) { player.pause(); playing = false; resumeOnGain = true; update(); }
                        break;
                    case AudioManager.AUDIOFOCUS_GAIN:
                        if (resumeOnGain && ready) resume();
                        break;
                }
            }).build();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "音乐播放", NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "LenoMusic");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!playing && !loading) toggle(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { stopPlayback(); }
            @Override public void onSkipToNext() { skip(1); }
            @Override public void onSkipToPrevious() { skip(-1); }
            @Override public void onSeekTo(long ms) { seek((int) ms); }
        });
        registerReceiver(unplug, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        registered = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (current == null) { stopSelf(); return START_NOT_STICKY; }
        String action = intent == null ? null : intent.getAction();
        if (action != null) switch (action) {
            case "toggle": toggle(); break;
            case "next": skip(1); break;
            case "previous": skip(-1); break;
            case "stop": stopPlayback(); break;
        }
        return START_NOT_STICKY;
    }

    void play(List<Song> songs, Song song, boolean continuous) {
        if (songs.isEmpty()) return;
        queue = new ArrayList<>(songs);
        load(song, continuous);
    }

    private void load(Song song, boolean continuous) {
        continueOnError = continuous;
        finished = false;
        releasePlayer();
        current = song;
        activeTag = "";
        resolved = null;
        loading = true;
        int token = generation;
        try {
            startForegroundService(new Intent(this, Playback.class));
        } catch (RuntimeException ignored) { /* Foreground start allowed while visible. */ }
        session.setActive(true);
        update();
        Long job = library.job(song);
        Catalog.io.execute(() -> {
            try {
                Uri local = library.local(job);
                if (local != null) {
                    main.post(() -> {
                        if (token == generation) {
                            activeTag = "本地文件";
                            prepare(local, null);
                        }
                    });
                    return;
                }
                Catalog.Media media = Catalog.resolve(song, false);
                Uri uri = Uri.parse(media.url);
                Map<String, String> headers = new HashMap<>();
                headers.put("User-Agent", Catalog.DESKTOP_UA);
                if (media.url.contains("music.126.net")) headers.put("Referer", Catalog.NET);
                String tag = media.song.label() + " · " + media.extension.toUpperCase(Locale.ROOT);
                main.post(() -> {
                    if (token == generation) {
                        activeTag = tag;
                        resolved = media.song;
                        prepare(uri, headers);
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (token == generation) fail(error instanceof Catalog.Unavailable ?
                        error.getMessage() : "无法连接音源，请检查网络或更换来源");
                });
            }
        });
    }

    private void prepare(Uri uri, Map<String, String> headers) {
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(attributes);
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnPreparedListener(mp -> {
                if (mp != player) return;
                loading = false;
                ready = true;
                resume();
                if (playing) library.played(current);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp == player) fail("播放失败，请尝试切换其他来源");
                return true;
            });
            player.setOnCompletionListener(mp -> {
                if (mp != player) return;
                if (!advance()) {
                    finished = true;
                    releasePlayer();
                    update();
                }
            });
            if (headers != null && !headers.isEmpty()) player.setDataSource(this, uri, headers);
            else player.setDataSource(this, uri);
            player.prepareAsync();
        } catch (Exception e) { fail("无法播放这首歌"); }
    }

    private void resume() {
        resumeOnGain = false;
        if (!ready || player == null) return;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            library.toast("暂时无法获取音频焦点");
            update();
            return;
        }
        player.start();
        playing = true;
        update();
    }

    private void pause() {
        resumeOnGain = false;
        if (loading) releasePlayer();
        else if (playing && player != null) { player.pause(); playing = false; }
        audio.abandonAudioFocusRequest(focus);
        update();
    }

    void toggle() {
        if (playing || loading) pause();
        else if (ready) resume();
        else if (current != null && !queue.isEmpty()) load(finished ? queue.get(0) : current, finished || continueOnError);
    }

    private boolean advance() {
        int next = queue.indexOf(current) + 1;
        if (next < 0 || next >= queue.size()) return false;
        load(queue.get(next), true);
        return true;
    }

    void skip(int step) {
        if (!queue.isEmpty()) load(queue.get(Math.floorMod(queue.indexOf(current) + step, queue.size())), false);
    }

    int position() { return ready && player != null ? player.getCurrentPosition() : 0; }
    int duration() { return ready && player != null ? player.getDuration() : current == null ? 0 : current.seconds * 1000; }
    void seek(int ms) { if (ready && player != null) { player.seekTo(ms); update(); } }

    private void fail(String message) {
        if (continueOnError && advance()) {
            library.toast("上一首暂不可用，已跳过");
            return;
        }
        releasePlayer();
        library.toast(message);
        update();
        stopForeground(STOP_FOREGROUND_REMOVE);
        getSystemService(NotificationManager.class).cancel(1);
        stopSelf();
    }

    private PendingIntent command(String action) {
        return PendingIntent.getService(this, action.hashCode(),
            new Intent(this, Playback.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
    }

    private void update() {
        if (current != null) {
            session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, current.name)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, current.artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration()).build());
            int state = loading ? STATE_BUFFERING : playing ? STATE_PLAYING : STATE_PAUSED;
            session.setPlaybackState(new PlaybackState.Builder().setState(state, position(), playing ? 1f : 0f)
                .setActions(ACTION_SKIP_TO_PREVIOUS | ACTION_PLAY_PAUSE | ACTION_PLAY | ACTION_PAUSE
                    | ACTION_SKIP_TO_NEXT | ACTION_SEEK_TO | ACTION_STOP).build());
            boolean active = playing || loading;
            Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.note).setContentTitle(current.name)
                .setContentText(loading ? "正在加载音源…" : current.artist)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setDeleteIntent(command("stop")).setOnlyAlertOnce(true)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .addAction(android.R.drawable.ic_media_previous, "上一首", command("previous"))
                .addAction(active ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    active ? "暂停" : "播放", command("toggle"))
                .addAction(android.R.drawable.ic_media_next, "下一首", command("next")).build();
            if (active) startForeground(1, n);
            else {
                stopForeground(STOP_FOREGROUND_DETACH);
                getSystemService(NotificationManager.class).notify(1, n);
            }
        }
        if (changed != null) changed.run();
    }

    private void releasePlayer() {
        generation++;
        if (player != null) {
            try { player.release(); } catch (RuntimeException ignored) {}
            player = null;
        }
        ready = playing = loading = resumeOnGain = false;
        audio.abandonAudioFocusRequest(focus);
    }

    private void stopPlayback() {
        releasePlayer();
        current = null;
        activeTag = "";
        session.setActive(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        getSystemService(NotificationManager.class).cancel(1);
        stopSelf();
        update();
    }

    @Override public void onDestroy() {
        releasePlayer();
        if (registered) unregisterReceiver(unplug);
        session.release();
        getSystemService(NotificationManager.class).cancel(1);
        super.onDestroy();
    }
}
