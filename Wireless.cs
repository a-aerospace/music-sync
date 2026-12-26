using System;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Authentication;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using System.Drawing;

partial class MusicSync {
    const int port=43827;
    static readonly string wifiPath=Path.Combine(home,"wifi.bin");
    static readonly object transfer=new object();
    static volatile string wifiStatus="Wi-Fi off", pairing;
    static volatile bool wirelessBusy;
    static void LogWifi(string value){
        wifiStatus=value;
        try{File.WriteAllText(Path.Combine(home,"wifi-status.txt"),DateTime.Now+"  "+value);}catch(IOException){}
    }
    static void Pair(){
        if(File.Exists(wifiPath)){
            if(MessageBox.Show("Disconnect the paired Wi-Fi player? Music will stay on the phone.","Music Sync",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
            File.Delete(wifiPath);LogWifi("Wi-Fi off");return;
        }
        using(var form=new Form{Text="Pair Music Sync",ClientSize=new Size(470,215),StartPosition=FormStartPosition.CenterScreen,Font=new Font("Segoe UI",12)}){
            var code=new TextBox{Left=20,Top=94,Width=425,CharacterCasing=CharacterCasing.Upper};
            var ok=new Button{Text="Pair",Left=300,Top=148,Width=145,Height=46,DialogResult=DialogResult.OK};
            form.Controls.Add(new Label{Text="On the phone tap Wi-Fi sync, then Pair. Enter the four groups shown on that phone.",Left=20,Top=15,Width=430,Height=78});
            form.Controls.Add(code);form.Controls.Add(ok);form.AcceptButton=ok;
            if(form.ShowDialog()==DialogResult.OK){
                string pin=code.Text.Replace(" ","").Replace("-","");
                if(!System.Text.RegularExpressions.Regex.IsMatch(pin,"^[A-F0-9]{16}$")){MessageBox.Show("Enter all 16 letters and numbers.");return;}
                pairing=pin;LogWifi("Looking for the phone");
            }
        }
    }
    static byte[] RandomBytes(int n){var b=new byte[n];using(var rng=RandomNumberGenerator.Create())rng.GetBytes(b);return b;}
    static string Hex(byte[] b){return BitConverter.ToString(b).Replace("-","");}
    static byte[] Hash(byte[] b){using(var h=SHA256.Create())return h.ComputeHash(b);}
    static void Send(Stream s,byte[] bytes){s.Write(bytes,0,bytes.Length);}

    static void WifiSession(IPAddress address,string pin,bool batch){
        bool setup=pin!=null;
        byte[] identity=setup?RandomBytes(64):ProtectedData.Unprotect(File.ReadAllBytes(wifiPath),null,DataProtectionScope.CurrentUser);
        string expected=setup?pin:Hex(identity).Substring(0,64);
        byte[] fingerprint=null;
        using(var tcp=new TcpClient()){
            var pending=tcp.BeginConnect(address,port,null,null);
            if(!pending.AsyncWaitHandle.WaitOne(3000))return;
            tcp.EndConnect(pending);tcp.NoDelay=true;
            tcp.ReceiveTimeout=setup?100000:45000;tcp.SendTimeout=45000;
            using(var tls=new SslStream(tcp.GetStream(),false,(sender,cert,chain,errors)=>{
                if(cert==null)return false;
                fingerprint=Hash(cert.GetRawCertData());
                return Hex(fingerprint).StartsWith(expected,StringComparison.Ordinal);
            })){
                tls.AuthenticateAsClient("MusicSync",null,SslProtocols.Tls12,false);
                if(setup)Array.Copy(fingerprint,identity,32);
                tls.WriteByte((byte)(setup?1:2));tls.Write(identity,32,32);
                if(setup)LogWifi("Confirm on phone: "+Hex(Hash(identity)).Substring(0,8));
                if(tls.ReadByte()!=1)throw new IOException("Pairing declined or expired");
                if(setup){
                    if(pairing!=pin)return;
                    File.WriteAllBytes(wifiPath,ProtectedData.Protect(identity,null,DataProtectionScope.CurrentUser));
                    pairing=null;
                }
                lock(transfer)
                using(var wake=new TransferWakeLock()){
                    int copied=0,existing=0,conflicts=0;
                    var queue=new System.Collections.Generic.List<FileInfo>();
                    var offered=new System.Collections.Generic.HashSet<string>(StringComparer.OrdinalIgnoreCase);
                    foreach(string file in Songs(null)){
                        if(!File.Exists(wifiPath))return;
                        var f=new FileInfo(file);
                        if(!f.Exists)continue;
                        string relative=f.Directory.Parent.Name+"/"+f.Directory.Name+"/"+f.Name;
                        if(!offered.Add(relative))continue;
                        byte[] name=Encoding.UTF8.GetBytes(relative);
                        Send(tls,BitConverter.GetBytes(IPAddress.HostToNetworkOrder(name.Length)));Send(tls,name);
                        Send(tls,BitConverter.GetBytes(IPAddress.HostToNetworkOrder(f.Length)));
                        int answer=tls.ReadByte();
                        if(answer==0){existing++;continue;}
                        if(answer==2){conflicts++;continue;}
                        if(answer!=1)throw new IOException("Phone stopped the transfer");
                        wake.Start();
                        queue.Add(f);
                        if(batch)continue;
                        SendTrack(tls,f,0,0);
                        copied++;
                    }
                    Send(tls,new byte[4]);
                    if(batch){
                        Send(tls,BitConverter.GetBytes(IPAddress.HostToNetworkOrder(queue.Count)));
                        foreach(var next in queue){
                            if(!File.Exists(wifiPath))return;
                            SendTrack(tls,next,copied+1,queue.Count);
                            copied++;
                        }
                    }
                    if(tls.ReadByte()!=1)throw new IOException("Waiting for next check");
                    LogWifi("Copied "+copied+", already on phone "+existing+", conflicts "+conflicts);
                }
            }
        }
    }
    static void SendTrack(Stream tls,FileInfo f,int number,int total){
        string file=f.FullName;
        LogWifi("Sending "+(total>0?number+" / "+total+" - ":"")+f.Name);
        string stage=Path.Combine(home,Guid.NewGuid().ToString());
        string prepared=file.StartsWith(Path.Combine(music,@"iTunes\iTunes Media\Music\"),StringComparison.OrdinalIgnoreCase)?file:Tags.Prepare(file,stage);
        try{
            using(var input=File.OpenRead(prepared))using(var sha=SHA256.Create()){
                if(input.Length!=f.Length)throw new IOException("Source changed");
                Send(tls,sha.ComputeHash(input));input.Position=0;input.CopyTo(tls);
            }
        }finally{if(file!=prepared){File.Delete(prepared);Directory.Delete(stage);}}
        if(tls.ReadByte()!=1)throw new IOException("Phone did not confirm the file");
    }
    static void Discover(UdpClient udp,byte[] beacon,IPEndPoint endpoint){
        udp.Send(beacon,beacon.Length,endpoint);
        // Also announce to older players that transfer one track at a time.
        byte[] legacy=(byte[])beacon.Clone();legacy[9]=(byte)'1';
        udp.Send(legacy,legacy.Length,endpoint);
    }
    static bool Local(byte[] ip){
        return ip.Length==4 && (ip[0]==10 || (ip[0]==192&&ip[1]==168) || (ip[0]==172&&ip[1]>=16&&ip[1]<=31));
    }
    static int notifyPlayer;
    // Only the paired phone can authenticate a new-library signal.
    // No track names, stable identifiers or pairing credentials are sent.
    static byte[] ChangeSignal(){
        byte[] identity=ProtectedData.Unprotect(File.ReadAllBytes(wifiPath),null,DataProtectionScope.CurrentUser);
        byte[] secret=new byte[32];Array.Copy(identity,32,secret,0,32);
        byte[] packet=new byte[64];
        Encoding.ASCII.GetBytes("MusicNew").CopyTo(packet,0);
        long seconds=(DateTime.UtcNow.Ticks-621355968000000000L)/TimeSpan.TicksPerSecond;
        BitConverter.GetBytes(IPAddress.HostToNetworkOrder(seconds)).CopyTo(packet,8);
        RandomBytes(16).CopyTo(packet,16);
        using(var mac=new HMACSHA256(secret))mac.ComputeHash(packet,0,32).CopyTo(packet,32);
        return packet;
    }
    static void Announce(UdpClient udp,byte[] beacon,byte[] signal,IPAddress ip){
        if(signal!=null){
            try{udp.Send(signal,signal.Length,new IPEndPoint(ip,43829));}catch(SocketException){}
        }
        try{Discover(udp,beacon,new IPEndPoint(ip,port));}catch(SocketException){}
    }
    static void Wireless(){
        byte[] signal=null;
        int tries=0;
        IPAddress recent=null;
        string lastPin=null;
        DateTime until=DateTime.MinValue;
        if(File.Exists(wifiPath))LogWifi("Waiting for Wi-Fi check");
        while(true){
            try{
                string pin=pairing;
                if(pin!=lastPin){until=DateTime.UtcNow.AddMinutes(3);lastPin=pin;}
                if(pin!=null && DateTime.UtcNow>until){pairing=null;LogWifi("Pairing expired");continue;}
                if(pin==null&&!File.Exists(wifiPath)){signal=null;recent=null;Thread.Sleep(1000);continue;}
                if(pin==null && Interlocked.Exchange(ref notifyPlayer,0)!=0){
                    signal=ChangeSignal();tries=4;
                }
                if(pin!=null || tries<=0)signal=null;
                if(signal!=null)tries--;
                using(var udp=new UdpClient(0)){
                    udp.EnableBroadcast=true;udp.Client.ReceiveTimeout=1800;
                    byte[] beacon=Encoding.ASCII.GetBytes("MusicSync2"+(pin!=null?"P":"S")+Hex(RandomBytes(16)));
                    if(pin==null && recent!=null){
                        Announce(udp,beacon,signal,recent);
                    }
                    foreach(var nic in NetworkInterface.GetAllNetworkInterfaces()){
                        if(nic.OperationalStatus!=OperationalStatus.Up)continue;
                        var properties=nic.GetIPProperties();
                        if(properties.GatewayAddresses.Count==0)continue;
                        foreach(var entry in properties.UnicastAddresses){
                            var ip=entry.Address.GetAddressBytes();if(!Local(ip))continue;
                            byte[] mask=entry.IPv4Mask.GetAddressBytes();
                            for(int i=0;i<4;i++)ip[i]|=(byte)~mask[i];
                            Announce(udp,beacon,signal,new IPAddress(ip));
                        }
                    }
                    var remote=new IPEndPoint(IPAddress.Any,0);
                    byte[] reply=udp.Receive(ref remote);
                    if(!Local(remote.Address.GetAddressBytes()) || reply.Length!=beacon.Length)continue;
                    bool batch=reply[9]==(byte)'2';
                    if(!batch)beacon[9]=(byte)'1';
                    if(Hex(reply)!=Hex(beacon))continue;
                    wirelessBusy=true;
                    try{WifiSession(remote.Address,pin,batch);recent=remote.Address;signal=null;}finally{wirelessBusy=false;}
                }
            }catch(SocketException ex){if(ex.SocketErrorCode!=SocketError.TimedOut)LogWifi(ex.Message);}
            catch(Exception ex){LogWifi("Wi-Fi: "+ex.Message);}
            advertise.WaitOne(pairing!=null || signal!=null?500:2500);
        }
    }
}
