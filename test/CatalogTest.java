package io.leno.music;

import java.util.*;
import org.json.*;
import static io.leno.music.Song.Source;

public final class CatalogTest {
    private static void check(boolean value,String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        JSONObject singer=new JSONObject().put("name","歌手");
        JSONObject album=new JSONObject().put("picUrl","http://p2.music.126.net/cover.jpg");
        JSONObject song=new JSONObject().put("name","歌名").put("id",3456789012L)
            .put("ar",new JSONArray().put(singer)).put("al",album).put("dt",235999)
            .put("privilege",new JSONObject().put("pl",0));
        List<Song> songs=Catalog.parse(new JSONArray().put(song).put(0).put(song),Source.NETEASE,false);
        check(songs.size()==1,"deduplicate and skip invalid rows");
        Song first=songs.get(0);
        check("3456789012".equals(first.id) && first.seconds==235 && first.restricted,"id, duration, privilege");
        check(first.cover.startsWith("https://") && first.artist.equals("歌手"),"cover and artist");
        JSONObject kw=new JSONObject().put("MUSICRID","MUSIC_3456789012").put("SONGNAME","歌名")
            .put("ARTIST","A &amp; B").put("web_albumpic_short","120/cover.jpg").put("DURATION","217");
        Song second=Catalog.parse(new JSONArray().put(kw),Source.KUWO,false).get(0);
        check(second.cover.endsWith("/500/cover.jpg") && second.artist.equals("A & B"),"Kuwo metadata");
        check(!first.equals(second),"id collisions between providers");
        List<Song> playlist=Arrays.asList(second,first);
        List<Song> restored=Song.decode(new JSONArray(Song.encode(playlist).toString()));
        check(restored.equals(playlist) && restored.get(1).restricted,"playlist ordering and persistence");
        byte[] id3={'I','D','3'};
        check(Catalog.validMp3(id3,3000000),"ID3");
        check(Catalog.validMp3(new byte[]{-1,-5,0},4000000),"MPEG frames");
        check(!Catalog.validMp3(id3,252992) && !Catalog.validMp3(id3,1000),"preview files");
        check(!Catalog.validMp3(new byte[]{'<','h','t'},204800),"HTML");
        Playlists csv=Playlists.text("Track Name,Artist Name(s)\n\"Song, One\",Singer\nSong 2,Other\nSong 2,Other","CSV");
        check(csv.songs.size()==2 && csv.expected==3 && csv.songs.get(0).name.equals("Song, One"),"quoted CSV and duplicates");
        check(csv.songs.get(0).artist.equals("Singer"),"Spotify column aliases");
        Playlists m3u=Playlists.text("#EXTM3U\n#EXTINF:121,Artist - My Song\n/storage/123.mp3","M3U");
        check(m3u.songs.size()==1 && m3u.songs.get(0).seconds==121 && m3u.songs.get(0).name.equals("My Song"),"M3U");
        Playlists text=Playlists.text("歌手 - 歌名\nSecond - Song","测试");
        check(text.songs.size()==2 && text.songs.get(0).artist.equals("歌手"),"plain text");
        Playlists json=Playlists.text(new JSONArray().put(song).toString(),"JSON");
        check(json.songs.get(0).name.equals("歌名"),"JSON");
        List<Lyrics.Line> lyrics=Lyrics.parse("[offset:100]\n[00:05.5][00:01.20]开头\n[00:02.110]下一句");
        check(lyrics.size()==3 && lyrics.get(0).ms==1100 && lyrics.get(2).ms==5400,"LRC timestamps");
        check(Lyrics.current(lyrics,100)==-1 && Lyrics.current(lyrics,2010)==1 && Lyrics.current(lyrics,1100)==0,"seeking in both directions");
        check(Lyrics.current(Lyrics.parse("无时间戳"),3000)==-1,"plain lyrics");
        List<Song> mix=DailyMix.sample(playlist,playlist,new Random(2));
        check(mix.size()==2 && mix.containsAll(playlist),"daily mix deduplication");
        PlayOrder order = new PlayOrder();
        order.reset(3, 1, PlayOrder.Mode.ORDER);
        check(order.move(0) == 2 && order.move(0) == -1, "stop after last");
        order.reset(3, 2, PlayOrder.Mode.LOOP);
        check(order.move(0) == 0 && order.move(-1) == 2, "wrap both directions");
        order.reset(3, 1, PlayOrder.Mode.ONE);
        check(order.move(0) == 1 && order.move(1) == 2, "repeat one with manual next");
        order.reset(1, 0, PlayOrder.Mode.SHUFFLE);
        check(order.move(0) == 0, "single item");
        order.reset(25, 12, PlayOrder.Mode.SHUFFLE);
        int last = 12;
        for (int round = 0; round < 50; round++) {
            Set<Integer> seen = new HashSet<>();
            if (round == 0) seen.add(last);
            for (int i = seen.size(); i < 25; i++) {
                int next = order.move(0);
                check(next != last && seen.add(next), "shuffle without replacement");
                check(order.move(-1) == last && order.move(1) == next, "shuffle history");
                last = next;
            }
        }
        Song duet = new Song(Source.QQ, 2, "歌名", "B / A", "", 215, false);
        check(Catalog.sameRecording(second, duet), "collaborators reordered");
        check(!Catalog.sameRecording(second, new Song(Source.QQ, 3, "歌名 (Live)", "A / B", "", 215, false)), "live");
        check(!Catalog.sameRecording(second, new Song(Source.QQ, 3, "歌名", "A / B", "", 235, false)), "duration");
        check(!Catalog.sameRecording(second, new Song(Source.QQ, 3, "歌名", "AB", "", 217, false)), "different artist");
        check(Catalog.mediaHeaders("https://m1.music.126.net/song").get("Referer").equals(Catalog.NET), "audio headers");
        Song hotSong = new Song(Source.KUGOU, "abcdefabcdefabcdefabcdefabcdefab", "晴天", "周杰伦", "", 269, false, "", "", 2540222);
        Song coldSong = new Song(Source.KUGOU, "12345612345612345612345612345612", "晴天 (Live)", "翻唱", "", 269, false, "", "", 1200);
        check(Catalog.popularityScore(hotSong, 1, "周杰伦") > Catalog.popularityScore(coldSong, 0, "周杰伦"), "popularity ranking");
        System.out.println("CatalogTest passed");
    }
}
