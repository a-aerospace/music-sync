using System;
using System.IO;
using System.IO.Compression;
using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

partial class MusicSync {
    const string api="https://api.github.com/repos/a-aerospace/music-sync/releases/";
#if UPDATE_TEST
    static readonly string startup=@"Software\MusicSyncTest-"+Guid.NewGuid();
#else
    const string startup=@"Software\Microsoft\Windows\CurrentVersion\Run";
#endif
    static string disabled=Path.Combine(home,"updates-off.txt");
    static volatile string updateStatus="Automatic checks enabled";
    static int checking;
    static readonly object updateLock=new object();
    static int generation;
    static System.Threading.Timer updates;
    class Release { public string tag_name {get;set;} public Asset[] assets {get;set;} }
    class Asset { public long id {get;set;} public string name {get;set;} public string digest {get;set;} }
    static byte[] Download(string path,bool binary) {
        // The legacy .NET Framework target can reject SystemDefault during HTTPS setup.
        ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
        Uri url=new Uri(api+path);
        for(int i=0;i<3;i++){
            var req=(HttpWebRequest)WebRequest.Create(url);
            req.AllowAutoRedirect=false;
            req.UserAgent="MusicSync-Windows";
            req.Timeout=req.ReadWriteTimeout=30000;
            req.Accept=binary?"application/octet-stream":"application/vnd.github+json";
            using(var res=(HttpWebResponse)req.GetResponse()){
                if(res.StatusCode==HttpStatusCode.Found && binary){
                    url=new Uri(res.Headers["Location"]);
                    if(url.Scheme!="https" || !url.Host.EndsWith(".githubusercontent.com",StringComparison.OrdinalIgnoreCase))throw new InvalidDataException();
                    continue;
                }
                if(res.StatusCode!=HttpStatusCode.OK)throw new InvalidDataException();
                using(var input=res.GetResponseStream())using(var buf=new MemoryStream()){
                    byte[] b=new byte[16384]; int n;
                    while((n=input.Read(b,0,b.Length))>0){
                        if(buf.Length+n>8388608)throw new InvalidDataException();
                        buf.Write(b,0,n);
                    }
                    return buf.ToArray();
                }
            }
        }
        throw new InvalidDataException();
    }
    static void Unpack(byte[] data,string digest,string dir,Version version){
        using(var hash=SHA256.Create()){
            string actual="sha256:"+BitConverter.ToString(hash.ComputeHash(data)).Replace("-","").ToLowerInvariant();
            if(actual!=digest)throw new InvalidDataException("Invalid digest");
        }
        using(var zip=new ZipArchive(new MemoryStream(data),ZipArchiveMode.Read)){
            foreach(string name in new[]{"MusicSync.exe","MusicUsb.dll"}){
                var entry=zip.GetEntry(name);
                if(entry==null || entry.Length<1 || entry.Length>16777216)throw new InvalidDataException();
                using(var src=entry.Open())using(var dest=new FileStream(Path.Combine(dir,name),FileMode.CreateNew))src.CopyTo(dest);
            }
        }
        var info=FileVersionInfo.GetVersionInfo(Path.Combine(dir,"MusicSync.exe"));
        if(new Version(info.FileVersion)!=version)throw new InvalidDataException("Version mismatch");
    }
    static void CheckUpdates(object state){
        if(Interlocked.Exchange(ref checking,1)!=0)return;
        int current=generation;
        string dir=null;
        try{
            if(File.Exists(disabled))return;
            updateStatus="Checking GitHub";
            var release=new System.Web.Script.Serialization.JavaScriptSerializer().Deserialize<Release>(Encoding.UTF8.GetString(Download("latest",false)));
            Version v;
            if(!release.tag_name.StartsWith("v") || !Version.TryParse(release.tag_name.Substring(1),out v))throw new InvalidDataException();
            if(v.Revision<0)v=new Version(v.Major,v.Minor,Math.Max(0,v.Build),0);
            if(v<=typeof(MusicSync).Assembly.GetName().Version){updateStatus="Up to date";return;}
            var asset=Array.Find(release.assets,a=>a.name=="MusicSync.zip");
            if(asset==null || asset.id<=0)throw new InvalidDataException();
            string folder=Path.Combine(home,"versions",v.ToString());
            string exe=Path.Combine(folder,"MusicSync.exe");
            using(var run=Registry.CurrentUser.OpenSubKey(startup,true)){
                string old=run.GetValue("MusicSync") as string;
                if(old==null)return;
                if(old!="\""+exe+"\""){
                    var bytes=Download("assets/"+asset.id,true);
                    dir=Directory.CreateDirectory(Path.Combine(home,"versions",Guid.NewGuid().ToString())).FullName;
                    Unpack(bytes,asset.digest,dir,v);
                    lock(updateLock){
                        if(current!=generation || (string)run.GetValue("MusicSync")!=old)return;
                        if(Directory.Exists(folder))Directory.Move(folder,folder+"-"+Guid.NewGuid());
                        Directory.Move(dir,folder); dir=null;
                        run.SetValue("MusicSync","\""+exe+"\"");
                    }
                }
                updateStatus=v+" ready for next sign-in";
            }
        }
#if UPDATE_TEST
        catch(Exception e){updateStatus=e.GetType().Name+" "+e.Message;}
#else
        catch(WebException){updateStatus="GitHub unavailable - will retry";}
        catch(Exception){updateStatus="Update failed verification or installation";}
#endif
        finally{
            if(dir!=null)try{Directory.Delete(dir,true);}catch{}
            if(File.Exists(disabled))updateStatus="Automatic updates off";
            Interlocked.Exchange(ref checking,0);
        }
    }
    static void DisableUpdates(){
        lock(updateLock){
            generation++;
            File.WriteAllText(disabled,"off");
            updateStatus="Automatic updates off";
        }
    }
    static void UpdateMenu(ContextMenuStrip menu){
        var item=new ToolStripMenuItem("Updates "+typeof(MusicSync).Assembly.GetName().Version);
        menu.Items.Add(item);
        var label=item.DropDownItems.Add(updateStatus);
        label.Enabled=false;
        try{File.Delete(Path.Combine(home,"github.dpapi"));}catch(IOException){}catch(UnauthorizedAccessException){}
        if(File.Exists(disabled))updateStatus="Automatic updates off";
        var toggle=new ToolStripMenuItem("Automatic checks");
        item.DropDownItems.Add(toggle);
        toggle.Click+=delegate{
            if(!File.Exists(disabled)){DisableUpdates();return;}
            lock(updateLock){
                generation++;
                File.Delete(disabled);
                updateStatus="Automatic checks enabled";
            }
            ThreadPool.QueueUserWorkItem(CheckUpdates);
        };
        var check=item.DropDownItems.Add("Check now",null,delegate{ThreadPool.QueueUserWorkItem(CheckUpdates);});
        item.DropDownOpening+=delegate{
            label.Text=updateStatus;
            check.Enabled=toggle.Checked=!File.Exists(disabled);
        };
        updates=new System.Threading.Timer(CheckUpdates,null,15000,21600000);
    }
}
