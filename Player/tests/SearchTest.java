package ca.musicsync.player;

import java.util.*;

public class SearchTest {
    static final Playback.Song a=new Playback.Song(null,"Matin","Lou","L’été bleu","1",1,0);
    static final Playback.Song b=new Playback.Song(null,"Soir","Lou","L’été bleu","1",2,0);
    static final Playback.Song c=new Playback.Song(null,"Nuit","Jean","L’été bleu","2",1,0);
    static final Playback.Song d=new Playback.Song(null,"Bleu","Mia","Rose","3",1,0);
    static final Player.SearchResults results=new Player.SearchResults();
    static void check(String text,int albums,Playback.Song... expected){
        List<Playback.Song> songs=Arrays.asList(a,b,c,d);
        Map<String,Player.Artist> artists=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Player.Artist.index(artists,songs);
        results.filter(text,songs,artists.values());
        if(results.albumCount!=albums||!results.items.equals(Arrays.asList(expected)))throw new AssertionError(text);
    }
    public static void main(String[] args){
        check("L'ETE BLEU",2,a,c);
        check("bleu ete",2,a,c);
        check("bleu",2,a,c,d);
        check("soir",0,b);
        check("lou",0,a);
        if(results.artistCount!=1)throw new AssertionError("artist row");
        check("matin bleu",0,a);
        check("missing",0);
        check("   ",0,a,b,c,d);
        Playback.Song e=new Playback.Song(null,"Azur"," LOU ","Autre","4",1,0);
        Playback.Song f=new Playback.Song(null,"Lune","Émile Noël","Autre","4",2,0);
        List<Playback.Song> songs=Arrays.asList(a,b,e,f);
        Map<String,Player.Artist> artists=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Player.Artist.index(artists,songs);
        if(artists.size()!=2||artists.get("lou").albums.size()!=2)throw new AssertionError("grouping");
        results.filter("noel emi",songs,artists.values());
        if(results.artistCount!=1||!results.items.equals(Arrays.asList(f)))throw new AssertionError("accent");
        results.filter("lou matin",songs,artists.values());
        if(results.artistCount!=0||!results.items.equals(Arrays.asList(a)))throw new AssertionError("combined");
        results.filter("l",songs,artists.values());
        if(results.artistCount!=2||results.items.get(0)!=f||results.items.get(1)!=a)throw new AssertionError("order");
        System.out.println("Artist grouping and search checks passed");
    }
}
