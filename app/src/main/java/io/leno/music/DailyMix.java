package io.leno.music;

import android.content.SharedPreferences;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** A fresh sample from the two current charts, stable until midnight or manual shuffle. */
final class DailyMix {
    private static final ExecutorService charts=Executors.newFixedThreadPool(2);
    private static List<Song> chart(String id) {
        try {
            JSONObject data=Catalog.request(Catalog.NET+"api/playlist/detail?id="+id).getJSONObject("result");
            return Catalog.parse(data.getJSONArray("tracks"),Song.Source.NETEASE,false);
        } catch(Exception error) { return Collections.emptyList(); }
    }

    static List<Song> sample(List<Song> fresh,List<Song> hot,Random random) {
        List<Song> a=new ArrayList<>(fresh),b=new ArrayList<>(hot);
        Collections.shuffle(a,random);
        Collections.shuffle(b,random);
        Set<Song> mix=new LinkedHashSet<>();
        for (int i=0;i<Math.max(a.size(),b.size()) && mix.size()<20;i++) {
            if(i<a.size()) mix.add(a.get(i));
            if(i<b.size() && mix.size()<20) mix.add(b.get(i));
        }
        return new ArrayList<>(mix);
    }
    static List<Song> load(SharedPreferences prefs,boolean shuffle) throws Exception {
        String date=LocalDate.now().toString();
        if(!shuffle && date.equals(prefs.getString("mix_day",""))) {
            List<Song> stored=Song.decode(new JSONArray(prefs.getString("mix_items","[]")));
            if(!stored.isEmpty())return stored;
        }
        Future<List<Song>> a=charts.submit(() -> chart("3779629"));
        Future<List<Song>> b=charts.submit(() -> chart("3778678"));
        List<Song> songs=sample(a.get(),b.get(),new Random());
        if(!songs.isEmpty()) prefs.edit().putString("mix_day",date)
            .putString("mix_items",Song.encode(songs).toString()).apply();
        return songs;
    }
}
