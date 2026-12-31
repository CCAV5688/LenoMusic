package io.leno.music;

import org.json.*;
import java.util.*;

final class Song {
    enum Source {
        NETEASE("网易云"), KUWO("酷我"), QQ("QQ音乐"), KUGOU("酷狗"), YINYUEKU("音乐库"), IMPORT("导入");
        final String label;
        Source(String label) { this.label = label; }
    }

    final Source source;
    final String id;
    final String provider, signature;
    final String name, artist, cover;
    final int seconds;
    final boolean restricted;
    final long heat;

    Song(Source source, long id, String name, String artist, String cover, int seconds, boolean restricted) {
        this(source, Long.toString(id), name, artist, cover, seconds, restricted, "", "", 0);
    }

    Song(Source source, String id, String name, String artist, String cover, int seconds, boolean restricted,
         String provider, String signature) {
        this(source, id, name, artist, cover, seconds, restricted, provider, signature, 0);
    }

    Song(Source source, String id, String name, String artist, String cover, int seconds, boolean restricted,
         String provider, String signature, long heat) {
        this.source = source;
        this.provider = provider == null ? "" : provider;
        this.signature = signature == null ? "" : signature;
        this.id = id;
        this.name = name;
        this.artist = artist;
        this.cover = cover == null ? "" : cover;
        this.seconds = seconds;
        this.restricted = restricted;
        this.heat = Math.max(0, heat);
    }

    String key() { return source.name() + "-" + (provider.isEmpty() ? "" : provider + "-") + id; }

    String label() {
        if (source != Source.YINYUEKU) return source.label;
        switch (provider) {
            case "netease": return "音乐库·网易云";
            case "tencent": return "音乐库·QQ";
            case "kugou": return "音乐库·酷狗";
            case "kuwo": return "音乐库·酷我";
            default: return source.label;
        }
    }

    JSONObject json() {
        try {
            return new JSONObject().put("source", source.name()).put("id", id).put("name", name)
                .put("provider", provider).put("signature", signature)
                .put("artist", artist).put("cover", cover).put("seconds", seconds).put("restricted", restricted);
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    static Song read(JSONObject obj) throws JSONException {
        return new Song(Source.valueOf(obj.getString("source")), obj.getString("id"),
            obj.getString("name"), obj.getString("artist"), obj.optString("cover"), obj.optInt("seconds"),
            obj.optBoolean("restricted"), obj.optString("provider"), obj.optString("signature"),
            obj.optLong("heat", 0));
    }

    static JSONArray encode(List<Song> songs) {
        JSONArray a = new JSONArray();
        for (Song song : songs) a.put(song.json());
        return a;
    }

    static List<Song> decode(JSONArray a) {
        List<Song> songs = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) {
            try { songs.add(read(a.getJSONObject(i))); }
            catch (JSONException | IllegalArgumentException ignored) { /* Skip invalid row. */ }
        }
        return songs;
    }

    Song withHeat(long nextHeat) {
        return new Song(source, id, name, artist, cover, seconds, restricted, provider, signature, nextHeat);
    }

    Song withCover(String nextCover) {
        return new Song(source, id, name, artist, nextCover, seconds, restricted, provider, signature, heat);
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof Song)) return false;
        Song song = (Song) other;
        return song.source == source && song.id.equals(id) && song.provider.equals(provider);
    }
    @Override public int hashCode() { return Objects.hash(source, provider, id); }
}
