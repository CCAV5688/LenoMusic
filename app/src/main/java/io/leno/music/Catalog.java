package io.leno.music;

import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import static io.leno.music.Song.Source;

/**
 * Android port of LenoMusic desktop search & audio resolution across all 5 sources:
 * NETEASE, KUWO, QQ, KUGOU, and YINYUEKU, including desktop third-party fallbacks.
 */
final class Catalog {
    static final ExecutorService io = Executors.newFixedThreadPool(6);
    static final ExecutorService searches = Executors.newFixedThreadPool(6);
    private static final ExecutorService alternatives = Executors.newFixedThreadPool(12);

    private static final Map<String, List<Song>> recent = Collections.synchronizedMap(
        new LinkedHashMap<String, List<Song>>(48, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, List<Song>> entry) {
                return size() > 48;
            }
        });

    static final String NET = "https://music.163.com/";
    static final String KW = "https://www.kuwo.cn/";
    static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

    // From kuwo_core.leno signed_sources(): the first source unlocks full VIP tracks.
    static final String[] KUWO_SOURCES = {
        "kwplayerhd_ar_4.3.0.8_tianbao_T1A_qirui.apk",
        "kwplayercar_ar_6.0.0.9_B_jiakong_vh.apk",
        "kwplayercar_ar_6.0.1.0_apk_keluze.apk",
        "kwplayer_ar_4.4.2.7_B_nuoweida_vh.apk"
    };

    static HttpURLConnection open(String address) throws IOException {
        return open(address, 4000, 6000);
    }

    static HttpURLConnection open(String address, int connectMs, int readMs) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        URL url = new URL(address);
        String proto = url.getProtocol().toLowerCase(Locale.ROOT);
        if (!"https".equals(proto) && !"http".equals(proto)) throw new IOException("不支持的协议");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setRequestProperty("User-Agent", DESKTOP_UA);
        c.setRequestProperty("Accept", "*/*");
        if (address.startsWith(NET)) c.setRequestProperty("Referer", NET);
        if (address.startsWith("https://u.y.qq.com/") || address.startsWith("https://c.y.qq.com/")) {
            c.setRequestProperty("Origin", "https://y.qq.com");
            c.setRequestProperty("Referer", "https://y.qq.com/");
        }
        if (address.startsWith("https://dm.jfjt.cc/")) {
            c.setRequestProperty("Referer", "https://dm.jfjt.cc/");
        }
        if (address.startsWith("http://newlyric.kuwo.cn/")) {
            c.setRequestProperty("Referer", "http://www.kuwo.cn/");
        }
        return c;
    }

    static byte[] get(String address, int maxBytes) throws IOException {
        return read(open(address), maxBytes);
    }

    static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
    }

    static String post(String address, String body, boolean json) throws IOException {
        return post(address, body, json, null, 4000, 7000);
    }

    static String post(String address, String body, boolean json, String referer, int connectMs, int readMs) throws IOException {
        HttpURLConnection c = open(address, connectMs, readMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", json ? "application/json" : "application/x-www-form-urlencoded");
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        try {
            try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
            return new String(read(c, 4 * 1024 * 1024), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }

    static String redirectLocation(String address, int connectMs, int readMs) throws IOException {
        HttpURLConnection c = open(address, connectMs, readMs);
        c.setInstanceFollowRedirects(false);
        try {
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                return loc == null ? "" : loc.trim();
            }
            if (code == 200) {
                String body = new String(read(c, 64 * 1024), StandardCharsets.UTF_8).trim();
                if (body.startsWith("{")) {
                    try {
                        String u = new JSONObject(body).optString("url", "").trim();
                        if (u.startsWith("http")) return u;
                    } catch (JSONException ignored) {}
                }
            }
            return "";
        } finally { c.disconnect(); }
    }

    private static byte[] read(HttpURLConnection c, int maxBytes) throws IOException {
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (out.size() + count > maxBytes) throw new IOException("响应过大");
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally { c.disconnect(); }
    }

    static JSONObject request(String address) throws IOException, JSONException {
        return new JSONObject(new String(get(address, 4 * 1024 * 1024), StandardCharsets.UTF_8));
    }

    static JSONObject request(String address, int connectMs, int readMs) throws IOException, JSONException {
        return new JSONObject(new String(read(open(address, connectMs, readMs), 4 * 1024 * 1024), StandardCharsets.UTF_8));
    }

    static final class SearchPage {
        final List<Song> songs;
        final int total;
        final boolean hasMore;
        SearchPage(List<Song> songs, int total, boolean hasMore) {
            this.songs = songs;
            this.total = Math.max(total, songs.size());
            this.hasMore = hasMore;
        }
    }

    static List<Song> search(Source source, String term) throws IOException, JSONException {
        return searchPage(source, term, 0).songs;
    }

    static SearchPage searchPage(Source source, String term, int page) throws IOException, JSONException {
        SearchPage result = fetchPage(source, term, Math.max(0, page));
        if (page == 0) recent.put(source.name() + ":" + term, result.songs);
        return result;
    }

    private static SearchPage fetchPage(Source source, String term, int page) throws IOException, JSONException {
        String q = encode(term);
        if (source != Source.NETEASE && source != Source.KUWO) return Providers.searchPage(source, term, page);
        if (source == Source.KUWO) {
            int pageSize = 100;
            JSONObject data = request(KW + "search/searchMusicBykeyWord?vipver=1&client=kt&ft=music"
                + "&cluster=0&strategy=2012&encoding=utf8&rformat=json&mobi=1&issubtitle=1"
                + "&show_copyright_off=1&pn=" + page + "&rn=" + pageSize + "&all=" + q, 4500, 7500);
            int total = data.optInt("TOTAL", 0);
            JSONArray abslist = data.optJSONArray("abslist");
            List<Song> songs = abslist == null ? new ArrayList<>() : parse(abslist, source, false);
            int loaded = (page + 1) * pageSize;
            return new SearchPage(songs, total, abslist != null && abslist.length() > 0 && (total > 0 ? loaded < total : abslist.length() >= pageSize));
        }
        int pageSize = 100;
        JSONObject data = request(NET + "api/cloudsearch/pc?type=1&limit=" + pageSize + "&offset=" + (page * pageSize) + "&s=" + q, 4500, 7500);
        JSONObject result = data.getJSONObject("result");
        int total = result.optInt("songCount", 0);
        if (total == 0) return new SearchPage(new ArrayList<>(), 0, false);
        JSONArray rows = result.optJSONArray("songs");
        List<Song> songs = rows == null ? new ArrayList<>() : parse(rows, source, false);
        int loaded = (page + 1) * pageSize;
        return new SearchPage(songs, total, rows != null && rows.length() > 0 && (total > 0 ? loaded < total : rows.length() >= pageSize));
    }

    static List<Song> parse(JSONArray rows, Source source, boolean chart) {
        Set<Song> out = new LinkedHashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            try {
                JSONObject row = rows.getJSONObject(i);
                Song song;
                if (source == Source.KUWO) {
                    String cover = row.optString("web_albumpic_short", "");
                    if (!cover.isEmpty() && !cover.startsWith("http")) {
                        cover = "https://img2.kuwo.cn/star/albumcover/" + cover.replaceFirst("^120/", "500/");
                    }
                    JSONObject pay = row.optJSONObject("payInfo");
                    boolean restricted = pay != null && ("1111".equals(pay.optString("play")) ||
                        pay.optInt("cannotOnlinePlay") == 1);
                    String name = row.getString("SONGNAME").replace("&amp;", "&").replace("&nbsp;", " ").trim();
                    String artist = row.optString("ARTIST", "未知歌手").replace("&amp;", "&").replace("&nbsp;", " ").trim();
                    long heat = Math.max(row.optLong("PLAYCNT", 0), row.optLong("SCORE100", 0) * 1000L);
                    song = new Song(source, Long.toString(Long.parseLong(row.getString("MUSICRID").replace("MUSIC_", ""))),
                        name, artist, cover.replace("http://", "https://"), row.optInt("DURATION"), restricted, "", "", heat);
                } else {
                    int fee = row.optInt("fee");
                    if (chart && fee != 0 && fee != 8) continue;
                    JSONArray singers = row.optJSONArray("ar");
                    if (singers == null) singers = row.optJSONArray("artists");
                    StringJoiner artists = new StringJoiner(" / ");
                    if (singers != null) for (int j = 0; j < singers.length(); j++) {
                        String sn = singers.getJSONObject(j).optString("name", "").trim();
                        if (!sn.isEmpty()) artists.add(sn);
                    }
                    JSONObject album = row.optJSONObject("al");
                    if (album == null) album = row.optJSONObject("album");
                    String cover = album == null ? "" : album.optString("picUrl", "");
                    if (!cover.isEmpty()) cover = cover.replace("http://", "https://") + "?param=480y480";
                    JSONObject privilege = row.optJSONObject("privilege");
                    boolean restricted = privilege != null && privilege.optInt("pl", 1) <= 0;
                    // Netease pop is 0..100 (e.g. 100.0 for mega-hits).
                    long heat = Math.round(row.optDouble("pop", 0) * 10000.0);
                    song = new Song(source, Long.toString(row.getLong("id")), row.getString("name").trim(),
                        artists.length() > 0 ? artists.toString() : "未知歌手", cover,
                        row.optInt("dt", row.optInt("duration")) / 1000, restricted, "", "", heat);
                }
                if (!song.id.equals("0") && !song.name.trim().isEmpty()) out.add(song);
            } catch (JSONException | NumberFormatException ignored) { /* Skip malformed row. */ }
        }
        return new ArrayList<>(out);
    }

    static final class Unavailable extends IOException {
        Unavailable() { super("暂无可用音源，可搜索后切换其他来源"); }
    }

    static final class Media {
        final Song song;
        final String url, extension, mime;
        Media(Song song, String url, String extension, String mime) {
            this.song = song; this.url = url; this.extension = extension; this.mime = mime;
        }
    }

    private static String normalized(String text) {
        return java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT).replace('’', '\'').replace('–','-').replaceAll("[\\s\\p{Z}]+", "");
    }

    private static List<String> credits(String artist) {
        List<String> names = new ArrayList<>();
        for (String part : artist.split("(?i)\\s*(?:、|/|&|,|，|;|；|\\s+(?:feat\\.?|ft\\.)\\s+)\\s*")) {
            String key = normalized(part);
            if (!key.isEmpty()) names.add(key);
        }
        Collections.sort(names);
        return names;
    }

    static String normalizeForRank(String text) {
        return normalized(text);
    }

    static double popularityScore(Song song, int providerRank, String query) {
        String q = normalized(query);
        String name = normalized(song.name);
        String artist = normalized(song.artist);
        // Provider native rank decays smoothly (index 0 => ~100 pts, index 50 => ~40 pts).
        double score = 100.0 / (1.0 + providerRank * 0.035);
        // Strong real-data popularity bonuses (Kugou ownercount, Netease pop 0..100).
        if (song.source == Source.KUGOU && song.heat > 0) {
            score += Math.min(95.0, Math.log10(song.heat + 1.0) * 14.5);
        } else if (song.source == Source.NETEASE && song.heat > 0) {
            // heat = pop * 10000 => 100.0 -> 1,000,000 -> +80 pts
            score += Math.min(80.0, (song.heat / 10000.0) * 0.80);
        } else if (song.heat > 0) {
            score += Math.min(70.0, Math.log10(song.heat + 1.0) * 11.0);
        }
        // Relevance bonus when searching an artist or exact title.
        if (!q.isEmpty()) {
            if (name.equals(q)) score += 60.0;
            else if (name.startsWith(q)) score += 28.0;
            else if (name.contains(q)) score += 14.0;
            if (artist.equals(q)) score += 45.0;
            else if (artist.contains(q)) score += 22.0;
        }
        // Prefer studio/standard recordings over obscure Live/DJ/Remix unless user searched for them.
        if (!q.contains("live") && !q.contains("现场") && (name.contains("live") || name.contains("现场"))) score -= 12.0;
        if (!q.contains("dj") && (name.contains("dj") || name.contains("remix"))) score -= 10.0;
        if (!q.contains("伴奏") && !q.contains("instrumental") && (name.contains("伴奏") || name.contains("instrumental"))) score -= 18.0;
        if (!q.contains("翻唱") && name.contains("翻唱")) score -= 8.0;
        return score;
    }

    static boolean sameRecording(Song a, Song b) {
        if (a.seconds > 0 && b.seconds > 0 && Math.abs(a.seconds - b.seconds) > 6) return false;
        if (!normalized(a.name).equals(normalized(b.name))) return false;
        if (a.source == Source.IMPORT && a.artist.isEmpty()) return true;
        return !a.artist.isEmpty() && !"未知歌手".equals(a.artist) && credits(a.artist).equals(credits(b.artist));
    }

    static Media resolve(Song song) throws IOException {
        return resolve(song, false);
    }

    static Media resolve(Song song, boolean preferLossless) throws IOException {
        return resolve(song, preferLossless, Collections.emptySet());
    }

    private static Media alternative(Song song, Source source, boolean lossless, Set<String> excluded) throws Exception {
        String term = song.name;
        if (!song.artist.isEmpty() && !"未知歌手".equals(song.artist))
            term += " " + song.artist.split("[、/&;；,，]",2)[0].trim();
        Set<Song> tried = new HashSet<>();
        for (String query : new LinkedHashSet<>(Arrays.asList(term, song.name))) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            List<Song> rows = source == Source.YINYUEKU ? null : recent.get(source.name() + ":" + query);
            if (rows == null) rows = search(source, query);
            for (Song candidate : rows) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (!sameRecording(song, candidate) || !tried.add(candidate) || excluded.contains(candidate.key())) continue;
                if (candidate.equals(song) && candidate.signature.equals(song.signature)) continue;
                try { return direct(candidate, lossless); }
                catch (IOException | JSONException ignored) { /* Try another matching release. */ }
            }
        }
        return null;
    }

    // Give the selected release a head start, then race matching alternatives within one deadline.
    static Media resolve(Song song, boolean lossless, Set<String> excluded) throws IOException {
        CompletionService<Media> race = new ExecutorCompletionService<>(alternatives);
        List<Future<Media>> jobs = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(lossless ? 24 : 13);
        int received = 0;
        try {
            if (song.source != Source.IMPORT && !excluded.contains(song.key())) {
                jobs.add(race.submit(() -> direct(song, lossless)));
                Future<Media> first = race.poll(lossless ? 3500 : 650, TimeUnit.MILLISECONDS);
                if (first != null) {
                    received++;
                    try { return first.get(); } catch (ExecutionException ignored) { /* Start fallback now. */ }
                }
            }
            for (Source other : new Source[]{Source.KUWO, Source.NETEASE, Source.KUGOU, Source.QQ, Source.YINYUEKU}) {
                if (other == song.source && other != Source.YINYUEKU && !excluded.contains(song.key())) continue;
                jobs.add(race.submit(() -> alternative(song, other, lossless, excluded)));
            }
            while (received++ < jobs.size()) {
                long left = deadline - System.nanoTime();
                if (left <= 0) break;
                Future<Media> done = race.poll(left, TimeUnit.NANOSECONDS);
                if (done == null) break;
                try {
                    Media found = done.get();
                    if (found != null) return found;
                } catch (ExecutionException ignored) { /* Another provider may still succeed. */ }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } finally {
            for (Future<Media> task : jobs) task.cancel(true);
        }
        throw new Unavailable();
    }

    static Map<String,String> mediaHeaders(String address) throws IOException {
        Map<String,String> headers = new HashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        String host = new URL(address).getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".126.net") || host.endsWith(".163.com")) headers.put("Referer", NET);
        else if (host.endsWith(".qq.com") || host.endsWith(".qqmusic.qq.com")) headers.put("Referer", "https://y.qq.com/");
        else if (host.endsWith(".kuwo.cn")) headers.put("Referer", KW);
        else if (host.endsWith(".kugou.com")) headers.put("Referer", "https://www.kugou.com/");
        return headers;
    }

    static Media direct(Song song) throws IOException, JSONException {
        return direct(song, false);
    }

    static Media direct(Song song, boolean preferLossless) throws IOException, JSONException {
        switch (song.source) {
            case IMPORT: throw new Unavailable();
            case KUWO:
                return resolveKuwo(song, preferLossless);
            case NETEASE:
                return resolveNetease(song, preferLossless);
            default:
                return Providers.resolve(song, preferLossless);
        }
    }

    private static Media resolveKuwo(Song song, boolean preferLossless) throws IOException {
        String[] tiers = preferLossless
            ? new String[]{"2000kflac", "320kmp3", "128kmp3"}
            : new String[]{"320kmp3", "128kmp3", "2000kflac"};
        for (String br : tiers) {
            boolean wantFlac = "2000kflac".equals(br);
            for (String clientSource : KUWO_SOURCES) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                try {
                    JSONObject data = request("https://nmobi.kuwo.cn/mobi.s?f=web&type=convert_url_with_sign"
                        + "&br=" + br + "&rid=" + encode(song.id) + "&source=" + clientSource + "&user=0",
                        3500, 4500).optJSONObject("data");
                    if (data == null) continue;
                    String fmt = data.optString("format", "").toLowerCase(Locale.ROOT);
                    // Reject encrypted containers (mflac/mgg) that MediaPlayer cannot decode.
                    if (!fmt.isEmpty() && !(fmt.equals("mp3") || fmt.equals("flac") || fmt.equals("m4a")
                        || fmt.equals("ogg") || fmt.equals("wav") || fmt.equals("ape"))) continue;
                    if (wantFlac && !fmt.isEmpty() && !"flac".equals(fmt)) continue;
                    if (data.optInt("bitrate") <= 1 || data.optInt("duration", song.seconds) + 8 < song.seconds)
                        continue;
                    String rawUrl = data.optString("url", "");
                    if (rawUrl.isEmpty()) continue;
                    return verify(song, rawUrl);
                } catch (IOException | JSONException ignored) { /* Try next client source or tier. */ }
            }
        }
        // Desktop third-party fallbacks: nxinxz -> haitangw
        String[] fallbacks = {
            "http://music.nxinxz.com/kw.php?id=" + encode(song.id) + "&level=lossless&type=json",
            "https://musicapi.haitangw.net/music/kw.php?id=" + encode(song.id) + "&level=lossless&type=json"
        };
        for (String api : fallbacks) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try {
                JSONObject data = request(api, 3500, 5000).optJSONObject("data");
                if (data == null) continue;
                String rawUrl = data.optString("url", "");
                if (rawUrl.startsWith("http")) return verify(song, rawUrl);
            } catch (IOException | JSONException ignored) { /* Next fallback. */ }
        }
        throw new Unavailable();
    }

    private static Media resolveNetease(Song song, boolean preferLossless) throws IOException {
        // 1. Official 320k MP3 (fastest when streaming free tracks)
        if (!preferLossless) {
            Media official = neteaseOfficial(song);
            if (official != null) return official;
        }
        // 2. Desktop jfjt lossless parser (real FLAC / high-quality direct link)
        try {
            String body = post("https://dm.jfjt.cc/Song_V1",
                "url=" + encode(song.id) + "&level=jymaster&type=json",
                false, "https://dm.jfjt.cc/", 4000, 8000);
            JSONObject root = new JSONObject(body);
            if (root.optInt("status") == 200) {
                JSONObject d = root.optJSONObject("data");
                if (d != null) {
                    String rawUrl = d.optString("url", "");
                    if (rawUrl.startsWith("http")) return verify(song, rawUrl);
                }
            }
        } catch (IOException | JSONException ignored) { /* Fall through. */ }
        // 3. Official if we haven't tried it yet
        if (preferLossless) {
            Media official = neteaseOfficial(song);
            if (official != null) return official;
        }
        // 4. Desktop haitangw fallback (320k MP3)
        try {
            JSONObject root = request("https://musicapi.haitangw.net/music/wy.php?id="
                + encode(song.id) + "&level=jymaster&type=json", 3500, 5000);
            JSONObject d = root.optJSONObject("data");
            if (d != null) {
                String rawUrl = d.optString("url", "");
                if (rawUrl.startsWith("http")) return verify(song, rawUrl);
            }
        } catch (IOException | JSONException ignored) { /* Fall through. */ }
        throw new Unavailable();
    }

    private static Media neteaseOfficial(Song song) {
        try {
            JSONObject data = request(NET + "api/song/enhance/player/url?ids=%5B" + encode(song.id) + "%5D&br=320000",
                3500, 4500).getJSONArray("data").optJSONObject(0);
            if (data == null || !data.isNull("freeTrialInfo") || !song.id.equals(data.optString("id"))
                || data.isNull("url")) return null;
            return verify(song, data.optString("url"));
        } catch (IOException | JSONException ignored) { return null; }
    }

    static Media verify(Song song, String raw) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        String address = raw == null ? "" : raw.trim();
        if (!address.startsWith("http://") && !address.startsWith("https://")) throw new Unavailable();
        URL url = new URL(address);
        String host = url.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty() || url.getUserInfo() != null
            || "localhost".equals(host) || host.startsWith("127.") || host.startsWith("10.")
            || host.startsWith("192.168.") || host.equals("0.0.0.0")) {
            throw new Unavailable();
        }
        // Reject encrypted containers by extension before fetching.
        String path = url.getPath().toLowerCase(Locale.ROOT);
        if (path.endsWith(".mflac") || path.endsWith(".mgg") || path.endsWith(".qmc")
            || path.endsWith(".ncm") || path.endsWith(".kgm")) {
            throw new Unavailable();
        }
        HttpURLConnection c = open(address, 3500, 5000);
        mediaHeaders(address).forEach(c::setRequestProperty);
        c.setRequestProperty("Range", "bytes=0-63");
        try {
            int status = c.getResponseCode();
            if (status >= 400) throw new Unavailable();
            String range = c.getHeaderField("Content-Range");
            long length = status == 206 ? -1 : c.getContentLengthLong();
            if (range != null && range.matches(".*/[0-9]+")) {
                length = Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
            }
            try (DataInputStream in = new DataInputStream(c.getInputStream())) {
                byte[] head = new byte[12];
                in.readFully(head);
                if (length == 252992 || length == 208879 || (length >= 0 && length < 131072)) {
                    throw new Unavailable();
                }
                // Reject 30s VIP trial clips disguised as full tracks (e.g., 0.46 MB MP3 for a 263s song).
                String magic = new String(head, StandardCharsets.ISO_8859_1);
                if (length > 0 && song.seconds >= 60) {
                    long minExpected = magic.startsWith("fLaC") ? song.seconds * 20000L : song.seconds * 8000L;
                    if (length < minExpected) throw new Unavailable();
                }
                if (magic.startsWith("fLaC")) return new Media(song, address, "flac", "audio/flac");
                if (magic.startsWith("OggS")) return new Media(song, address, "ogg", "audio/ogg");
                if (magic.startsWith("ftyp", 4)) return new Media(song, address, "m4a", "audio/mp4");
                if (magic.startsWith("RIFF")) return new Media(song, address, "wav", "audio/wav");
                if (validMp3(head, length)) return new Media(song, address, "mp3", "audio/mpeg");
                throw new Unavailable();
            }
        } finally { c.disconnect(); }
    }

    static boolean validMp3(byte[] h, long size) {
        if (size == 252992 || size == 208879 || (size >= 0 && size < 131072) || h.length < 3) return false;
        return (h[0] == 'I' && h[1] == 'D' && h[2] == '3') || ((h[0] & 255) == 255 && (h[1] & 224) == 224);
    }
}
