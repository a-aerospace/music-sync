package ca.musicsync.player;

import java.util.*;

public class SearchTest {
    static final Playback.Song a=new Playback.Song(null,"Matin","Lou","L’été bleu","1",1,0);
    static final Playback.Song b=new Playback.Song(null,"Soir","Lou","L’été bleu","1",2,0);
    static final Playback.Song c=new Playback.Song(null,"Nuit","Jean","L’été bleu","2",1,0);
    static final Playback.Song d=new Playback.Song(null,"Bleu","Mia","Rose","3",1,0);
    static final Player.SearchResults results=new Player.SearchResults();
    static void check(String text,int albums,Playback.Song... expected){
        results.filter(text,Arrays.asList(a,b,c,d));
        if(results.albumCount!=albums||!results.items.equals(Arrays.asList(expected)))throw new AssertionError(text);
    }
    public static void main(String[] args){
        check("L'ETE BLEU",2,a,c);
        check("bleu ete",2,a,c);
        check("bleu",2,a,c,d);
        check("soir",0,b);
        check("lou",0,a,b);
        check("matin bleu",0,a);
        check("missing",0);
        check("   ",0,a,b,c,d);
        System.out.println("8 search checks passed");
    }
}
