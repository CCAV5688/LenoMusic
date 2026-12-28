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
        System.out.println("CatalogTest passed");
    }
}
