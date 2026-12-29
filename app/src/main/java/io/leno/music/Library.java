package io.leno.music;

import android.app.DownloadManager;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;
import java.util.*;
import org.json.*;

final class Library {
    private static Library instance;
    static Library get(Context context) {
        if (instance == null) instance = new Library(context.getApplicationContext());
        return instance;
    }

    final Map<String, List<Song>> lists = new LinkedHashMap<>();
    final List<Song> recent;
    final SharedPreferences prefs;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DownloadManager manager;
    private final Map<Song, Long> ids = new LinkedHashMap<>();
    private final Map<Song, Progress> states = new HashMap<>();
    private boolean querying;
    private final java.util.concurrent.ExecutorService storage=java.util.concurrent.Executors.newSingleThreadExecutor();
    Runnable changed;

    private Library(Context context) {
        this.context = context;
        manager = context.getSystemService(DownloadManager.class);
        prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE);
        recent = Song.decode(array("recent"));
        JSONArray playlists = array("lists");
        for (int i = 0; i < playlists.length(); i++) {
            JSONObject item = playlists.optJSONObject(i);
            if (item != null) lists.put(item.optString("title"), Song.decode(item.optJSONArray("songs")));
        }
        JSONArray jobs = array("jobs");
        for (int i = 0; i < jobs.length(); i++) {
            try {
                JSONObject item = jobs.getJSONObject(i);
                ids.put(Song.read(item), item.getLong("job"));
            } catch (JSONException | IllegalArgumentException ignored) { /* Ignore malformed record. */ }
        }
    }

    JSONArray array(String key) {
        try { return new JSONArray(prefs.getString(key, "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }

    void saveLists() {
        Map<String,List<Song>> snapshot=new LinkedHashMap<>();
        lists.forEach((name,songs) -> snapshot.put(name,new ArrayList<>(songs)));
        storage.execute(() -> {
            JSONArray array = new JSONArray();
            snapshot.forEach((title, songs) -> {
                try { array.put(new JSONObject().put("title", title).put("songs", Song.encode(songs))); }
                catch (JSONException e) { throw new IllegalStateException(e); }
            });
            if (!prefs.edit().putString("lists", array.toString()).commit())
                main.post(() -> toast("保存失败，请检查剩余存储空间"));
        });
    }

    void played(Song song) {
        recent.remove(song);
        recent.add(0, song);
        if (recent.size() > 60) recent.remove(recent.size() - 1);
        prefs.edit().putString("recent", Song.encode(recent).toString()).apply();
    }

    private void saveJobs() {
        JSONArray jobs = new JSONArray();
        ids.forEach((song, id) -> {
            try { jobs.put(song.json().put("job", id)); }
            catch (JSONException e) { throw new IllegalStateException(e); }
        });
        prefs.edit().putString("jobs", jobs.toString()).apply();
        notifyChange();
    }

    enum Status { NONE, STARTING, RUNNING, WAITING, DONE, FAILED }
    static final class Progress {
        final Status status;
        final int percent;
        Progress(Status status, int percent) { this.status = status; this.percent = percent; }
    }

    List<Song> downloads() {
        List<Song> songs = new ArrayList<>(ids.keySet());
        Collections.reverse(songs);
        return songs;
    }

    Progress progress(Song song) {
        return states.getOrDefault(song, new Progress(ids.containsKey(song) ? Status.STARTING : Status.NONE, 0));
    }

    String downloadedSource(Song song) {
        Long id = ids.get(song);
        return id == null || id <= 0 ? "" : prefs.getString("source-" + id, "");
    }

    Long job(Song song) { return ids.get(song); }

    Uri local(Long id) {
        if (id == null || id <= 0) return null;
        try {
            Uri uri = manager.getUriForDownloadedFile(id);
            if (uri != null) try (ParcelFileDescriptor fd = manager.openDownloadedFile(id)) {
                if (fd != null && fd.getStatSize() > 0) return uri;
            }
        } catch (Exception ignored) { /* File may have been removed externally. */ }
        return null;
    }

    void download(Song song) {
        Status status = progress(song).status;
        if (status == Status.DONE) { toast("已保存在 Music/LenoMusic"); return; }
        if (status != Status.FAILED && status != Status.NONE) { toast("正在下载"); return; }
        ids.put(song, 0L);
        states.put(song, new Progress(Status.STARTING, 0));
        saveJobs();
        toast("已加入下载队列");
        Catalog.io.execute(() -> {
            try {
                // Downloads prefer lossless FLAC when available (same as desktop LenoMusic).
                Catalog.Media file = Catalog.resolve(song, true);
                String title = (song.name + " - " + song.artist).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
                if (title.length() > 60) title = title.substring(0, 60);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(file.url))
                    .addRequestHeader("User-Agent", Catalog.DESKTOP_UA)
                    .setMimeType(file.mime).setTitle(song.name).setDescription(song.artist)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC, "LenoMusic/" + title + "." + file.extension)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                if (file.url.contains("music.126.net")) request.addRequestHeader("Referer", Catalog.NET);
                long id = manager.enqueue(request);
                main.post(() -> {
                    ids.put(song, id);
                    prefs.edit().putString("source-" + id,
                        file.song.label() + " · " + file.extension.toUpperCase(Locale.ROOT)).apply();
                    states.put(song, new Progress(Status.RUNNING, 0));
                    saveJobs();
                    refresh();
                });
            } catch (Exception e) {
                main.post(() -> {
                    ids.put(song, -1L);
                    states.put(song, new Progress(Status.FAILED, 0));
                    saveJobs();
                    toast(e instanceof Catalog.Unavailable ? e.getMessage() : "下载失败，请检查网络后重试");
                });
            }
        });
    }

    void removeDownload(Song song) {
        removeDownloads(Collections.singleton(song));
    }

    void removeDownloads(Collection<Song> songs) {
        SharedPreferences.Editor editor=prefs.edit();
        List<Long> removed=new ArrayList<>();
        for (Song song:songs) {
            if (progress(song).status==Status.STARTING) continue;
            Long id=ids.remove(song);
            if(id!=null && id>0) {
                removed.add(id);
                editor.remove("source-"+id);
            }
            states.remove(song);
        }
        editor.apply();
        saveJobs();
        if (!removed.isEmpty()) Catalog.io.execute(() -> {
            try { manager.remove(removed.stream().mapToLong(Long::longValue).toArray()); }
            catch(RuntimeException e) { main.post(() -> toast("部分文件未能删除，请检查音乐目录")); }
        });
    }

    void refresh() {
        if (querying || ids.isEmpty()) return;
        querying = true;
        Map<Song, Long> snapshot = new LinkedHashMap<>(ids);
        Catalog.io.execute(() -> {
            Map<Long, Progress> result = new HashMap<>();
            long[] jobs = snapshot.values().stream().filter(id -> id > 0).mapToLong(Long::longValue).toArray();
            boolean success = true;
            if (jobs.length > 0) try (Cursor c = manager.query(new DownloadManager.Query().setFilterById(jobs))) {
                while (c != null && c.moveToNext()) {
                    long id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                    int state = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    long got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    Status status;
                    switch (state) {
                        case DownloadManager.STATUS_SUCCESSFUL: status = Status.DONE; break;
                        case DownloadManager.STATUS_FAILED: status = Status.FAILED; break;
                        case DownloadManager.STATUS_RUNNING: status = Status.RUNNING; break;
                        default: status = Status.WAITING;
                    }
                    result.put(id, new Progress(status, total > 0 ? (int) (100 * got / total) : 0));
                }
            } catch (RuntimeException e) { success = false; }
            boolean ok = success;
            main.post(() -> {
                querying = false;
                if (!ok) return;
                boolean dirty = false;
                for (Map.Entry<Song, Long> pair : snapshot.entrySet()) {
                    Song song = pair.getKey();
                    Long id = pair.getValue();
                    if (!id.equals(ids.get(song)) || (id == 0 && states.containsKey(song))) continue;
                    Progress next = result.getOrDefault(id, new Progress(Status.FAILED, 0));
                    Progress old = progress(song);
                    if (old.status != next.status || old.percent != next.percent) dirty = true;
                    states.put(song, next);
                }
                if (dirty) notifyChange();
            });
        });
    }

    boolean busy() {
        for (Song s : ids.keySet()) {
            Status state = progress(s).status;
            if (state != Status.DONE && state != Status.FAILED) return true;
        }
        return false;
    }

    private void notifyChange() { if (changed != null) changed.run(); }
    void toast(String message) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show(); }
}
