package ca.musicsync.player;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.LruCache;
import android.widget.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Portraits {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final class Photo {
        final Bitmap bitmap;
        final String source;
        Photo(Bitmap bitmap,String source){this.bitmap=bitmap;this.source=source;}
        void show(ImageView view){view.setTag(source);view.setImageBitmap(bitmap);}
    }
    private static final LruCache<String,Photo> photos=new LruCache<>(24);
    private static final LruCache<String,Long> retry=new LruCache<>(512);
    private static final Map<String,List<WeakReference<ImageView>>> pending=new HashMap<>();

    static ImageView circle(Context context,int size){
        // Portrait mode uses software rendering on older phones.
        Path mask=new Path();
        mask.addCircle(size/2f,size/2f,size/2f,Path.Direction.CW);
        ImageView v=new ImageView(context){
            protected void onDraw(Canvas canvas){
                int save=canvas.save();
                canvas.clipPath(mask);
                super.onDraw(canvas);
                canvas.restoreToCount(save);
            }
        };
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setLayoutParams(new LinearLayout.LayoutParams(size,size));
        return v;
    }

    static boolean bind(ImageView view,String name){
        if(name.isEmpty()||name.length()>160||name.equalsIgnoreCase("Artiste inconnu")
                ||name.equalsIgnoreCase("Various Artists")||name.equalsIgnoreCase("Artistes variés"))return false;
        String key=name.toLowerCase(Locale.ROOT);
        Photo cached=photos.get(key);
        if(cached!=null){cached.show(view);return true;}
        Long after=retry.get(key);
        if(after!=null&&after>SystemClock.elapsedRealtime())return false;
        List<WeakReference<ImageView>> waiting=pending.computeIfAbsent(key,k->new ArrayList<>());
        waiting.add(new WeakReference<>(view));
        if(waiting.size()>1)return false;
        Context app=view.getContext().getApplicationContext();
        worker.execute(()->{
            Photo result=null;
            long delay=60000;
            try{
                result=load(app,key,name);
                delay=86400000;
            }catch(Exception ignored){ /* Keep the local cover while offline. */ }
            Photo photo=result;
            long next=SystemClock.elapsedRealtime()+delay;
            main.post(()->{
                List<WeakReference<ImageView>> rows=pending.remove(key);
                if(photo==null){retry.put(key,next);return;}
                photos.put(key,photo);
                for(WeakReference<ImageView> ref:rows){
                    ImageView row=ref.get();
                    if(row!=null)photo.show(row);
                }
            });
        });
        return false;
    }

    private static Photo load(Context app,String key,String name)throws Exception{
        File dir=new File(app.getCacheDir(),"artist-images");
        File file=new File(dir,UUID.nameUUIDFromBytes(key.getBytes("UTF-8")).toString());
        if(file.isFile()){
            try(DataInputStream input=new DataInputStream(new FileInputStream(file))){
                String source=input.readUTF();
                Bitmap local=BitmapFactory.decodeStream(input);
                if(local!=null)return new Photo(local,source);
            }catch(IOException ignored){}
        }
        try{
            Photo photo=wiki(file,name);
            if(photo!=null)return photo;
        }catch(Exception ignored){
            // The catalog can still supply an artist image.
        }
        String query="https://api.deezer.com/search/artist?q="+Uri.encode(name)+"&limit=5";
        JSONArray matches=new JSONObject(new String(get(new URL(query)),"UTF-8")).getJSONArray("data");
        for(int i=0;i<matches.length();i++){
            JSONObject artist=matches.getJSONObject(i);
            if(!name.equalsIgnoreCase(artist.optString("name").trim()))continue;
            String url=artist.optString("picture_medium");
            if(!url.matches("https://[a-z0-9-]+[.]dzcdn[.]net/images/artist/[a-f0-9]{32}/[0-9x-]+[.]jpg"))continue;
            return download(file,url,"https://www.deezer.com/artist/"+artist.getLong("id"));
        }
        return null;
    }

    private static Photo wiki(File file,String name)throws Exception{
        for(String suffix:new String[]{""," (groupe)"}){
            String title=name+suffix;
            URL page=new URL("https://fr.wikipedia.org/api/rest_v1/page/summary/"+Uri.encode(title.replace(' ','_')));
            JSONObject entry=new JSONObject(new String(get(page),"UTF-8"));
            if(!title.equalsIgnoreCase(entry.optString("title")))return null;
            String description=entry.optString("description").toLowerCase(Locale.ROOT);
            if(!description.matches(".*\\b(groupe|chanteur|chanteuse|musicien|musicienne|rappeur|rappeuse|compositeur|compositrice|pianiste|guitariste|orchestre|disc-jockey|artiste musical)\\b.*"))continue;
            String url=entry.getJSONObject("thumbnail").getString("source");
            if(!url.matches("https://(thumb|upload)[.]wikimedia[.]org/wikipedia/commons/thumb/./../[^/]+/.*"))return null;
            String filename=url.split("/")[8];
            if(!filename.toLowerCase(Locale.ROOT).matches(".*[.]jpe?g"))return null;
            return download(file,url,"https://commons.wikimedia.org/wiki/File:"+filename);
        }
        return null;
    }

    private static Photo download(File file,String url,String source)throws Exception{
            byte[] data=get(new URL(url));
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,bounds);
            if(bounds.outWidth>512||bounds.outHeight>512)return null;
            Bitmap photo=BitmapFactory.decodeByteArray(data,0,data.length);
            if(photo==null)return null;
            file.getParentFile().mkdirs();
            try(DataOutputStream out=new DataOutputStream(new FileOutputStream(file))){
                out.writeUTF(source);out.write(data);
            }catch(IOException ignored){}
            return new Photo(photo,source);
    }

    private static byte[] get(URL url)throws IOException{
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setRequestProperty("User-Agent","MusicSync/0.10.6 (https://github.com/a-aerospace/music-sync)");
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(5000);c.setReadTimeout(5000);
        try{
            if(c.getResponseCode()!=200)throw new IOException();
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];
                for(int n;(n=in.read(buf))!=-1;){
                    if(out.size()+n>524288)throw new IOException();
                    out.write(buf,0,n);
                }
                return out.toByteArray();
            }
        }finally{c.disconnect();}
    }
}
