package ca.musicsync.player;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

// Passive socket. The regular transfer code still owns authentication, TLS and storage.
public final class WifiListener extends Service {
    static final String CHANNEL="instant-sync";
    static final int PORT=43829;
    static volatile boolean listening;
    static boolean enabled(Context c){
        return Wireless.paired(c)&&Wireless.permissions(c)&&Wireless.prefs(c).getBoolean("instant",true);
    }
    static void ensure(Context c){
        if(listening||!enabled(c))return;
        try{c.startForegroundService(new Intent(c,WifiListener.class));}
        catch(RuntimeException ex){android.util.Log.w("MusicSync","Listener launch deferred",ex);}
    }
    public static class Boot extends BroadcastReceiver {
        public void onReceive(Context c,Intent intent){
            if(Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())||Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction()))ensure(c);
        }
    }
    final Handler main=new Handler(Looper.getMainLooper());
    ConnectivityManager cm;
    Network active;
    volatile DatagramSocket socket;
    boolean registered;
    final LinkedHashSet<String> seen=new LinkedHashSet<>();
    public IBinder onBind(Intent i){return null;}
    static void createChannel(Context c){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        NotificationChannel channel=new NotificationChannel(CHANNEL,"Synchronisation Wi-Fi",NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null,null);channel.enableVibration(false);channel.setShowBadge(false);
        channel.setDescription("Masquer cette notification ne désactive pas la synchronisation.");
        nm.createNotificationChannel(channel);
    }
    public int onStartCommand(Intent i,int flags,int id){
        createChannel(this);
        Notification n=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.notification_note).setContentTitle("Music Sync")
            .setContentText("Synchro Wi-Fi")
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,Player.class),PendingIntent.FLAG_IMMUTABLE)).build();
        if(Build.VERSION.SDK_INT>=29)startForeground(2,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(2,n);
        if(!enabled(this)){stopSelf();return START_NOT_STICKY;}
        if(!registered){
            cm=getSystemService(ConnectivityManager.class);
            NetworkRequest request=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
            cm.registerNetworkCallback(request,callback,main);registered=true;listening=true;
        }
        return START_STICKY;
    }
    final ConnectivityManager.NetworkCallback callback=new ConnectivityManager.NetworkCallback(){
        public void onAvailable(Network network){
            NetworkCapabilities caps=cm.getNetworkCapabilities(network);
            if(caps==null || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P))return;
            if(network.equals(active))return;
            closeSocket();active=network;
            listen.run();
            // Allow DHCP to finish before asking for anything missed while away.
            main.postDelayed(reconnect,2500);
        }
        public void onLost(Network network){if(network.equals(active))closeSocket();}
    };
    final Runnable reconnect=()->{
        if(active!=null&&enabled(this)&&!Wireless.busy.get())Wireless.start(this,false,null);
    };
    final Runnable request=new Runnable(){
        public void run(){
            if(active==null||!enabled(WifiListener.this))return;
            if(!Wireless.start(WifiListener.this,false,null))main.postDelayed(this,1500);
        }
    };
    final Runnable listen=new Runnable(){
        public void run(){
            Network network=active;
            if(network==null || socket!=null || !enabled(WifiListener.this))return;
            DatagramSocket s=null;
            try{
                s=new DatagramSocket(PORT);
                boolean pinned=Wireless.bindDiscovery(cm,network,s);
                socket=s;
                final DatagramSocket bound=s;
                new Thread(()->receive(bound,network,pinned),"MusicSync-Signal").start();
            }catch(Exception ex){
                if(s!=null)s.close();
                socket=null;
                main.postDelayed(this,10000);
            }
        }
    };
    static boolean valid(byte[] data,byte[] key,long now)throws Exception{
        if(data.length!=64||ByteBuffer.wrap(data).getLong()!=0x4d757369634e6577L)return false;
        long time=ByteBuffer.wrap(data).getLong(8);
        if(time<now-120||time>now+120)return false;
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key,"HmacSHA256"));
        mac.update(data,0,32);
        return MessageDigest.isEqual(mac.doFinal(),Arrays.copyOfRange(data,32,64));
    }
    void receive(DatagramSocket bound,Network network,boolean pinned){
        try{
            String token=Wireless.prefs(this).getString("token","");
            if(token.length()!=64)return;
            byte[] key=new byte[32];
            for(int i=0;i<32;i++)key[i]=(byte)Integer.parseInt(token.substring(2*i,2*i+2),16);
            byte[] buffer=new byte[65];
            while(!bound.isClosed()){
                DatagramPacket packet=new DatagramPacket(buffer,buffer.length);
                bound.receive(packet);
                if(packet.getLength()!=64||!packet.getAddress().isSiteLocalAddress())continue;
                if(!pinned && !Wireless.localPeer(cm,network,packet.getAddress()))continue;
                byte[] data=Arrays.copyOf(buffer,64);
                if(!valid(data,key,System.currentTimeMillis()/1000))continue;
                String nonce=Wireless.hex(Arrays.copyOfRange(data,16,32));
                main.post(()->{
                    if(bound!=socket||!seen.add(nonce))return;
                    if(seen.size()>128)seen.remove(seen.iterator().next());
                    android.util.Log.i("MusicSync","Authenticated library change");
                    main.removeCallbacks(request);main.post(request);
                });
            }
        }catch(Exception ex){
            if(!bound.isClosed())android.util.Log.w("MusicSync","Signal listener interrupted",ex);
        }finally{
            bound.close();
            main.post(()->{if(socket==bound){socket=null;main.postDelayed(listen,5000);}});
        }
    }
    void closeSocket(){
        active=null;main.removeCallbacksAndMessages(null);
        DatagramSocket old=socket;socket=null;if(old!=null)old.close();
    }
    public void onDestroy(){
        listening=false;
        if(registered)cm.unregisterNetworkCallback(callback);
        closeSocket();super.onDestroy();
    }
}
