using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using System.Drawing;
using System.Collections.Generic;
using Microsoft.Win32;

partial class MusicSync {
    // The synchronous transfer worker owns the request; never hold it while idle.
    sealed class TransferWakeLock : IDisposable {
        const uint Continuous=0x80000000, SystemRequired=1;
        [DllImport("kernel32.dll",ExactSpelling=true)]
        static extern uint SetThreadExecutionState(uint flags);
        uint previous;
        public void Start(){
            if(previous==0)previous=SetThreadExecutionState(Continuous|SystemRequired);
        }
        public void Dispose(){
            if(previous!=0)SetThreadExecutionState(previous|Continuous);
            previous=0;
        }
    }

    static string home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"MusicSync");
    static string config = Path.Combine(home,"phone.txt");
    static string music = Environment.GetFolderPath(Environment.SpecialFolder.MyMusic);
    static string status = "Waiting for phone";

    static NotifyIcon icon;
    static volatile bool running;
    static volatile string target;
    static void Report(string s) {
        status=s;
        File.WriteAllText(Path.Combine(home,"status.txt"),DateTime.Now+"  "+s);
        if(icon!=null) icon.Text=s.Substring(0,Math.Min(63,s.Length));
    }
    static bool Purchased(string file,out string id) {
        id=file;
        using(var r=new BinaryReader(File.OpenRead(file))) {
            while(r.BaseStream.Position+8<=r.BaseStream.Length) {
                long start=r.BaseStream.Position;
                uint size=(uint)System.Net.IPAddress.NetworkToHostOrder(r.ReadInt32());
                string type=Encoding.ASCII.GetString(r.ReadBytes(4));
                if(size<8 || start+size>r.BaseStream.Length) break;
                if(type=="moov") {
                    if(size>32000000) return false;
                    string meta=Encoding.ASCII.GetString(r.ReadBytes((int)size-8));
                    int pos=meta.IndexOf("cnID",StringComparison.Ordinal);
                    if(pos>=4 && pos+24<=meta.Length && meta.Substring(pos+8,4)=="data") {
                        r.BaseStream.Position=start+8+pos+20;
                        id=BitConverter.ToString(r.ReadBytes(4));
                    }
                    return meta.Contains("mp4a") && meta.Contains("purd") && meta.Contains("cnID")
                        && !meta.Contains("drms") && !meta.Contains("enca");
                }
                r.BaseStream.Position=start+size;
            }
        }
        return false;
    }
    static IEnumerable<string> Scan(string source,LibraryMonitor monitor) {
        var seen=new HashSet<string>();
        string id;
        foreach(string root in source!=null ? new[]{source} : Roots()) {
            if(!Directory.Exists(root)) continue;
            foreach(string file in Directory.EnumerateFiles(root,"*.m4a",SearchOption.AllDirectories))
                if((monitor!=null ? monitor.Eligible(file,false,out id) : (DateTime.UtcNow-File.GetLastWriteTimeUtc(file)).TotalSeconds>10 && Purchased(file,out id)) && seen.Add(id)) yield return file;
        }
        // Keep MP3 access confined to the local iTunes library.
        string list=Path.Combine(home,"extra-tracks.txt");
        if(source==null && File.Exists(Path.Combine(home,"include-mp3"))){
            foreach(string file in Mp3Files(new DirectoryInfo(Roots()[0])))
                if(monitor!=null?monitor.Eligible(file,true,out id):File.GetLastWriteTimeUtc(file)<DateTime.UtcNow.AddSeconds(-10))yield return file;
            yield break;
        }
        if(source==null && File.Exists(list)){
            string root=Path.Combine(music,@"iTunes\iTunes Media\Music");
            var extras=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach(string line in File.ReadAllLines(list)){
                string[] parts=line.Split('\\');
                if(parts.Length!=3 || !line.EndsWith(".mp3",StringComparison.OrdinalIgnoreCase))continue;
                string file=root;
                bool valid=true;
                foreach(string part in parts){
                    if(part.Length==0 || part.Trim()!=part || part.EndsWith(".") || part.IndexOfAny(Path.GetInvalidFileNameChars())>=0){valid=false;break;}
                    file=Path.Combine(file,part);
                    if((!Directory.Exists(file)&&!File.Exists(file))||(File.GetAttributes(file)&FileAttributes.ReparsePoint)!=0){valid=false;break;}
                }
                if(valid && File.Exists(file) && extras.Add(file) && (monitor!=null?monitor.Eligible(file,true,out id):(DateTime.UtcNow-File.GetLastWriteTimeUtc(file)).TotalSeconds>10))yield return file;
            }
        }
    }
    static IEnumerable<string> Mp3Files(DirectoryInfo dir){
        if(!dir.Exists || (dir.Attributes&FileAttributes.ReparsePoint)!=0)yield break;
        foreach(var file in dir.EnumerateFiles("*.mp3"))
            if(file.Extension.Equals(".mp3",StringComparison.OrdinalIgnoreCase)&&(file.Attributes&FileAttributes.ReparsePoint)==0)
                yield return file.FullName;
        foreach(var child in dir.EnumerateDirectories())
            foreach(string path in Mp3Files(child))yield return path;
    }
    [DllImport("MusicUsb.dll",CharSet=CharSet.Unicode,ExactSpelling=true)]
    static extern int ConnectPhone(string path,out IntPtr session);
    [DllImport("MusicUsb.dll",ExactSpelling=true)]
    static extern int ClosePhone(IntPtr session);
    [DllImport("MusicUsb.dll",CharSet=CharSet.Unicode,ExactSpelling=true)]
    static extern int Song(IntPtr session,string artist,string album,string name,long length,string path);
    static void Sync(string source) {
        IntPtr session;
        ready=false;
        string selected=target;
        int hr=ConnectPhone(selected,out session);
        if(hr!=0) { Report("Waiting for phone - unlock and choose File transfer ("+hr.ToString("X8")+")"); return; }
        using(var wake=new TransferWakeLock())
        try {
            ready=true;
            int copied=0,present=0,conflicts=0;
            foreach(string file in Songs(source)) {
                var info=new FileInfo(file);
                if(!info.Exists)continue;
                string artist=info.Directory.Parent.Name, album=info.Directory.Name;
                int result=Song(session,artist,album,info.Name,info.Length,null);
                Marshal.ThrowExceptionForHR(result);
                if(result==1) { present++; continue; }
                if(result==2) { conflicts++; continue; }
                wake.Start();
                Report("Copying "+info.Name);
                string stage=Path.Combine(home,Guid.NewGuid().ToString());
                string prepared=file.StartsWith(Path.Combine(music,@"iTunes\iTunes Media\Music\"),StringComparison.OrdinalIgnoreCase)
                    ? file : Tags.Prepare(file,stage);
                try {
                    result=Song(session,artist,album,info.Name,info.Length,prepared);
                    Marshal.ThrowExceptionForHR(result);
                    if(result==0) copied++;
                    else if(result==1) present++;
                    else conflicts++;
                } finally {
                    if(prepared!=file) { File.Delete(prepared); Directory.Delete(stage); }
                }
            }
            Report("Copied "+copied+", already on phone "+present+", size conflicts "+conflicts);
        } finally { ClosePhone(session); }
    }
    static void Run(string source) {
        try { lock(transfer) Sync(source); }
        catch(Exception e) { Report("Sync paused - "+e.Message); }
        finally { running=false; }
    }
    // A hidden top-level window receives device-tree broadcasts even with no visible UI.
    sealed class DeviceListener : NativeWindow, IDisposable {
        readonly System.Windows.Forms.Timer retry=new System.Windows.Forms.Timer {Interval=1000};
        readonly System.Windows.Forms.Timer fallback=new System.Windows.Forms.Timer {Interval=30000};
        readonly System.Windows.Forms.Timer changes=new System.Windows.Forms.Timer {Interval=500};
        DateTime until;
        public DeviceListener() {
            retry.Tick+=delegate {
                if(DateTime.UtcNow>=until || (!running && ready)) retry.Stop();
                else if(!running) Tick();
            };
            fallback.Tick+=delegate { Tick(); };
            changes.Tick+=delegate {
                if(!running && !wirelessBusy && Interlocked.Exchange(ref pendingUsb,0)!=0)Tick();
            };
            changes.Start();
            CreateHandle(new CreateParams {Caption="Music Sync USB listener"});
            fallback.Start();
        }
        public void CheckConnection() {
            until=DateTime.UtcNow.AddSeconds(25);
            ready=false;
            Tick();
            retry.Start();
        }
        protected override void WndProc(ref Message m) {
            base.WndProc(ref m);
            // WM_DEVICECHANGE: device nodes changed, arrival or removal. Also handle resume.
            int code=unchecked((int)m.WParam.ToInt64());
            if((m.Msg==0x219 && (code==7 || code==0x8000 || code==0x8004)) ||
               (m.Msg==0x218 && (code==18 || code==7))) CheckConnection();
        }
        public void Dispose() {
            changes.Dispose();fallback.Dispose(); retry.Dispose(); DestroyHandle();
        }
    }
    static volatile bool ready;
    static void Tick() {
        if(running || wirelessBusy || string.IsNullOrEmpty(target)) return;
        running=true;
        Thread worker=new Thread(new ThreadStart(delegate { Run(null); }));
        worker.SetApartmentState(ApartmentState.STA);
        worker.Start();
    }
    static void PairUsb(bool showHelp) {
                dynamic explorer=Activator.CreateInstance(Type.GetTypeFromProgID("Shell.Application"));
                foreach(dynamic device in explorer.NameSpace(17).Items()) {
                    if(!((string)device.Path).ToLowerInvariant().Contains("usb#") || device.IsFileSystem) continue;
                    if(MessageBox.Show("Automatically copy downloaded Apple purchases to "+device.Name+" and start at sign-in?", "Music Sync",MessageBoxButtons.YesNo)!=DialogResult.Yes) continue;
                    File.WriteAllText(config,(string)device.Path);
                    target=(string)device.Path;
                    if(icon!=null) Tick();
                    return;
                }
        if(showHelp)MessageBox.Show("Connect the phone with USB and select File transfer.","Music Sync");
    }
    [STAThread] static void Main(string[] args) {
        Directory.CreateDirectory(home);
        bool first;
        using(var mutex=new Mutex(true,@"Local\ApplePurchaseMusicSync",out first)) {
            if(!first) return;
            if(args.Length>0 && args[0]=="scan") {
                File.WriteAllLines("scan.txt",Songs(args.Length>1 ? args[1] : null)); return;
            }
            if(args.Length>0 && args[0]=="once") { target=args[1]; Run(args[2]); return; }
            Application.EnableVisualStyles();
            string exe=Path.Combine(home,"MusicSync.exe");
            if(Application.StartupPath.StartsWith(Path.Combine(home,"versions")+"\\",StringComparison.OrdinalIgnoreCase))
                exe=Application.ExecutablePath;
            if(!string.Equals(exe,Application.ExecutablePath,StringComparison.OrdinalIgnoreCase)) {
                File.Copy(Path.Combine(Application.StartupPath,"MusicUsb.dll"),Path.Combine(home,"MusicUsb.dll"),true);
                File.Copy(Application.ExecutablePath,exe,true);
            }
            if(!File.Exists(config) && !File.Exists(wifiPath)) {
                PairUsb(false);
                if(!File.Exists(config)) Pair();
            }

            if(File.Exists(config))target=File.ReadAllText(config);
            else status="No USB phone paired";
            if(target==null && pairing==null && !File.Exists(wifiPath))return;
            Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run").SetValue("MusicSync","\""+exe+"\"");
            library=new LibraryMonitor();
            new Thread(Wireless){IsBackground=true}.Start();
            icon=new NotifyIcon {Icon=Icon.ExtractAssociatedIcon(Application.ExecutablePath),Text="Music Sync",Visible=true};
            var menu=new ContextMenuStrip();
            UpdateMenu(menu);
            string mp3Flag=Path.Combine(home,"include-mp3");
            var mp3=new ToolStripMenuItem("Sync all iTunes MP3s"){Checked=File.Exists(mp3Flag)};
            mp3.Click+=delegate{
                try{
                    if(mp3.Checked)File.Delete(mp3Flag);else File.WriteAllText(mp3Flag,"");
                    mp3.Checked=File.Exists(mp3Flag);
                }catch(IOException){Report("Could not change MP3 setting");}
                catch(UnauthorizedAccessException){mp3.Checked=File.Exists(mp3Flag);}
            };
            menu.Items.Add(mp3);
            menu.Items.Add("Status",null,delegate { MessageBox.Show("Library: "+MonitorStatus()+"\nWi-Fi: "+wifiStatus+"\nUSB: "+status,"Music Sync"); });
            menu.Items.Add("Pair or disconnect Wi-Fi",null,delegate { Pair(); });
            menu.Items.Add("Pair USB phone",null,delegate { PairUsb(true); });
            menu.Items.Add("Sync USB now",null,delegate { if(target==null)PairUsb(true);else Tick(); });
            menu.Items.Add("Forget phone and disable startup",null,delegate {
                DisableUpdates();
                Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run").DeleteValue("MusicSync",false);
                pairing=null;File.Delete(wifiPath); File.Delete(config); Application.Exit();
            });
            menu.Items.Add("Exit",null,delegate { Application.Exit(); });
            icon.ContextMenuStrip=menu;
            icon.DoubleClick+=delegate { MessageBox.Show("Library: "+MonitorStatus()+"\nWi-Fi: "+wifiStatus+"\nUSB: "+status,"Music Sync"); };
            using(var listener=new DeviceListener()) {
                listener.CheckConnection();
                Application.Run();
            }
            library.Dispose();
            updates.Dispose();
            icon.Visible=false;
            icon.Icon.Dispose();
            icon.Dispose();
        }
    }
}
