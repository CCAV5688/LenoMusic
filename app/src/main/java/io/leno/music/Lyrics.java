package io.leno.music;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.*;
import java.util.zip.InflaterInputStream;
import org.json.*;

final class Lyrics {
    static final class Line {
        final int ms;
        final String text;
        Line(int ms,String text) {this.ms=ms; this.text=text;}
    }
    private static final Pattern TIMESTAMP=Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET=Pattern.compile("(?i)\\[offset:([+-]?\\d+)\\]");

    static List<Line> parse(String raw) {
        List<Line> lines=new ArrayList<>(),plain=new ArrayList<>();
        Matcher offset=OFFSET.matcher(raw);
        int delta=offset.find()?Integer.parseInt(offset.group(1)):0;
        for(String row:raw.split("\\r?\\n")) {
            String text=TIMESTAMP.matcher(row).replaceAll("").replaceAll("<\\d+:\\d+[.:]\\d+>","").trim();
            if(text.isEmpty() || text.matches("\\[\\w+:.*\\]")) continue;
            Matcher stamp=TIMESTAMP.matcher(row);
            boolean timed=false;
            while(stamp.find()) {
                String part=stamp.group(3);
                int fraction=part==null?0:Integer.parseInt((part+"000").substring(0,3));
                int time=Integer.parseInt(stamp.group(1))*60000+Integer.parseInt(stamp.group(2))*1000;
                lines.add(new Line(Math.max(0,time+fraction-delta),text));
                timed=true;
            }
            if(!timed) plain.add(new Line(-1,text));
        }
        if(lines.isEmpty()) return plain;
        lines.sort(Comparator.comparingInt(l -> l.ms));
        return lines;
    }

    static int current(List<Line> lines,int ms) {
        if(lines.isEmpty() || lines.get(0).ms<0)return -1;
        int lo=0,hi=lines.size();
        while(lo<hi) {
            int mid=(lo+hi)>>>1;
            if(lines.get(mid).ms<=ms) lo=mid+1;
            else hi=mid;
        }
        return lo-1;
    }

    private static String fetch(Song song) throws Exception {
        String id=Catalog.encode(song.id);
        switch(song.source) {
            case QQ:
                JSONObject qq=Catalog.request("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                    +id+"&format=json&nobase64=1");
                return qq.optString("lyric").replace("&#39;","'").replace("&amp;","&").replace("&#10;","\n");
            case NETEASE:
                JSONObject data=Catalog.request(Catalog.NET+"api/song/lyric?id="+id+"&lv=1&kv=1&tv=-1");
                if (data.optBoolean("nolyric")) return "纯音乐，请欣赏";
                return data.getJSONObject("lrc").optString("lyric");
            case KUWO:
                String official = kuwoOfficial(song.id);
                if (!official.isEmpty()) return official;
                JSONArray rows=Catalog.request("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId="+id
                    +"&httpsStatus=1").getJSONObject("data").getJSONArray("lrclist");
                StringBuilder lrc=new StringBuilder();
                for(int i=0;i<rows.length();i++) {
                    JSONObject line=rows.getJSONObject(i);
                    long t=(long)(line.getDouble("time")*1000);
                    lrc.append(String.format(Locale.ROOT,"[%02d:%02d.%03d]",t/60000,t/1000%60,t%1000))
                        .append(line.getString("lineLyric")).append('\n');
                }
                return lrc.toString();
            case KUGOU:
                JSONObject search=Catalog.request("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword="
                    +Catalog.encode(song.name+" - "+song.artist)+"&duration="+song.seconds*1000+"&hash="+id);
                JSONObject item=search.getJSONArray("candidates").getJSONObject(0);
                String url="https://lyrics.kugou.com/download?ver=1&client=pc&fmt=lrc&charset=utf8&id="
                    +Catalog.encode(item.getString("id"))+"&accesskey="+Catalog.encode(item.getString("accesskey"));
                return new String(Base64.getMimeDecoder().decode(Catalog.request(url).getString("content")),StandardCharsets.UTF_8);
            case YINYUEKU:
                String body=Catalog.post("https://yinyueku.cn/api.php","types=lyric&id="+id+"&song="+id
                    +"&source="+Catalog.encode(song.provider)+"&sign="+Catalog.encode(song.signature),false);
                return new JSONObject(body).optString("lyric");
            default:return "";
        }
    }

    private static String kuwoOfficial(String songId) {
        try {
            byte[] plain = ("user=12345,web,web,web&requester=localhost&req=1&rid=MUSIC_" + songId).getBytes(StandardCharsets.UTF_8);
            byte[] key = "yeelion".getBytes(StandardCharsets.UTF_8);
            byte[] mixed = new byte[plain.length];
            for (int i = 0; i < plain.length; i++) mixed[i] = (byte) (plain[i] ^ key[i % key.length]);
            String q = Base64.getEncoder().encodeToString(mixed).replace("+", "%2B");
            byte[] raw = Catalog.get("http://newlyric.kuwo.cn/newlyric.lrc?" + q, 512 * 1024);
            if (raw.length < 16) return "";
            String head = new String(raw, 0, 10, StandardCharsets.ISO_8859_1);
            if (!head.startsWith("tp=content")) return "";
            int start = -1;
            for (int i = 0; i + 3 < raw.length; i++) {
                if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') { start = i + 4; break; }
            }
            if (start < 0) {
                for (int i = 0; i + 1 < raw.length; i++) {
                    if (raw[i] == '\n' && raw[i + 1] == '\n') { start = i + 2; break; }
                }
            }
            if (start < 0 || start + 2 >= raw.length) return "";
            try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(raw, start, raw.length - start));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
                return new String(out.toByteArray(), Charset.forName("GB18030"));
            }
        } catch (Exception ignored) { return ""; }
    }

    static List<Line> load(File dir,Song song,Song actual) {
        File file=new File(dir,"lrc-"+song.key().replaceAll("[^a-zA-Z0-9_-]","_"));
        if(file.isFile()) try {
            List<Line> lines=parse(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
            if(!lines.isEmpty())return lines;
        } catch(Exception ignored) { /* Refresh a stale cache. */ }
        Set<Song> sources=new LinkedHashSet<>();
        if(actual!=null)sources.add(actual);
        sources.add(song);
        for(int round=0;round<2;round++) {
            for(Song match:sources) try {
                if(Thread.currentThread().isInterrupted())return Collections.emptyList();
                String raw=fetch(match);
                List<Line> lines=parse(raw);
                if(lines.isEmpty())continue;
                try { Files.write(file.toPath(),raw.getBytes(StandardCharsets.UTF_8)); } catch(IOException ignored) {}
                return lines;
            } catch(Exception ignored) { /* Another provider can have lyrics for this recording. */ }
            sources.clear();
            if(round==0 && !Thread.currentThread().isInterrupted()) try {
                for(Song candidate:Catalog.search(Song.Source.NETEASE,song.name+" "+song.artist))
                    if(Catalog.sameRecording(song,candidate) && !candidate.equals(song)) { sources.add(candidate);break; }
            } catch(Exception ignored) { /* Missing lyrics must never interrupt playback. */ }
        }
        return Collections.emptyList();
    }
}
