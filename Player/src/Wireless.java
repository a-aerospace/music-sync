package ca.musicsync.player;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.MediaStore;
import android.security.keystore.*;
import java.net.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.*;

public class Wireless extends JobService {
    static final int PORT=43827,JOB=43828;
    static final String ALIAS="MusicSync1";
    static final AtomicBoolean busy=new AtomicBoolean();
    static final class Transfer {
        final int done,total,percent;
        Transfer(int done,int total,double fraction){
            this.done=done;this.total=total;
            percent=done==total?100:Math.min(99,(int)(100*(done+fraction)/total));
        }
    }
    static volatile Transfer transfer;
    static void publish(Transfer next){
        transfer=next;
        ui.post(()->{if(screen!=null)screen.showTransfer();});
    }
    static void finishTransfer(){
        Transfer t=transfer;
        if(t==null)return;
        if(t.done!=t.total){publish(null);return;}
        ui.postDelayed(()->{if(transfer==t)publish(null);},1600);
    }
    static final class Track {
        final String folder,name;
        final long size;
        Track(String folder,String name,long size){this.folder=folder;this.name=name;this.size=size;}
    }
    static void readTrack(Context c,Track t,DataInputStream in,DataOutputStream out)throws Exception{
        if(canceled || existing(c,t.folder,t.name)>=0)throw new IOException();
        byte[] checksum=new byte[32];in.readFully(checksum);
        if(Build.VERSION.SDK_INT>=29)saveModern(c,t.folder,t.name,t.size,in,checksum);
        else saveLegacy(c,t.folder,t.name,t.size,in,checksum);
        out.writeByte(1);
    }
    static volatile boolean canceled;
    static volatile String message="";
    static volatile Player screen;
    static final Handler ui=new Handler(Looper.getMainLooper());
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("wifi",0);}
    static boolean paired(Context c){return prefs(c).contains("token");}
    static boolean permissions(Context c){
        return c.checkSelfPermission(Build.VERSION.SDK_INT>=33?"android.permission.READ_MEDIA_AUDIO":"android.permission.READ_EXTERNAL_STORAGE")==0
            && (Build.VERSION.SDK_INT>=29||c.checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")==0);
    }
    static void report(String value){
        message=value;ui.post(()->{if(screen!=null)screen.wifiLabel();});
    }
    static String hex(byte[] bytes){
        StringBuilder b=new StringBuilder();
        for(byte x:bytes)b.append(String.format(Locale.ROOT,"%02X",x&255));
        return b.toString();
    }
    static void schedule(Context c){
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(js.getPendingJob(JOB)==null){
            JobInfo.Builder b=new JobInfo.Builder(JOB,new ComponentName(c,Wireless.class)).setPersisted(true).setPeriodic(900000);
            if(Build.VERSION.SDK_INT>=28)b.setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
            else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            js.schedule(b.build());
        }
    }
    static void disconnect(Context c){
        c.stopService(new Intent(c,WifiListener.class));
        canceled=true;prefs(c).edit().clear().commit();c.getSystemService(JobScheduler.class).cancel(JOB);report("");
    }
    public boolean onStartJob(JobParameters params){
        if(!paired(this)||!permissions(this))return false;
        return start(this,false,()->jobFinished(params,false));
    }
    public boolean onStopJob(JobParameters params){canceled=true;return true;}
    static boolean start(Context context,boolean pair,Runnable done){
        Context c=context.getApplicationContext();
        if(!permissions(c)||(!pair&&!paired(c))||!busy.compareAndSet(false,true))return false;
        canceled=false;publish(null);
        new Thread(()->{
            Setup setup=new Setup();
            try{run(c,pair,setup);}
            catch(SocketTimeoutException e){report("PC introuvable. Vérifiez le Wi-Fi.");}
            catch(Exception e){
                android.util.Log.w("MusicSync","Sync interrupted",e);
                report(pair && setup.step!=null ? setup.failure(e) : "Synchronisation interrompue. Réessayez.");
            }
            finally{
                finishTransfer();busy.set(false);
                ui.post(()->{if(screen!=null)screen.wifiLabel();if(done!=null)done.run();});
            }
        },"MusicSync").start();
        return true;
    }
    static KeyStore keys(boolean newPair) throws Exception{
        KeyStore k=KeyStore.getInstance("AndroidKeyStore");k.load(null);
        // Keep the certificate pinned by a paired PC. New pairings on Pie and Keystore2
        // use ECDSA because Conscrypt's RSA operation can reject the old key.
        if(newPair&&(Build.VERSION.SDK_INT==28 || Build.VERSION.SDK_INT>=31)){
            if(!k.containsAlias(ALIAS)||!"EC".equals(k.getCertificate(ALIAS).getPublicKey().getAlgorithm())){
                KeyPairGenerator gen=KeyPairGenerator.getInstance("EC","AndroidKeyStore");
                gen.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1"))
                    // Conscrypt supplies the already hashed TLS handshake.
                    .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512).build());
                gen.generateKeyPair();k.load(null);
            }
        }else if(!k.containsAlias(ALIAS)){
            KeyPairGenerator gen=KeyPairGenerator.getInstance("RSA","AndroidKeyStore");
            gen.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setDigests("SHA-256","SHA-384","SHA-512")
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS).build());
            gen.generateKeyPair();k.load(null);
        }
        return k;
    }
    static InetAddress wifiAddress(Context c,LinkProperties props){
        String name=props==null?null:props.getInterfaceName();
        if(props!=null)for(LinkAddress link:props.getLinkAddresses()){
            InetAddress ip=link.getAddress();
            if(ip instanceof Inet4Address && ip.isSiteLocalAddress())return ip;
        }
        try{
            if(name!=null){
                NetworkInterface nic=NetworkInterface.getByName(name);
                if(nic!=null)for(InetAddress ip:Collections.list(nic.getInetAddresses()))
                    if(ip instanceof Inet4Address && ip.isSiteLocalAddress())return ip;
            }
        }catch(SocketException ignored){}
        // Older phones can report the Wi-Fi IPv4 address before LinkProperties does.
        if(Build.VERSION.SDK_INT<31)try{
            WifiManager wm=c.getApplicationContext().getSystemService(WifiManager.class);
            android.net.wifi.WifiInfo info=wm==null?null:wm.getConnectionInfo();
            if(info==null)return null;
            int v=info.getIpAddress();
            InetAddress ip=InetAddress.getByAddress(new byte[]{(byte)v,(byte)(v>>>8),(byte)(v>>>16),(byte)(v>>>24)});
            if(ip.isSiteLocalAddress()){
                NetworkInterface owner=NetworkInterface.getByInetAddress(ip);
                if(owner!=null && (name==null || name.equals(owner.getName())))return ip;
            }
        }catch(IOException ignored){}
        return null;
    }
    static boolean bindDiscovery(ConnectivityManager cm,Network wifi,DatagramSocket socket) throws IOException{
        // Android 9 can fail inside Network.bindSocket even on a usable WLAN.
        // Receive broadcasts normally and verify the sender against Wi-Fi routes.
        if(Build.VERSION.SDK_INT==28)return false;
        try{
            wifi.bindSocket(socket);
            return true;
        }catch(IOException | RuntimeException e){
            if(socket.isClosed() || socket.isConnected() || !wifi.equals(cm.getActiveNetwork()))throw e;
            android.util.Log.w("MusicSync","Using default Wi-Fi for discovery",e);
            return false;
        }
    }
    // A wildcard socket receives broadcasts from other interfaces too.
    static boolean localPeer(ConnectivityManager cm,Network wifi,InetAddress peer){
        if(!(peer instanceof Inet4Address) || !peer.isSiteLocalAddress())return false;
        if(Build.VERSION.SDK_INT!=28 && !wifi.equals(cm.getActiveNetwork()))return false;
        NetworkCapabilities caps=cm.getNetworkCapabilities(wifi);
        if(caps==null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return false;
        LinkProperties props=cm.getLinkProperties(wifi);
        if(props==null)return false;
        for(RouteInfo route:props.getRoutes())
            if((route.getGateway()==null || route.getGateway().isAnyLocalAddress())
                && !route.isDefaultRoute() && route.matches(peer))return true;
        return false;
    }
    static final class Setup {
        String step="J1 · Réseau Wi-Fi";
        String failure(Exception e){
            Throwable cause=e;
            for(int i=0;i<6 && cause.getCause()!=null;i++)cause=cause.getCause();
            return "Jumelage impossible\n"+step+" ("+cause.getClass().getSimpleName()+")";
        }
        DatagramSocket discovery() throws SocketException{
            step="J6 · Port de découverte";
            return new DatagramSocket(PORT);
        }
    }
    // Some phones reject multicast locks. Broadcast discovery can still work.
    static WifiManager.MulticastLock acquireMulticast(Context c){
        try{
            WifiManager.MulticastLock lock=c.getSystemService(WifiManager.class).createMulticastLock("music-sync");
            lock.acquire();
            return lock;
        }catch(RuntimeException e){
            android.util.Log.w("MusicSync","Multicast lock unavailable",e);
            return null;
        }
    }
    static void run(Context c,boolean pair,Setup setup) throws Exception{
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        Network wifi=null;
        InetAddress address=null;
        for(int attempt=0;attempt<5 && address==null;attempt++){
            if(attempt>0)Thread.sleep(500);
            wifi=null;
            for(Network n:cm.getAllNetworks()){
                NetworkCapabilities cap=cm.getNetworkCapabilities(n);
                if(cap==null || cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P)
                    || !cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))continue;
                wifi=n;
                address=wifiAddress(c,cm.getLinkProperties(n));
                if(address!=null)break;
            }
        }
        if(wifi==null){report("Connectez-vous au Wi-Fi.");return;}
        if(address==null){report("Adresse Wi-Fi introuvable.");return;}
        report("Recherche du PC…");
        setup.step="J2 · Clé du téléphone";
        KeyStore store=keys(pair&&!paired(c));
        setup.step="J3 · Certificat du téléphone";
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        byte[] fingerprint=hash.digest(store.getCertificate(ALIAS).getEncoded());
        String pin=hex(fingerprint).substring(0,16).replaceAll("(.{4})(?!$)","$1 ");
        setup.step="J4 · Connexion sécurisée";
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(store,null);
        SSLContext tls=SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);
        setup.step="J5 · Port sécurisé";
        try(SSLServerSocket server=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket(PORT,1,address);
            DatagramSocket discovery=setup.discovery()){
            setup.step="J7 · Configuration TLS";
            server.setEnabledProtocols(new String[]{"TLSv1.2"});
            server.setSoTimeout(7000);
            setup.step="J8 · Liaison Wi-Fi";
            boolean bound=bindDiscovery(cm,wifi,discovery);
            InetAddress pc=null;
            boolean batch=false;
            WifiManager.MulticastLock multicast=acquireMulticast(c);
            try{
                if(pair)report("Code de jumelage\n"+pin);
                setup.step=null;
                long end=SystemClock.elapsedRealtime()+(pair?180000:18000);
                discovery.setSoTimeout(1000);
                while(!canceled&&SystemClock.elapsedRealtime()<end){
                    DatagramPacket d=new DatagramPacket(new byte[64],64);
                    try{discovery.receive(d);}catch(SocketTimeoutException e){continue;}
                    if(d.getLength()!=43||!d.getAddress().isSiteLocalAddress())continue;
                    if(!bound && !localPeer(cm,wifi,d.getAddress()))continue;
                    String beacon=new String(d.getData(),0,d.getLength(),"US-ASCII");
                    if(!beacon.matches("MusicSync[12]"+(pair?"P":"S")+"[A-F0-9]{32}"))continue;
                    batch=beacon.startsWith("MusicSync2");
                    pc=d.getAddress();
                    if(!bound && Build.VERSION.SDK_INT==28){
                        // The PC connects to the reply's source IP, independent of UDP port.
                        setup.step="J9 · Réponse au PC";
                        try(DatagramSocket reply=new DatagramSocket(0,address)){reply.send(d);}
                    }else discovery.send(d);
                    setup.step=null;
                    break;
                }
            }finally{
                if(multicast!=null)try{multicast.release();}
                catch(RuntimeException e){android.util.Log.w("MusicSync","Multicast release failed",e);}
            }
            if(pc==null)throw new SocketTimeoutException();
            try(SSLSocket client=(SSLSocket)server.accept()){
                if(!pc.equals(client.getInetAddress()))throw new IOException();
                client.setSoTimeout(45000);client.setTcpNoDelay(true);client.startHandshake();
                DataInputStream in=new DataInputStream(new BufferedInputStream(client.getInputStream(),65536));
                DataOutputStream out=new DataOutputStream(client.getOutputStream());
                if(in.readUnsignedByte()!=(pair?1:2))throw new IOException();
                byte[] token=new byte[32];in.readFully(token);
                if(pair){
                    hash.update(fingerprint);
                    String check=hex(hash.digest(token)).substring(0,8);
                    report("Confirmez le code "+check);
                    CountDownLatch latch=new CountDownLatch(1);AtomicBoolean approved=new AtomicBoolean();
                    ui.post(()->{
                        Player p=screen;
                        if(p==null){latch.countDown();return;}
                        new AlertDialog.Builder(p).setTitle("Jumeler ce PC ?").setMessage("Sur le PC, ouvrez « Status » dans Music Sync. Vérifiez le code "+check+".")
                          .setPositiveButton("Jumeler",(d,w)->{approved.set(true);latch.countDown();})
                          .setNegativeButton("Annuler",(d,w)->latch.countDown()).setOnCancelListener(d->latch.countDown()).show();
                    });
                    if(!latch.await(85,TimeUnit.SECONDS)||!approved.get()||canceled)throw new IOException();
                    prefs(c).edit().putString("token",hex(token)).commit();schedule(c);WifiListener.ensure(c);
                }else if(!MessageDigest.isEqual(hex(token).getBytes("UTF-8"),prefs(c).getString("token","").getBytes("UTF-8")))throw new IOException();
                out.writeByte(1);
                receive(c,in,out,batch);
            }
        }
    }
    static void receive(Context c,DataInputStream in,DataOutputStream out,boolean batch)throws Exception{
        List<Track> queue=new ArrayList<>();
        int added=0,skipped=0,conflict=0;
        while(!canceled){
            int length=in.readInt();
            if(length==0){
                if(batch){
                    int total=in.readInt();
                    if(total!=queue.size())throw new IOException("Transfer count mismatch");
                    if(total>0)publish(new Transfer(0,total,0));
                    for(Track t:queue){
                        report("Réception du morceau "+(added+1)+" sur "+total);
                        readTrack(c,t,in,out);
                        publish(new Transfer(++added,total,0));
                    }
                }
                String result="Ajouts : "+added+" · Déjà présents : "+skipped+(conflict==0?"":" · Conflits : "+conflict);
                prefs(c).edit().putString("last",result).apply();report(result);out.writeByte(1);return;
            }
            if(length<1||length>4096)throw new IOException();
            byte[] bytes=new byte[length];in.readFully(bytes);
            String[] path=new String(bytes,"UTF-8").split("/",-1);
            if(path.length!=3||!(path[2].toLowerCase(Locale.ROOT).endsWith(".m4a")||path[2].toLowerCase(Locale.ROOT).endsWith(".mp3")))throw new IOException();
            for(String part:path)if(part.isEmpty()||part.equals(".")||part.equals("..")||part.contains("\\")||part.indexOf(0)>=0)throw new IOException();
            long size=in.readLong();
            if(size<=0||size>2147483648L)throw new IOException();
            String folder="Music/Apple Purchases/"+path[0]+"/"+path[1]+"/";
            String name=path[2];
            long existing=existing(c,folder,name);
            if(existing>=0){
                if(existing==size){out.writeByte(0);skipped++;}else{out.writeByte(2);conflict++;}
                continue;
            }
            Track track=new Track(folder,name,size);
            out.writeByte(1);
            if(batch)queue.add(track);
            else{
                report("Réception du morceau "+(added+1));
                readTrack(c,track,in,out);
                added++;
            }
        }
    }
    static long existing(Context c,String folder,String name)throws IOException{
        if(Build.VERSION.SDK_INT<29){
            File file=new File(Environment.getExternalStorageDirectory(),folder+name);
            return file.exists()?file.length():-1;
        }
        try(Cursor cur=c.getContentResolver().query(MediaStore.Audio.Media.getContentUri("external_primary"),new String[]{"_size"},
                "relative_path=? AND _display_name=?",new String[]{folder,name},null)){
            if(cur==null)throw new IOException();
            return cur.moveToFirst()?cur.getLong(0):-1;
        }
    }
    static void saveModern(Context c,String folder,String name,long size,DataInputStream in,byte[] hash)throws Exception{
        ContentResolver r=c.getContentResolver();ContentValues v=new ContentValues();
        v.put("_display_name",name);v.put("relative_path",folder);v.put("mime_type",name.toLowerCase(Locale.ROOT).endsWith(".mp3")?"audio/mpeg":"audio/mp4");v.put("is_pending",1);
        Uri u=r.insert(MediaStore.Audio.Media.getContentUri("external_primary"),v);
        if(u==null)throw new IOException();
        boolean ok=false;
        try{
            try(OutputStream stream=r.openOutputStream(u)){copy(stream,size,in,hash);}
            v.clear();v.put("is_pending",0);if(r.update(u,v,null,null)!=1)throw new IOException();
            ok=true;
        }finally{if(!ok)r.delete(u,null,null);}
    }
    static void saveLegacy(Context c,String folder,String name,long size,DataInputStream in,byte[] hash)throws Exception{
        File dir=new File(Environment.getExternalStorageDirectory(),folder);
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        File dest=new File(dir,name),tmp=File.createTempFile(".sync-",".part",dir);
        try{
            try(OutputStream stream=new FileOutputStream(tmp)){copy(stream,size,in,hash);}
            if(dest.exists()||!tmp.renameTo(dest))throw new IOException();
            MediaScannerConnection.scanFile(c,new String[]{dest.getAbsolutePath()},null,null);
        }finally{tmp.delete();}
    }
    static void copy(OutputStream stream,long left,DataInputStream in,byte[] hash)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buffer=new byte[65536];
        long size=left;
        while(left>0){
            if(canceled)throw new IOException();
            int n=in.read(buffer,0,(int)Math.min(left,buffer.length));
            if(n<=0)throw new EOFException();
            digest.update(buffer,0,n);stream.write(buffer,0,n);left-=n;
            Transfer t=transfer;
            if(t!=null){
                Transfer next=new Transfer(t.done,t.total,Math.min(0.99,1.0-left/(double)size));
                if(t.percent!=next.percent)publish(next);
            }
        }
        if(!MessageDigest.isEqual(hash,digest.digest()))throw new IOException("Checksum mismatch");
    }
}
