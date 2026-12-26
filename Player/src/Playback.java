package ca.musicsync.player;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;
import java.util.*;

public class Playback extends Service {
    static final class Song {
        final Uri uri;
        final String title,artist,album,key,searchText,albumText,artistText,titleText;
        final int track,duration;
        Song(Uri u,String t,String a,String b,String id,int n,int ms){
            uri=u;title=t;artist=a;album=b;key=id+"|"+b;track=n;duration=ms;
            albumText=Player.fold(b);
            artistText=Player.fold(a.trim());
            titleText=Player.fold(t);
            searchText=titleText+" "+artistText+" "+albumText;
        }
    }
    class Link extends Binder { Playback get(){return Playback.this;} }
    public IBinder onBind(Intent i){return new Link();}
    List<Song> songs=Collections.emptyList();
    ArrayList<Song> shuffled;
    String artistOnly,albumOnly;
    List<Song> scoped;
    List<Song> ordered(){return scoped==null?songs:scoped;}
    List<Song> queue(){return shuffled==null?ordered():shuffled;}
    void scope(String artist,String album){
        artistOnly=artist;albumOnly=album;
        scoped=null;
        if(artist==null&&album==null)return;
        scoped=new ArrayList<>();
        for(Song s:songs)
            if(artist!=null?artist.equalsIgnoreCase(s.artist.trim()):album.equals(s.key))scoped.add(s);
    }
    boolean shuffling(String artist){
        return shuffled!=null&&Objects.equals(artistOnly,artist);
    }
    void shuffleAllNow(){
        if(songs.isEmpty())return;
        scope(null,null);
        shuffled=new ArrayList<>(songs);
        Collections.shuffle(shuffled);
        if(shuffled.size()>1 && index()==0)
            Collections.swap(shuffled,0,1+new Random().nextInt(shuffled.size()-1));
        startSong(shuffled.get(0));
    }
    void toggleShuffle(String artist){
        if(songs.isEmpty())return;
        if(shuffling(artist)){
            shuffled=null;
            update();
            return;
        }
        scope(artist,null);
        shuffled=new ArrayList<>(ordered());
        if(shuffled.isEmpty()){shuffled=null;scope(null,null);return;}
        Collections.shuffle(shuffled);
        int i=index();
        if((playing||loading||ready)&&i>=0){
            Collections.swap(shuffled,0,i);
            if(!playing&&!loading)resumeSong();else update();
        }else startSong(shuffled.get(0));
    }
    Song current;
    Runnable changed;
    boolean playing,loading,ready,foreground;
    String error;
    MediaSession session;
    MediaPlayer player;
    AudioManager audio;
    AudioFocusRequest focus;
    final AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    static final long PAUSE_TIMEOUT_MS=10L*60*1000;
    final Handler timer=new Handler(Looper.getMainLooper());
    long hideAt;
    final Runnable expire=this::checkTimeout;
    void cancelTimeout(){
        timer.removeCallbacks(expire);
        hideAt=0;
    }
    void scheduleTimeout(){
        cancelTimeout();
        hideAt=SystemClock.elapsedRealtime()+PAUSE_TIMEOUT_MS;
        timer.postDelayed(expire,PAUSE_TIMEOUT_MS);
    }
    void checkTimeout(){
        if(hideAt==0||playing||loading)return;
        // Handler delays exclude deep sleep. Count that time when the screen wakes.
        long remaining=hideAt-SystemClock.elapsedRealtime();
        timer.removeCallbacks(expire);
        if(remaining>0)timer.postDelayed(expire,remaining);
        else hideControls();
    }
    final BroadcastReceiver unplug=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            if(Intent.ACTION_SCREEN_ON.equals(i.getAction()))checkTimeout();
            else pause();
        }
    };
    public void onCreate(){
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("player","Lecture",NotificationManager.IMPORTANCE_LOW));
        audio=getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(change->{if(change<0)pause();}).build();
        session=new MediaSession(this,"Music Sync");
        session.setCallback(new MediaSession.Callback(){
            public void onPlay(){resumeSong();}
            public void onPause(){pause();}
            public void onStop(){stopPlayback();}
            public void onSkipToNext(){step(1);}
            public void onSkipToPrevious(){step(-1);}
        });
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(unplug,filter,RECEIVER_NOT_EXPORTED);
        else registerReceiver(unplug,filter);
    }
    int index(){
        List<Song> order=queue();
        if(current!=null)for(int n=0;n<order.size();n++)if(current.uri.equals(order.get(n).uri))return n;
        return -1;
    }
    void library(List<Song> list){
        songs=list;
        scope(artistOnly,albumOnly);
        if(ordered().isEmpty()){scope(null,null);shuffled=null;}
        if(shuffled!=null){
            // Keep playback history across rescans and append new tracks in random order.
            Map<Uri,Song> remaining=new HashMap<>();
            for(Song s:ordered())remaining.put(s.uri,s);
            ArrayList<Song> order=new ArrayList<>();
            for(Song s:shuffled){
                Song fresh=remaining.remove(s.uri);
                if(fresh!=null)order.add(fresh);
            }
            ArrayList<Song> added=new ArrayList<>(remaining.values());
            Collections.shuffle(added);
            order.addAll(added);
            shuffled=order.isEmpty()?null:order;
        }
        if(!playing && !loading && index()<0){
            if(foreground)stopPlayback();else release();
            current=null;scope(null,null);shuffled=null;
            String last=getSharedPreferences("player",0).getString("song","");
            for(Song s:list)if(s.uri.toString().equals(last))current=s;
            if(current==null && !list.isEmpty())current=list.get(0);
        }
    }
    void step(int direction){
        List<Song> order=queue();
        if(order.isEmpty())return;
        int i=index();
        startSong(order.get(Math.floorMod(i+direction,order.size())));
    }
    void toggle(){
        if(playing||loading){pause();return;}
        resumeSong();
    }
    void resumeSong(){
        if(playing||loading)return;
        if(current==null)return;
        if(!ready){startSong(current);return;}
        if(begin())startAudio();
    }
    boolean begin(){
        cancelTimeout();
        error=null;
        startService(new Intent(this,Playback.class));
        foreground=true;
        session.setActive(true);
        update();
        if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
            error="Audio indisponible. Réessayez.";
            if(ready){update();scheduleTimeout();}else stopPlayback();
            return false;
        }
        return true;
    }
    void selectAlbum(Song song){shuffled=null;scope(null,song.key);startSong(song);}
    void select(Song song){
        if(artistOnly!=null)shuffled=null;
        scope(null,null);
        if(shuffled!=null){
            shuffled.removeIf(s->s.uri.equals(song.uri));
            Collections.shuffle(shuffled);
            shuffled.add(0,song);
        }
        startSong(song);
    }
    void startSong(Song song){
        release();
        current=song;
        loading=true;
        if(!begin())return;
        getSharedPreferences("player",0).edit().putString("song",song.uri.toString()).apply();
        player=new MediaPlayer();
        player.setAudioAttributes(attributes);
        player.setOnPreparedListener(p->{if(player==p){ready=true;startAudio();}});
        player.setOnCompletionListener(p->{
            if(player!=p)return;
            int i=index();
            List<Song> order=queue();
            if(i>=0 && i+1<order.size())step(1);
            else stopPlayback();
        });
        player.setOnErrorListener((p,a,b)->{if(player==p)failed();return true;});
        try {player.setDataSource(this,song.uri);player.prepareAsync();}
        catch(Exception e){failed();}
    }
    void startAudio(){
        try{player.start();loading=false;playing=true;update();}
        catch(IllegalStateException e){failed();}
    }
    void failed(){error="Lecture impossible. Choisissez un autre morceau.";stopPlayback();}
    void release(){
        if(player!=null){player.release();player=null;}
        loading=ready=playing=false;
    }
    void pause(){
        if(!playing&&!loading)return;
        if(loading)release();
        if(playing){player.pause();playing=false;}
        audio.abandonAudioFocusRequest(focus);
        update();
        scheduleTimeout();
    }
    void stopPlayback(){
        release();
        audio.abandonAudioFocusRequest(focus);
        hideControls();
    }
    void hideControls(){
        // A bound player can still resume in place after the notification expires.
        cancelTimeout();
        session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED,0,0).build());
        session.setActive(false);
        if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false;stopSelf();}
        if(changed!=null)changed.run();
    }
    Notification.Action action(String command,int icon){
        Intent i=new Intent(this,Playback.class).setAction(command);
        return new Notification.Action.Builder(icon,command,PendingIntent.getService(this,0,i,PendingIntent.FLAG_IMMUTABLE)).build();
    }
    void update(){
        if(changed!=null)changed.run();
        if(current==null)return;
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,current.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST,current.artist).putString(MediaMetadata.METADATA_KEY_ALBUM,current.album).build());
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_PLAY|
            PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_STOP|PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(loading?PlaybackState.STATE_BUFFERING:playing?PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED,
                ready?player.getCurrentPosition():0,playing?1:0).build());
        if(!foreground)return;
        boolean active=playing||loading;
        Notification n=new Notification.Builder(this,"player").setSmallIcon(android.R.drawable.ic_media_play)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setContentTitle(current.title).setContentText(current.artist)
            .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,Player.class),PendingIntent.FLAG_IMMUTABLE))
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2))
            .addAction(action("Précédent",android.R.drawable.ic_media_previous))
            .addAction(active?action("Pause",android.R.drawable.ic_media_pause):action("Lecture",android.R.drawable.ic_media_play))
            .addAction(action("Suivant",android.R.drawable.ic_media_next))
            .addAction(action("Arrêter",android.R.drawable.ic_menu_close_clear_cancel))
            .setOnlyAlertOnce(true).build();
        startForeground(1,n);
    }
    public int onStartCommand(Intent i,int flags,int id){
        String cmd=i==null?null:i.getAction();
        if("Pause".equals(cmd))pause();
        if("Lecture".equals(cmd))resumeSong();
        if("Arrêter".equals(cmd))stopPlayback();
        if("Suivant".equals(cmd))step(1);
        if("Précédent".equals(cmd))step(-1);
        return START_NOT_STICKY;
    }
    public void onDestroy(){
        cancelTimeout();
        unregisterReceiver(unplug);release();audio.abandonAudioFocusRequest(focus);session.release();super.onDestroy();
    }
}
