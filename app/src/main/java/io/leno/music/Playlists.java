package io.leno.music;

import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import org.json.*;
import static io.leno.music.Song.Source;

/** Mobile adaptation of playlist_link.leno and import_list.leno. Keep the provider order. */
final class Playlists {
    final String title;
    final List<Song> songs;
    final int expected;
    static final int MAX_BYTES=8*1024*1024;
    private static final Pattern LINK=Pattern.compile("https?://[^\\s，。！）)<>《》]+",Pattern.CASE_INSENSITIVE);

    Playlists(String name, Collection<Song> items,int total) throws IOException {
        title=name.trim().isEmpty()?"导入的歌单":name.trim();
        songs=new ArrayList<>(new LinkedHashSet<>(items));
        expected=Math.max(items.size(),total);
        if (songs.isEmpty()) throw new IOException("未读到歌曲，请检查歌单是否公开，或改用清单文件");
    }

    static String readFile(InputStream in) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] bytes=new byte[8192];
        for (int n;(n=in.read(bytes))!=-1;) {
            if (out.size()+n>MAX_BYTES) throw new IOException("清单过大，请分成小于 8 MB 的文件");
            out.write(bytes,0,n);
        }
        byte[] data=out.toByteArray();
        if (data.length>1 && ((data[0]==-1 && data[1]==-2)||(data[0]==-2 && data[1]==-1)))
            return new String(data,StandardCharsets.UTF_16);
        String text=new String(data,StandardCharsets.UTF_8);
        if (text.indexOf('\uFFFD')>=0) text=new String(data,Charset.forName("GB18030"));
        if (text.indexOf(0)>=0) throw new IOException("请选择文本格式的歌单文件");
        return text.replace("\uFEFF","");
    }

    private static String first(String text,String regex) {
        Matcher m=Pattern.compile(regex,Pattern.CASE_INSENSITIVE).matcher(text);
        return m.find()?m.group(1):"";
    }
    private static boolean domain(String host,String suffix) {
        return host.equals(suffix)||host.endsWith("."+suffix);
    }

    static Playlists from(String input,String fileName) throws Exception {
        String text=input.trim().replace("\uFEFF","");
        Matcher links=LINK.matcher(text);
        if (fileName==null && !text.contains("#EXTINF") && !text.startsWith("{") &&
            !text.startsWith("[") && !text.matches("(?is)^[^\\r\\n]*(?:track name|歌名|歌曲名称)[,;\\t].*") && links.find()) {
            String url=links.group().replace("&amp;","&").replaceFirst("^http:","https:");
            for (int hop=0;hop<5;hop++) {
                URL u=new URL(url);
                String host=u.getHost().toLowerCase(Locale.ROOT);
                if (!"https".equals(u.getProtocol()) || u.getUserInfo()!=null || u.getPort()!=-1) break;
                String id;
                if (domain(host,"y.qq.com")) {
                    id=first(url,"(?:/playlist/|[?&](?:disstid|id|tid)=)(\\d+)");
                    if (!id.isEmpty()) return qq(id);
                } else if (domain(host,"music.163.com") || domain(host,"163cn.tv")) {
                    id=first(url,"(?:/playlist/|[?&]id=)(\\d+)");
                    if (!id.isEmpty()) return netease(id);
                } else if (domain(host,"kugou.com")) {
                    id=first(url,"(?:/special/single/|/plist/list/|[?&]specialid=)(\\d+)");
                    if (!id.isEmpty()) return paged(id,false);
                    if (url.contains("/songlist/gcid_") || host.equals("m.kugou.com") || host.equals("t1.kugou.com")) {
                        String[] resolved = resolveKugouGcid(url);
                        if (!resolved[0].isEmpty()) return paged(resolved[0], false, resolved[1]);
                    }
                } else if (domain(host,"kuwo.cn")) {
                    id=first(url,"(?:/playlist_detail/|/playlist/|[?&]pid=)(\\d+)");
                    if (!id.isEmpty()) return paged(id,true);
                } else if(host.equals("music.apple.com")) {
                    String market=first(url,"apple\\.com/([a-z]{2})/");
                    id=first(url,"/(pl\\.[a-zA-Z0-9_-]+)");
                    if(!market.isEmpty() && !id.isEmpty())return apple(market,id);
                    break;
                } else if(domain(host,"youtube.com") || host.equals("youtu.be")) {
                    id=first(url,"[?&]list=([a-zA-Z0-9_-]+)");
                    if(!id.isEmpty())return youtube(id);
                    break;
                } else if (host.equals("open.spotify.com")) {
                    id=first(url,"/playlist/([A-Za-z0-9]+)");
                    if (!id.isEmpty()) return spotify(id);
                    break;
                } else break;
                String next=Catalog.redirectLocation(url,4000,6500);
                if (next.isEmpty()) break;
                url=new URL(u,next).toString().replaceFirst("^http:","https:");
            }
            throw new IOException("无法解析这个分享链接，请粘贴曲目清单或选择平台导出的文件");
        }
        return text(text,fileName==null?"导入的歌单":fileName.replaceFirst("\\.[^.]*$",""));
    }

    private static JSONObject get(String url) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        return new JSONObject(new String(Catalog.get(url,MAX_BYTES),StandardCharsets.UTF_8));
    }

    private static Playlists qq(String id) throws Exception {
        JSONObject root=get("https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1"
            +"&onlysong=0&disstid="+id+"&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq.json");
        JSONObject cd=root.getJSONArray("cdlist").getJSONObject(0);
        JSONArray songs=cd.getJSONArray("songlist");
        List<Song> list=new ArrayList<>();
        for(int i=0;i<songs.length();i++){
            JSONObject item=songs.optJSONObject(i);
            if (item==null) continue;
            String mid=item.optString("songmid"),name=clean(item.optString("songname"));
            String album=item.optString("albummid");
            String cover=album.isEmpty()?"":"https://y.gtimg.cn/music/photo_new/T002R500x500M000"+album+".jpg";
            String artist=artists(item.optJSONArray("singer"));
            if (name.isEmpty()) continue;
            if (mid.isEmpty()) list.add(imported(name,artist,item.optInt("interval")));
            else list.add(new Song(Source.QQ,mid,name,artist,cover,item.optInt("interval"),false,"",""));
        }
        return new Playlists(clean(cd.optString("dissname")),list,cd.optInt("songnum",songs.length()));
    }

    private static String clean(String s) {
        return s.replace("&amp;","&").replace("&#39;","'").replace("&quot;","\"").trim();
    }
    private static String artists(JSONArray singers) {
        StringJoiner names=new StringJoiner(" / ");
        if (singers!=null) for (int i=0;i<singers.length();i++) {
            JSONObject row=singers.optJSONObject(i);
            String name=row==null?singers.optString(i):row.optString("name");
            if (!name.isEmpty()) names.add(clean(name));
        }
        return names.toString();
    }

    private static String[] resolveKugouGcid(String url) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        // Force mobile page so Kugou serves SSR HTML containing "specialid": <num> and playlist title.
        String target = url.replaceFirst("://www\\.kugou\\.com/", "://m.kugou.com/");
        java.net.HttpURLConnection c = Catalog.open(target, 5000, 8000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/125.0 Mobile Safari/537.36");
        c.setRequestProperty("Referer", "https://m.kugou.com/");
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1; ) {
                if (out.size() + n > 2 * 1024 * 1024) break;
                out.write(buf, 0, n);
            }
            String html = new String(out.toByteArray(), StandardCharsets.UTF_8);
            String sid = first(html, "\"specialid\"\\s*:\\s*\"?(\\d+)\"?");
            if (sid.isEmpty()) sid = first(html, "specialid=(\\d+)");
            String title = "";
            int li = html.indexOf("\"listinfo\":{");
            if (li >= 0) {
                String slice = html.substring(li, Math.min(html.length(), li + 1000));
                String rawName = first(slice, "\"name\"\\s*:\\s*\"([^\"]+)\"");
                if (!rawName.isEmpty()) {
                    try { title = new JSONObject("{\"t\":\"" + rawName + "\"}").getString("t"); }
                    catch (JSONException ignored) { title = rawName; }
                }
            }
            return new String[]{sid, title};
        } finally { c.disconnect(); }
    }

    static Playlists netease(String id) throws Exception {
        // Prefer v6 detail API (returns full trackIds for 100+ song UGC playlists where v1 truncates to 10).
        JSONObject data = null;
        try {
            JSONObject v6 = get(Catalog.NET + "api/v6/playlist/detail?id=" + id + "&n=1000");
            if (v6.optInt("code") == 200) data = v6.optJSONObject("playlist");
        } catch (Exception ignored) { /* Fall back to v1 below. */ }
        if (data == null) {
            JSONObject v1 = get(Catalog.NET + "api/playlist/detail?id=" + id);
            data = v1.getJSONObject("result");
        }
        JSONArray rows=data.optJSONArray("tracks");
        Map<String,Song> available=new LinkedHashMap<>();
        if (rows!=null) for (Song song:Catalog.parse(rows,Source.NETEASE,false)) available.put(song.id,song);
        JSONArray ids=data.optJSONArray("trackIds");
        List<Song> songs=new ArrayList<>();
        if (ids!=null && ids.length()>0) {
            for (int start=0;start<ids.length();start+=100) {
                JSONArray missing=new JSONArray();
                List<String> order=new ArrayList<>();
                for(int i=start;i<Math.min(start+100,ids.length());i++){
                    JSONObject item=ids.optJSONObject(i);
                    if (item==null || !item.has("id")) continue;
                    String key=item.getString("id");
                    order.add(key);
                    if (!available.containsKey(key)) missing.put(new JSONObject().put("id",item.getLong("id")));
                }
                if (missing.length()>0) {
                    JSONObject detail=get(Catalog.NET+"api/v3/song/detail?c="+Catalog.encode(missing.toString()));
                    for(Song song:Catalog.parse(detail.getJSONArray("songs"),Source.NETEASE,false)) available.put(song.id,song);
                }
                for(String key:order) if(available.containsKey(key)) songs.add(available.get(key));
            }
        } else songs.addAll(available.values());
        return new Playlists(data.optString("name"),songs,data.optInt("trackCount",songs.size()));
    }

    private static Playlists paged(String id,boolean kuwo) throws Exception {
        return paged(id, kuwo, "");
    }

    private static Playlists paged(String id,boolean kuwo,String titleHint) throws Exception {
        String name=!titleHint.isEmpty()?titleHint:(kuwo?"酷我歌单":"酷狗歌单");
        if (!kuwo && titleHint.isEmpty()) {
            try {
                JSONObject info = get("https://mobilecdn.kugou.com/api/v3/special/info?specialid=" + id).optJSONObject("data");
                if (info != null) {
                    String sn = clean(info.optString("specialname", ""));
                    if (!sn.isEmpty()) name = sn;
                }
            } catch (Exception ignored) { /* Title lookup is best-effort. */ }
        }
        Set<Song> songs=new LinkedHashSet<>();
        int total=0,seen=0;
        for(int page=0;page<100;page++){
            String url=kuwo?"https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid="+id+"&pn="+page
                +"&rn=100&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=1&newver=1"
                :"https://mobiles.kugou.com/api/v3/special/song?specialid="+id+"&page="+(page+1)+"&pagesize=100";
            JSONObject data=get(url);
            if(!kuwo) data=data.getJSONObject("data");
            name=data.optString(kuwo?"title":"specialname",name);
            total=data.optInt("total");
            JSONArray rows=data.getJSONArray(kuwo?"musiclist":"info");
            int before=songs.size();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row==null) continue;
                if (kuwo) {
                    String title=clean(row.optString("name"));
                    if (title.isEmpty() || row.optLong("id")<=0) continue;
                    songs.add(new Song(Source.KUWO,row.optLong("id"),title,clean(row.optString("artist")),
                        row.optString("albumpic").replaceFirst("^http:","https:").replace("/120/","/500/"),row.optInt("duration"),false));
                } else {
                    String[] pair=row.optString("filename").split(" - ",2);
                    String hash=row.optString("hash");
                    if (hash.isEmpty() || pair[0].isEmpty()) continue;
                    songs.add(new Song(Source.KUGOU,hash,pair[pair.length-1],pair.length==2?pair[0]:"",
                        "",row.optInt("duration"),false,"",""));
                }
            }
            seen+=rows.length();
            if (before==songs.size() || (total>0?seen>=total:rows.length()<100)) break;
        }
        return new Playlists(name,songs,total);
    }

    private static Playlists apple(String market,String id) throws Exception {
        String page=new String(Catalog.get("https://music.apple.com/"+market+"/playlist/a/"+id,MAX_BYTES),StandardCharsets.UTF_8);
        String json=first(page,"(?s)<script[^>]*id=\"serialized-server-data\"[^>]*>(.*?)</script>");
        JSONArray sections=new JSONObject(json).getJSONArray("data").getJSONObject(0)
            .getJSONObject("data").getJSONArray("sections");
        String title="Apple Music";
        List<Song> songs=new ArrayList<>();
        for(int i=0;i<sections.length();i++) {
            JSONObject section=sections.getJSONObject(i);
            String key=section.optString("id");
            JSONArray items=section.optJSONArray("items");
            if(items==null || items.length()==0 || !key.contains(id))continue;
            if(key.startsWith("playlist-detail-header"))title=items.getJSONObject(0).optString("title",title);
            if(!key.startsWith("track-list - "))continue;
            for(int j=0;j<items.length();j++) {
                JSONObject item=items.getJSONObject(j);
                if(!item.optString("title").isEmpty())songs.add(imported(item.getString("title"),
                    item.optString("artistName",""),item.optInt("duration")/1000));
            }
        }
        return new Playlists(title,songs,songs.size());
    }

    private static Playlists youtube(String id) throws Exception {
        String html=new String(Catalog.get("https://www.youtube.com/playlist?list="+id,MAX_BYTES),StandardCharsets.UTF_8);
        String marker="var ytInitialData = ";
        int start=html.indexOf(marker);
        if(start<0)throw new IOException("未找到公开的 YouTube 歌单，请改用文件导入");
        JSONObject root=(JSONObject)new JSONTokener(html.substring(start+marker.length())).nextValue();
        String title=root.getJSONObject("metadata").getJSONObject("playlistMetadataRenderer").optString("title");
        JSONArray items=root.getJSONObject("contents").getJSONObject("twoColumnBrowseResultsRenderer")
            .getJSONArray("tabs").getJSONObject(0).getJSONObject("tabRenderer").getJSONObject("content")
            .getJSONObject("sectionListRenderer").getJSONArray("contents").getJSONObject(0)
            .getJSONObject("itemSectionRenderer").getJSONArray("contents");
        JSONObject old=items.getJSONObject(0).optJSONObject("playlistVideoListRenderer");
        if(old!=null)items=old.getJSONArray("contents");
        List<Song> tracks=new ArrayList<>();
        for(int i=0;i<items.length();i++) {
            JSONObject row=items.getJSONObject(i);
            String name,artist="";
            if(row.has("lockupViewModel")) {
                JSONObject data=row.getJSONObject("lockupViewModel").getJSONObject("metadata")
                    .getJSONObject("lockupMetadataViewModel");
                name=data.getJSONObject("title").optString("content");
                try {
                    artist=data.getJSONObject("metadata").getJSONObject("contentMetadataViewModel")
                        .getJSONArray("metadataRows").getJSONObject(0).getJSONArray("metadataParts")
                        .getJSONObject(0).getJSONObject("text").getString("content");
                } catch(JSONException ignored) { /* A video may have no visible uploader. */ }
            } else if(row.has("playlistVideoRenderer")) {
                JSONObject data=row.getJSONObject("playlistVideoRenderer");
                if(!data.optBoolean("isPlayable",true))continue;
                name=data.getJSONObject("title").getJSONArray("runs").getJSONObject(0).getString("text");
                if(data.has("shortBylineText")) artist=data.getJSONObject("shortBylineText")
                    .getJSONArray("runs").getJSONObject(0).optString("text");
            } else continue;
            name=name.replaceFirst("(?i)\\s*[\\[(](?:official (?:music )?video|video oficial|official audio)[\\])]\\s*$","");
            if(!name.isEmpty())tracks.add(imported(name,artist.replaceFirst(" - Topic$",""),0));
        }
        return new Playlists(title,tracks,tracks.size());
    }

    private static Playlists spotify(String id) throws Exception {
        String page=new String(Catalog.get("https://open.spotify.com/embed/playlist/"+id,MAX_BYTES),StandardCharsets.UTF_8);
        String json=first(page,"(?s)<script[^>]+id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>");
        JSONObject entity=new JSONObject(json).getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("state").getJSONObject("data").getJSONObject("entity");
        JSONArray tracks=entity.getJSONArray("trackList");
        List<Song> songs=new ArrayList<>();
        for(int i=0;i<tracks.length();i++) {
            JSONObject item=tracks.getJSONObject(i);
            if (!item.optString("title").isEmpty()) songs.add(imported(item.getString("title"),
                item.optString("subtitle"),item.optInt("duration")/1000));
        }
        return new Playlists(entity.optString("title","Spotify 歌单"),songs,entity.optInt("totalCount",tracks.length()));
    }

    private static Song imported(String name,String artist,int seconds) {
        String key=UUID.nameUUIDFromBytes((name.trim()+"\n"+artist.trim()).getBytes(StandardCharsets.UTF_8)).toString();
        return new Song(Source.IMPORT,key,clean(name),clean(artist),"",seconds,false,"","");
    }

    private static List<String> columns(String line,char sep) {
        List<String> cells=new ArrayList<>();
        StringBuilder cell=new StringBuilder();
        boolean quoted=false;
        for(int i=0;i<line.length();i++) {
            char c=line.charAt(i);
            if(c=='"') {
                if(quoted && i+1<line.length() && line.charAt(i+1)=='"') { cell.append(c); i++; }
                else quoted=!quoted;
            } else if (c==sep && !quoted) { cells.add(cell.toString().trim()); cell.setLength(0); }
            else cell.append(c);
        }
        cells.add(cell.toString().trim());
        return cells;
    }

    static Playlists text(String raw,String title) throws Exception {
        List<Song> list=new ArrayList<>();
        if(raw.startsWith("[") || raw.startsWith("{")) {
            JSONArray rows;
            if(raw.startsWith("[")) rows=new JSONArray(raw);
            else {
                JSONObject obj=new JSONObject(raw);
                title=obj.optString("name",title);
                rows=obj.optJSONArray("tracks");
                if (rows==null) rows=obj.getJSONArray("songs");
            }
            for(int i=0;i<rows.length();i++) {
                JSONObject item=rows.optJSONObject(i);
                if(item==null) continue;
                String name=item.optString("name",item.optString("title"));
                String artist=artists(item.optJSONArray("artists"));
                if(artist.isEmpty()) artist=item.optString("artist",item.optString("singer"));
                if(!name.isEmpty()) list.add(imported(name,artist,0));
            }
            return new Playlists(title,list,rows.length());
        }
        boolean extended=raw.contains("#EXTINF:");
        int songCol=-1,artistCol=-1,seen=0;
        char sep=',';
        for(String row:raw.split("\\r\\n?|\\n")) {
            String line=row.trim();
            if(line.isEmpty()) continue;
            if(line.startsWith("#PLAYLIST:")) {title=line.substring(10);continue;}
            if(extended && !line.startsWith("#EXTINF:")) continue;
            int seconds=0;
            if(line.startsWith("#EXTINF:")) {
                int comma=line.indexOf(',');
                if(comma<0)continue;
                try { seconds=Math.max(0,Integer.parseInt(line.substring(8,comma))); } catch(NumberFormatException ignored) {}
                line=line.substring(comma+1).trim();
            } else if(line.startsWith("#") || LINK.matcher(line).find() && !line.contains(",")) continue;
            if (seen==0 && songCol<0 && !extended) {
                sep=line.contains("\t")?'\t':line.contains(";") && !line.contains(",")?';':',';
                List<String> header=columns(line,sep);
                for(int i=0;i<header.size();i++){
                    String column=header.get(i).toLowerCase(Locale.ROOT).replaceAll("[ _-]","");
                    if(column.matches("歌名|歌曲名|歌曲名称|歌曲|音乐名称|曲名|标题|name|title|song|songname|track|trackname")) songCol=i;
                    if(column.matches("歌手|歌手名|歌手名称|艺术家|演唱者|artist|artists|artistname|artistname\\(s\\)|singer")) artistCol=i;
                }
                if (songCol>=0) continue;
            }
            seen++;
            String name,artist="";
            if(songCol>=0 || (!extended && (line.contains("\t") || line.contains(",")))) {
                List<String> cells=columns(line,sep);
                int n=songCol<0?0:songCol, a=songCol<0?1:artistCol;
                if(n>=cells.size()) continue;
                name=cells.get(n);
                if(a>=0 && a<cells.size()) artist=cells.get(a).split(";",2)[0].trim();
            } else {
                line=line.replaceFirst("^.*[/\\\\]([^/\\\\]+\\.(?i:mp3|flac|m4a|ogg|wav))$","$1")
                    .replaceFirst("(?i)\\.(mp3|flac|m4a|ogg|wav)$","").replaceFirst("^\\d+[.、)]\\s*","");
                String[] pair=line.split("\\s+[-–—]\\s+",2);
                if(pair.length==2)artist=pair[0];
                name=pair[pair.length-1];
            }
            if(!name.isEmpty()) list.add(imported(name,artist,seconds));
        }
        return new Playlists(title,list,seen);
    }
}
