package ca.musicsync.player;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.*;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

public final class Updates extends JobService {
    static final String APP="ca.musicsync.player", REPO="a-aerospace/music-sync";
    static final int JOB=43830;
    static final long DAY=86400000L;
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static final Handler ui=new Handler(Looper.getMainLooper());
    static final Runnable nothing=()->{};
    volatile boolean stopped;
    static boolean enabled(Context c){return APP.equals(c.getPackageName());}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("app-updates",MODE_PRIVATE);}
    static int installed(Context c)throws Exception{return c.getPackageManager().getPackageInfo(APP,0).versionCode;}
    static void resume(Player p){
        if(!enabled(p))return;
        JobScheduler jobs=p.getSystemService(JobScheduler.class);
        if(jobs.getPendingJob(JOB)==null)jobs.schedule(new JobInfo.Builder(JOB,new ComponentName(p,Updates.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true).setPeriodic(DAY).build());
        if(p.waitingForInstall){
            p.waitingForInstall=false;
            if(p.getPackageManager().canRequestPackageInstalls())install(p);
            else error(p,"L’installation n’a pas été autorisée. Vous pouvez continuer à écouter votre musique.");
            return;
        }
        check(p,false);
    }
    public boolean onStartJob(JobParameters params){
        if(!enabled(this))return false;
        stopped=false;
        worker.execute(()->{
            try{refresh(this,false);}catch(Exception ignored){}
            if(!stopped)ui.post(()->{if(!stopped)jobFinished(params,false);});
        });
        return true;
    }
    public boolean onStopJob(JobParameters params){stopped=true;return false;}
    static void error(Player p,String text){
        p.updatePrompt("Music Sync",text,"Fermer",nothing,null,nothing);
    }
    static void check(Player p,boolean manual){
        if(manual)Toast.makeText(p,"Vérification en cours…",Toast.LENGTH_SHORT).show();
        Context c=p.getApplicationContext();
        worker.execute(()->{
            try{
                boolean ready=refresh(c,manual);
                if(manual&&!ready)ui.post(()->error(p,"Music Sync est à jour."));
            }catch(Exception e){
                if(manual)ui.post(()->error(p,"Impossible de vérifier la mise à jour. Vérifiez votre connexion Internet et réessayez."));
            }
        });
    }
    static boolean valid(Context c,File f,int code,String digest)throws Exception{
        if(!f.isFile()||code<=installed(c))return false;
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){
            byte[] buf=new byte[16384];int n;
            while((n=in.read(buf))!=-1)hash.update(buf,0,n);
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:hash.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        if(!hex.toString().equals(digest))return false;
        PackageManager pm=c.getPackageManager();
        PackageInfo apk=pm.getPackageArchiveInfo(f.getPath(),PackageManager.GET_SIGNATURES);
        PackageInfo local=pm.getPackageInfo(APP,PackageManager.GET_SIGNATURES);
        return apk!=null&&APP.equals(apk.packageName)&&apk.versionCode==code&&
            apk.applicationInfo.minSdkVersion<=Build.VERSION.SDK_INT&&local.signatures!=null&&
            local.signatures.length>0&&Arrays.equals(local.signatures,apk.signatures);
    }
    static void get(String address,OutputStream out,int limit)throws Exception{
        URL url=new URL(address);
        for(int i=0;i<4;i++){
            String host=url.getHost();
            if(!"https".equals(url.getProtocol())||!(host.equals("github.com")||host.endsWith(".githubusercontent.com")))throw new IOException();
            HttpsURLConnection conn=(HttpsURLConnection)url.openConnection();
            conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(15000);conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent","MusicSync-Android");
            try{
                int status=conn.getResponseCode();
                if(status==302||status==301||status==307||status==308){url=new URL(url,conn.getHeaderField("Location"));continue;}
                if(status!=200)throw new IOException();
                try(InputStream in=conn.getInputStream()){
                    byte[] b=new byte[16384];int n;
                    while((n=in.read(b))!=-1){
                        if((limit-=n)<0)throw new IOException();
                        out.write(b,0,n);
                    }
                }
                return;
            }finally{conn.disconnect();}
        }
        throw new IOException();
    }
    static boolean refresh(Context c,boolean manual)throws Exception{
        SharedPreferences s=prefs(c);
        long now=System.currentTimeMillis();
        File file=UpdateFile.file(c);
        int code=s.getInt("code",0);
        String digest=s.getString("sha","");
        boolean ready=valid(c,file,code,digest);
        if(!ready&&file.exists())file.delete();
        if(!manual&&now<s.getLong("later",0))return false;
        if(manual&&ready){offer(c,true);return true;}
        if(ready&&!manual){offer(c,false);return true;}
        long age=now-s.getLong("checked",0);
        if(!manual&&age>=0&&age<DAY)return false;
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        if(!manual&&cm.isActiveNetworkMetered())return false;
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        get("https://raw.githubusercontent.com/"+REPO+"/android-dist/channel.json",data,4096);
        JSONObject release=new JSONObject(data.toString("UTF-8"));
        int next=release.getInt("versionCode");
        if(next>installed(c)&&(!ready||next>code)){
            String sha=release.getString("sha256");
            File temp=new File(c.getFilesDir(),"incoming.apk");
            try{
                try(OutputStream out=new FileOutputStream(temp)){
                    get("https://github.com/"+REPO+"/releases/download/android-"+next+"/MusicSyncPlayer.apk",out,16*1024*1024);
                }
                if(!valid(c,temp,next,sha)||!temp.renameTo(file))throw new IOException();
                s.edit().putInt("code",next).putString("sha",sha).apply();
                ready=true;
            }finally{temp.delete();}
        }
        s.edit().putLong("checked",now).apply();
        if(ready)offer(c,manual);
        return ready;
    }
    static void offer(Context c,boolean manual){
        ui.post(()->{
            Player p=Wireless.screen;
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            if(p!=null){
                if(p.updateDialog!=null&&!manual)return;
                nm.cancel(JOB);
                p.updatePrompt("Mise à jour disponible",
                    "Votre musique sera conservée.\n\nPour mettre à jour Music Sync, appuyez ci-dessous, puis sur « Installer » dans Android.",
                    "Installer la mise à jour",()->install(p),"Plus tard",
                    ()->prefs(c).edit().putLong("later",System.currentTimeMillis()+DAY).apply());
            }else if(nm.areNotificationsEnabled()){
                nm.createNotificationChannel(new NotificationChannel("updates","Mises à jour",NotificationManager.IMPORTANCE_DEFAULT));
                Intent intent=new Intent(c,Player.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                nm.notify(JOB,new Notification.Builder(c,"updates").setSmallIcon(R.drawable.music)
                    .setContentTitle("Mise à jour de Music Sync")
                    .setContentText("Touchez ici pour installer la mise à jour.")
                    .setContentIntent(PendingIntent.getActivity(c,JOB,intent,PendingIntent.FLAG_IMMUTABLE))
                    .setOnlyAlertOnce(true).setAutoCancel(true).build());
            }
        });
    }
    static void install(Player p){
        if(Wireless.transfer!=null){error(p,"La musique est en cours de transfert. Réessayez après la synchronisation.");return;}
        if(!p.getPackageManager().canRequestPackageInstalls()){
            p.updatePrompt("Autoriser Music Sync",
                "Dans les réglages, activez « Autoriser cette source » pour Music Sync, puis revenez ici.",
                "Ouvrir les réglages",()->{
                    try{
                        p.waitingForInstall=true;
                        p.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+APP)));
                    }catch(RuntimeException e){p.waitingForInstall=false;error(p,"Impossible d’ouvrir les réglages.");}
                },"Annuler",nothing);
            return;
        }
        worker.execute(()->{
            try{
                SharedPreferences s=prefs(p);
                if(!valid(p,UpdateFile.file(p),s.getInt("code",0),s.getString("sha","")))throw new IOException();
                ui.post(()->{
                    if(Wireless.screen!=p)return;
                    try{
                        prefs(p).edit().putLong("later",System.currentTimeMillis()+DAY).apply();
                        p.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(UpdateFile.URI,UpdateFile.TYPE)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    }catch(RuntimeException e){error(p,"Android ne peut pas lancer l’installation.");}
                });
            }catch(Exception e){ui.post(()->error(p,"La mise à jour n’a pas pu être vérifiée. L’installation est annulée."));}
        });
    }
}
