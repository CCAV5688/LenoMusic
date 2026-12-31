package io.leno.music;

import org.json.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import static io.leno.music.Song.Source;
import static io.leno.music.Catalog.*;

/** Provider-specific request/response mappings from qq_core, kugou_core, yinyueku_core and thirdparty.leno. */
final class Providers {
    private static final String QQ = "https://u.y.qq.com/cgi-bin/musicu.fcg";
    private static final String INDEX_HTTPS = "https://yinyueku.cn/api.php";
    private static final String INDEX_HTTP = "http://yinyueku.cn/api.php";
    private static final String HYW_KEY = "6C1F-53W0-GRKI-EVFG";

    static List<Song> search(Source source, String term) throws IOException, JSONException {
        return searchPage(source, term, 0).songs;
    }

    static SearchPage searchPage(Source source, String term, int page) throws IOException, JSONException {
        switch (source) {
            case QQ: {
                int pageSize = 60;
                try {
                    JSONObject params = new JSONObject().put("query", term).put("page_num", page + 1)
                        .put("num_per_page", pageSize).put("grp", 1).put("highlight", 0).put("search_type", 0)
                        .put("searchid", Long.toString(ThreadLocalRandom.current().nextLong(1L << 54, 1L << 58)));
                    JSONObject body = qq("music.search.SearchCgiService", "DoSearchForQQMusicMobile", params, true);
                    JSONArray rows = body.getJSONObject("body").getJSONArray("item_song");
                    JSONObject meta = body.optJSONObject("meta");
                    int total = meta == null ? 0 : meta.optInt("sum", 0);
                    List<Song> songs = parse(rows, source);
                    if (!songs.isEmpty() || page > 0) {
                        int loaded = (page + 1) * pageSize;
                        return new SearchPage(songs, total, rows.length() > 0 && (total > 0 ? loaded < total : rows.length() >= pageSize));
                    }
                } catch (IOException | JSONException ignored) { /* Try fallback search below. */ }
                if (page > 0) return new SearchPage(new ArrayList<>(), 0, false);
                // Fallback 1: vkeys V2 search
                try {
                    JSONObject vk = request("https://api.vkeys.cn/v2/music/tencent?word=" + encode(term) + "&num=50", 3000, 4500);
                    if (vk.optInt("code") == 200) {
                        JSONArray arr = vk.optJSONArray("data");
                        if (arr != null && arr.length() > 0) {
                            List<Song> list = parseVkeysSearch(arr);
                            return new SearchPage(list, list.size(), false);
                        }
                    }
                } catch (IOException | JSONException ignored) { /* Fall through to smartbox. */ }
                // Fallback 2: public QQ smartbox
                JSONObject suggest = request("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key=" + encode(term));
                List<Song> list = parse(suggest.getJSONObject("data").getJSONObject("song").getJSONArray("itemlist"), source);
                return new SearchPage(list, list.size(), false);
            }

            case KUGOU: {
                int pageSize = 100;
                try {
                    JSONObject mobile = request("https://mobilecdn.kugou.com/api/v3/search/song?format=json"
                        + "&page=" + (page + 1) + "&pagesize=" + pageSize + "&showtype=1&keyword=" + encode(term), 4500, 7500);
                    JSONObject data = mobile.getJSONObject("data");
                    int total = data.optInt("total", 0);
                    JSONArray info = data.optJSONArray("info");
                    List<Song> rows = info == null ? new ArrayList<>() : parse(info, source);
                    if (!rows.isEmpty()) {
                        try {
                            JSONObject web = request("https://songsearch.kugou.com/song_search_v2?format=json&platform=WebFilter"
                                + "&page=" + (page + 1) + "&pagesize=" + pageSize + "&keyword=" + encode(term), 3000, 4500);
                            rows = mergeKugouCovers(rows, web.getJSONObject("data").getJSONArray("lists"));
                        } catch (IOException | JSONException ignored) { /* Cover fetched lazily if absent. */ }
                    }
                    int loaded = (page + 1) * pageSize;
                    return new SearchPage(rows, total, info != null && info.length() > 0 && (total > 0 ? loaded < total : info.length() >= pageSize));
                } catch (IOException | JSONException ignored) { /* Try web search below. */ }
                JSONObject web = request("https://songsearch.kugou.com/song_search_v2?format=json&platform=WebFilter"
                    + "&page=" + (page + 1) + "&pagesize=" + pageSize + "&keyword=" + encode(term), 4500, 7500);
                JSONObject data = web.getJSONObject("data");
                int total = data.optInt("total", 0);
                JSONArray lists = data.optJSONArray("lists");
                List<Song> rows = lists == null ? new ArrayList<>() : parse(lists, source);
                int loaded = (page + 1) * pageSize;
                return new SearchPage(rows, total, lists != null && lists.length() > 0 && (total > 0 ? loaded < total : lists.length() >= pageSize));
            }

            case YINYUEKU: {
                int pageSize = 30;
                String payload = "types=search&count=" + pageSize + "&pages=" + (page + 1) + "&name=" + encode(term);
                JSONArray arr;
                try {
                    arr = new JSONArray(post(INDEX_HTTPS, payload, false, null, 3500, 6500));
                } catch (IOException | JSONException e) {
                    arr = new JSONArray(post(INDEX_HTTP, payload, false, null, 3500, 6500));
                }
                List<Song> list = parse(arr, source);
                return new SearchPage(list, 0, arr.length() >= pageSize);
            }

            default:
                throw new IllegalArgumentException(source.name());
        }
    }

