using System;
using System.IO;
using System.Collections.Generic;
using System.Threading;

partial class MusicSync {
    static readonly AutoResetEvent advertise=new AutoResetEvent(false);
    static volatile LibraryMonitor library;
    static int pendingUsb;
    static string[] Roots(){
        return new[]{
            Path.Combine(music,@"iTunes\iTunes Media\Music"),
            Path.Combine(music,@"Apple Music\Media\Apple Music"),
            Path.Combine(music,@"Apple Music\Media\Music")
        };
    }
    static IEnumerable<string> Songs(string source){
        LibraryMonitor current=library;
        if(source!=null || current==null)return Scan(source,null);
        return current.Snapshot();
    }
    static string MonitorStatus(){
        return library==null?"Starting":library.Status;
    }

    sealed class LibraryMonitor : IDisposable {
        sealed class Entry {
            public long length,stamp;
            public string id;
            public bool purchased;
        }
        static readonly StringComparer paths=StringComparer.OrdinalIgnoreCase;
        readonly AutoResetEvent wake=new AutoResetEvent(false);
        readonly ManualResetEvent initialized=new ManualResetEvent(false);
        readonly List<FileSystemWatcher> watchers=new List<FileSystemWatcher>();
        readonly string[] roots=Roots();
        readonly Thread worker;
        Dictionary<string,Entry> cache=new Dictionary<string,Entry>(paths),next;
        volatile string[] files=new string[0];
        volatile bool stopped,reconnect=true;
        bool retry;
        public volatile string Status="Checking music folders";
        public LibraryMonitor(){
            worker=new Thread(Loop){IsBackground=true,Name="Music folder monitor"};
            worker.Start();
        }
        public string[] Snapshot(){
            if(!initialized.WaitOne(30000))throw new IOException("Library scan still running");
            return files;
        }
        public bool Eligible(string path,bool extra,out string id){
            id=path;
            try{
                var info=new FileInfo(path);
                if(!info.Exists)return false;
                long stamp=info.LastWriteTimeUtc.Ticks,length=info.Length;
                Entry entry;
                if(!cache.TryGetValue(path,out entry)||entry.stamp!=stamp||entry.length!=length){
                    if(DateTime.UtcNow.Ticks-stamp<TimeSpan.TicksPerSecond*2){
                        retry=true;return false;
                    }
                    if(length==0)return false;
                    // Deny concurrent writers during the readiness and tag checks.
                    using(File.Open(path,FileMode.Open,FileAccess.Read,FileShare.Read)){
                        bool ok=extra || Purchased(path,out id);
                        entry=new Entry{length=length,stamp=stamp,purchased=ok,id=id};
                    }
                }
                next[path]=entry;
                id=entry.id;
                return entry.purchased;
            }catch(IOException){retry=true;return false;}
            catch(UnauthorizedAccessException){return false;}
        }
        bool Relevant(string path){
            foreach(string root in roots){
                if(paths.Equals(path,root)||path.StartsWith(root+"\\",StringComparison.OrdinalIgnoreCase)||
                    root.StartsWith(path+"\\",StringComparison.OrdinalIgnoreCase))return true;
            }
            return paths.Equals(path,Path.Combine(home,"extra-tracks.txt"))||paths.Equals(path,Path.Combine(home,"include-mp3"));
        }
        void OnChange(object sender,FileSystemEventArgs e){
            var moved=e as RenamedEventArgs;
            if(Relevant(e.FullPath)||(moved!=null&&Relevant(moved.OldFullPath)))wake.Set();
        }
        void Watch(string dir,string filter,bool recursive){
            var w=new FileSystemWatcher(dir,filter);
            watchers.Add(w);
            w.IncludeSubdirectories=recursive;
            w.NotifyFilter=NotifyFilters.FileName|NotifyFilters.DirectoryName|NotifyFilters.LastWrite|NotifyFilters.Size;
            w.Changed+=OnChange;w.Created+=OnChange;w.Deleted+=OnChange;w.Renamed+=OnChange;
            w.Error+=delegate{reconnect=true;wake.Set();};
            w.EnableRaisingEvents=true;
        }
        void CloseWatchers(){
            foreach(var w in watchers)w.Dispose();
            watchers.Clear();
        }
        void Refresh(){
            if(reconnect){
                CloseWatchers();reconnect=false;
                // Watching the parent also catches a new or replaced library tree.
                try{
                    Watch(music,"*",true);
                    Watch(home,"extra-tracks.txt",false);
                    Watch(home,"include-mp3",false);
                }catch(IOException){reconnect=true;}
                catch(UnauthorizedAccessException){reconnect=true;}
                catch(ArgumentException){reconnect=true;}
                cache.Clear();
            }
            retry=false;
            next=new Dictionary<string,Entry>(paths);
            var found=new List<string>(Scan(null,this));
            bool changed=found.Count!=files.Length;
            if(!changed)for(int i=0;i<files.Length;i++){
                Entry before,after;
                if(!paths.Equals(found[i],files[i])||!cache.TryGetValue(files[i],out before)||
                    !next.TryGetValue(found[i],out after)||before!=after){changed=true;break;}
            }
            bool additions=false;
            if(changed)foreach(string file in found){
                Entry before;
                if(!cache.TryGetValue(file,out before)||before!=next[file]){additions=true;break;}
            }
            cache=next;
            files=found.ToArray();
            Status=files.Length+" eligible tracks"+(reconnect?" (watch unavailable, polling)":"")+(retry?" (waiting for downloads)":"");
            initialized.Set();
            if(changed){
                Interlocked.Exchange(ref pendingUsb,1);
                if(additions)Interlocked.Exchange(ref notifyPlayer,1);
                advertise.Set();
            }
        }
        void Loop(){
            try{
                while(!stopped){
                    int delay;
                    try{
                        Refresh();
                        delay=retry?2000:reconnect?30000:300000;
                    }catch(Exception e){
                        Status="Retrying: "+e.Message;reconnect=true;delay=5000;
                    }
                    try{File.WriteAllText(Path.Combine(home,"library-status.txt"),DateTime.Now.ToString("s")+"  "+Status);}
                    catch(IOException){}catch(UnauthorizedAccessException){}
                    if(stopped)break;
                    if(wake.WaitOne(delay)&&!stopped){
                        // Batch bursts without letting a long download starve other tracks.
                        Thread.Sleep(400);wake.WaitOne(0);
                    }
                }
            }finally{CloseWatchers();}
        }
        public void Dispose(){
            stopped=true;wake.Set();
            worker.Join(1500);
        }
    }
}