    private static List<Song> mergeKugouCovers(List<Song> songs, JSONArray lists) {
        Map<String, String> covers = new HashMap<>();
        for (int i = 0; i < lists.length(); i++) {
            JSONObject s = lists.optJSONObject(i);
            if (s == null) continue;
            String img = s.optString("Image", s.optString("AlbumImage", "")).replace("{size}", "480").replaceFirst("^http:", "https:");
            if (!img.contains("imge.kugou.com/stdmusic")) continue;
            for (String k : new String[]{"FileHash", "HQFileHash", "SQFileHash", "ResFileHash"}) {
                String h = s.optString(k, "").toUpperCase(Locale.ROOT);
                if (!h.isEmpty()) covers.put(h, img);
            }
        }
        if (covers.isEmpty()) return songs;
        List<Song> updated = new ArrayList<>(songs.size());
        for (Song song : songs) {
            if (song.cover.isEmpty()) {
                String c = covers.get(song.id.toUpperCase(Locale.ROOT));
                if (c != null) {
                    updated.add(new Song(song.source, song.id, song.name, song.artist, c, song.seconds, song.restricted, song.provider, song.signature));
                    continue;
                }
            }
            updated.add(song);
        }
        return updated;
    }

    private static List<Song> parseVkeysSearch(JSONArray arr) {
        Set<Song> out = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            String mid = s.optString("mid", "");
            if (!mid.matches("[a-zA-Z0-9_-]{1,100}")) continue;
            String name = clean(s.optString("song", ""));
            if (name.isEmpty()) continue;
            String artist = artists(s.optJSONArray("singer_list"), clean(s.optString("singer", "未知歌手")));
            String cover = s.optString("cover", "").replaceFirst("^http:", "https:");
            int seconds = parseChineseDuration(s.optString("interval", ""));
            boolean restricted = !"免费".equals(s.optString("pay", ""));
            out.add(new Song(Source.QQ, mid, name, artist, cover, seconds, restricted, "", ""));
        }
        return new ArrayList<>(out);
    }

    private static int parseChineseDuration(String text) {
        String t = text.trim();
        int m = t.indexOf('分');
        if (m >= 0) {
            try {
                int mins = Integer.parseInt(t.substring(0, m).trim());
                String sec = t.substring(m + 1).replace("秒", "").trim();
                return mins * 60 + (sec.isEmpty() ? 0 : Integer.parseInt(sec));
            } catch (NumberFormatException ignored) { return 0; }
        }
        int c = t.indexOf(':');
        if (c >= 0) {
            try {
                return Integer.parseInt(t.substring(0, c).trim()) * 60 + Integer.parseInt(t.substring(c + 1).trim());
            } catch (NumberFormatException ignored) { return 0; }
        }
        return 0;
    }

    private static JSONObject qq(String module, String method, JSONObject params, boolean search)
            throws JSONException, IOException {
        JSONObject comm = new JSONObject().put("ct", search ? 11 : 19).put("cv", 13020508).put("v", 13020508)
            .put("format", "json").put("tmeAppID", "qqmusic");
        if (search) comm.put("QIMEI36", "6c9d3cd110abca9b16311cee10001e717614")
            .put("inCharset", "-utf-8").put("outCharset", "-utf-8").put("uid", "3931641530");
        String key = search ? module + "." + method : "req";
        JSONObject rpc = new JSONObject().put("module", module).put("method", method).put("param", params);
        String payload = new JSONObject().put("comm", comm).put(key, rpc).toString();
        return new JSONObject(post(QQ, payload, true)).getJSONObject(key).getJSONObject("data");
    }

    private static String artists(JSONArray array, String fallback) {
        if (array == null) return fallback;
        StringJoiner names = new StringJoiner(" / ");
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            String name = obj == null ? array.optString(i) : obj.optString("name");
            if (!name.isEmpty()) names.add(name);
        }
        return names.length() == 0 ? fallback : names.toString();
    }

    private static String clean(String text) {
        return text.replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&nbsp;", " ").replace('\u00a0', ' ').trim();
    }

    static List<Song> parse(JSONArray rows, Source source) {
        Set<Song> out = new LinkedHashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = "", name = "", artist = "", cover = "", provider = "", signature = "";
            boolean restricted = false;
            int seconds = 0;
            long heat = 0;
            switch (source) {
                case KUGOU: {
                    // Pick the highest free tier hash (exact logic from kugou_core.leno), preserving case.
                    String h128 = row.optString("hash", row.optString("FileHash", ""));
                    String h320 = row.optString("320hash", row.optString("HQFileHash", ""));
                    String hsq = row.optString("sqhash", row.optString("SQFileHash", ""));
                    boolean freeSq = !hsq.isEmpty() && row.optInt("pay_type_sq", 1) == 0
                        && row.optInt("price_sq", 0) == 0 && row.optInt("sqprivilege", 0) == 0 && row.optInt("sqfilesize", 1) > 0;
                    boolean free320 = !h320.isEmpty() && row.optInt("pay_type_320", 1) == 0
                        && row.optInt("price_320", 0) == 0 && row.optInt("320privilege", 0) == 0 && row.optInt("320filesize", 1) > 0;
                    boolean free128 = !h128.isEmpty() && row.optInt("pay_type", row.optInt("PayType", 0)) == 0
                        && row.optInt("price", 0) == 0 && row.optInt("privilege", 0) == 0;
                    if (freeSq) id = hsq;
                    else if (free320) id = h320;
                    else if (free128) id = h128;
                    else id = !hsq.isEmpty() ? hsq : (!h320.isEmpty() ? h320 : h128);
                    if (!id.matches("[A-Fa-f0-9]{32}")) continue;
                    name = row.optString("SongName", row.optString("songname"));
                    artist = row.optString("SingerName", row.optString("singername")).replace("、", " / ");
                    cover = row.optString("Image", row.optString("AlbumImage")).replace("{size}", "480");
                    seconds = row.optInt("Duration", row.optInt("duration"));
                    restricted = !(freeSq || free320 || free128);
                    heat = row.optLong("ownercount", 0);
                    break;
                }
                case QQ: {
                    id = row.optString("mid");
                    name = row.optString("title", row.optString("name"));
                    artist = artists(row.optJSONArray("singer"), row.optString("singer", "未知歌手"));
                    seconds = row.optInt("interval");
                    JSONObject album = row.optJSONObject("album"), pay = row.optJSONObject("pay");
                    String mid = album == null ? row.optString("albummid") : album.optString("mid");
                    if (!mid.isEmpty()) cover = "https://y.gtimg.cn/music/photo_new/T002R500x500M000" + mid + ".jpg";
                    restricted = pay != null && (pay.optInt("pay_play") != 0 || pay.optInt("pay_down") != 0);
                    break;
                }
                case YINYUEKU: {
                    id = row.optString("id");
                    provider = row.optString("source");
                    signature = row.optString("sign");
                    if (!provider.matches("[a-zA-Z0-9_-]+") || signature.isEmpty()) continue;
                    name = row.optString("name");
                    artist = artists(row.optJSONArray("artist"), "未知歌手");
                    String pic = row.optString("pic_id");
                    if (!pic.isEmpty()) cover = INDEX_HTTPS + "?types=pic&id=" + encode(pic) + "&source=" + provider
                        + "&song=" + id + "&sign=" + encode(signature);
                    break;
                }
                default:
                    throw new IllegalArgumentException(source.name());
            }
            if (!id.matches("[a-zA-Z0-9_-]{1,100}") || name.trim().isEmpty()) continue;
            out.add(new Song(source, id, clean(name), clean(artist), cover.replaceFirst("^http:", "https:"),
                seconds, restricted, provider, signature, heat));
        }
        return new ArrayList<>(out);
    }

    static String coverUrl(Song song) throws IOException {
        if (song.source == Source.KUGOU && song.cover.isEmpty()) {
            try {
                JSONObject info = request("https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=" + encode(song.id), 2500, 3500);
                String img = info.optString("album_img", "").replace("{size}", "480").replaceFirst("^http:", "https:");
                if (img.contains("imge.kugou.com/stdmusic")) return img;
            } catch (IOException | JSONException ignored) {}
            throw new IOException("封面暂不可用");
        }
        if (song.source != Source.YINYUEKU) return song.cover;
        try {
            String body = song.cover.substring(song.cover.indexOf('?') + 1);
            String raw;
            try { raw = post(INDEX_HTTPS, body, false, null, 3000, 5000); }
            catch (IOException e) { raw = post(INDEX_HTTP, body, false, null, 3000, 5000); }
            String url = new JSONObject(raw).getString("url").replaceFirst("^http:", "https:");
            if (url.startsWith("https://")) return url.split("[?]", 2)[0] + "?param=480y480";
        } catch (JSONException e) { throw new IOException(e); }
        throw new IOException("封面暂不可用");
    }

    static String indexUrl(Song song) throws IOException, JSONException {
        String body = "types=url&source=" + encode(song.provider) + "&id=" + encode(song.id) + "&sign=" + encode(song.signature);
        String result;
        try { result = post(INDEX_HTTPS, body, false, null, 3500, 6500).trim(); }
        catch (IOException e) { result = post(INDEX_HTTP, body, false, null, 3500, 6500).trim(); }
        return result.startsWith("http") ? result : new JSONObject(result).optString("url");
    }

    static Media resolve(Song song) throws IOException, JSONException {
        return resolve(song, false);
    }

    static Media resolve(Song song, boolean preferLossless) throws IOException, JSONException {
        switch (song.source) {
            case KUGOU: {
                // 1. Official trackercdn (exact protocol from kugou_core.leno)
                byte[] digest;
                try { digest = MessageDigest.getInstance("MD5").digest((song.id + "kgcloudv2").getBytes("UTF-8")); }
                catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
                StringBuilder key = new StringBuilder();
                for (byte b : digest) key.append(String.format(Locale.ROOT, "%02x", b & 255));
                try {
                    JSONObject info = request("https://trackercdn.kugou.com/i/v2/?cdnBackup=1&behavior=download&pid=1"
                        + "&cmd=21&appid=1001&hash=" + song.id + "&key=" + key, 3500, 4500);
                    if (info.optInt("status") == 1 && info.optInt("timeLength", song.seconds) + 8 >= song.seconds) {
                        JSONArray cdns = info.optJSONArray("mp3Url");
                        if (cdns != null) for (int i = 0; i < Math.min(3, cdns.length()); i++) {
                            try { return verify(song, cdns.getString(i)); }
                            catch (IOException ignored) { /* Next CDN. */ }
                        }
                    }
                } catch (IOException | JSONException ignored) { /* Fall through to desktop thirdparty. */ }
                // 2. Desktop baka meting fallback (short timeout so dead server never stalls playback)
                for (String br : new String[]{"999000", "2000"}) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    try {
                        String loc = redirectLocation("https://api.baka.plus/meting/?server=kugou&type=url&id="
                            + encode(song.id) + "&br=" + br, 1200, 1600);
                        if (!loc.isEmpty()) return verify(song, loc);
                    } catch (IOException ignored) { /* Fall through. */ }
                }
                // 3. Desktop HYW fallback
                try {
                    JSONObject hyw = request("http://103.79.184.97/api/music/url?source=kg&songId="
                        + encode(song.id) + "&quality=flac&key=" + HYW_KEY, 1200, 1800);
                    if (hyw.optInt("code") == 200) {
                        JSONObject d = hyw.optJSONObject("data");
                        if (d != null && d.optString("url").startsWith("http")) return verify(song, d.getString("url"));
                    }
                } catch (IOException | JSONException ignored) { /* Fall through. */ }
                break;
            }
            case QQ: {
                // 1. Official vkey (free tracks resolve in ~0.1s)
                String[] tiers = preferLossless ? new String[]{"F000", "M800", "M500", "C400"} : new String[]{"M800", "M500", "C400", "F000"};
                for (String tier : tiers) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    try {
                        String ext = "F000".equals(tier) ? ".flac" : ("C400".equals(tier) ? ".m4a" : ".mp3");
                        JSONObject params = new JSONObject().put("guid", "1000000000").put("uin", "0")
                            .put("songmid", new JSONArray().put(song.id)).put("songtype", new JSONArray().put(0))
                            .put("platform", "20").put("loginflag", 1)
                            .put("filename", new JSONArray().put(tier + song.id + ext));
                        JSONObject data = qq("music.vkey.GetVkey", "UrlGetVkey", params, false);
                        String purl = data.getJSONArray("midurlinfo").getJSONObject(0).optString("purl");
                        if (purl.isEmpty()) continue;
                        JSONArray servers = data.getJSONArray("sip");
                        for (int j = 0; j < Math.min(servers.length(), 2); j++) {
                            try { return verify(song, servers.getString(j) + purl); }
                            catch (IOException ignored) { /* Backup host. */ }
                        }
                    } catch (IOException | JSONException ignored) { /* Try next tier. */ }
                }
                // 2. Desktop vkeys V2 choose (strict mid check, rejects "音乐试听")
                try {
                    String word = song.name + (song.artist.isEmpty() ? "" : " " + song.artist);
                    JSONObject vk = request("https://api.vkeys.cn/v2/music/tencent?word=" + encode(word)
                        + "&choose=1&quality=10", 1200, 1800);
                    if (vk.optInt("code") == 200) {
                        JSONObject d = vk.optJSONObject("data");
                        if (d != null && song.id.equals(d.optString("mid"))
                            && !"音乐试听".equals(d.optString("quality"))
                            && d.optString("url").startsWith("http")) {
                            return verify(song, d.getString("url"));
                        }
                    }
                } catch (IOException | JSONException ignored) { /* Fall through. */ }
                // 3. Desktop baka meting fallback
                try {
                    String loc = redirectLocation("https://api.baka.plus/meting/?server=tencent&type=url&id="
                        + encode(song.id) + "&br=999000", 1200, 1600);
                    if (!loc.isEmpty()) return verify(song, loc);
                } catch (IOException ignored) { /* Fall through. */ }
                // 4. Desktop QQ direct FLAC aggregator
                try {
                    JSONObject qd = request("http://music.xn--q35am7h.site/?api=get_song_with_source&id="
                        + encode(song.id) + "&source=" + encode("QQ音乐"), 1200, 1800);
                    JSONArray arr = qd.optJSONArray("data");
                    if (arr != null) for (int i = 0; i < arr.length(); i++) {
                        JSONObject it = arr.optJSONObject(i);
                        if (it != null && it.optString("url").startsWith("http")) {
                            try { return verify(song, it.getString("url")); }
                            catch (IOException ignored) {}
                        }
                    }
                } catch (IOException | JSONException ignored) { /* Fall through. */ }
                break;
            }
            case YINYUEKU:
                return verify(song, indexUrl(song));
            default:
                throw new IllegalArgumentException(song.source.name());
        }
        throw new Unavailable();
    }
}
