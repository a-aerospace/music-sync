using System;
using System.IO;
using System.Threading;
using System.Diagnostics;

class MonitorTest {
    static int Main(string[] args){
        try{MusicSync.TestFolderEvents(args[0]);return 0;}
        catch(Exception e){Console.Error.WriteLine(e);return 1;}
    }
}
partial class MusicSync {
    static void Expect(int count,string scenario){
        var timer=Stopwatch.StartNew();
        while(library.Snapshot().Length!=count){
            if(timer.ElapsedMilliseconds>7000)throw new Exception(scenario+" failed: "+library.Status);
            Thread.Sleep(50);
        }
        Console.WriteLine(scenario+" -> "+count+" in "+timer.ElapsedMilliseconds+" ms");
    }
    public static void TestFolderEvents(string fixture){
        string temp=Path.Combine(Path.GetTempPath(),"MusicSync-test-"+Guid.NewGuid().ToString("N"));
        home=Path.Combine(temp,"app");music=Path.Combine(temp,"music");
        Directory.CreateDirectory(home);Directory.CreateDirectory(music);
        string album=Path.Combine(Roots()[0],"Test","Album");
        string file=Path.Combine(album,"test.m4a");
        string extra=Path.Combine(album,"sample.mp3");
        string list=Path.Combine(home,"extra-tracks.txt");
        using(library=new LibraryMonitor()){
            Expect(0,"Empty startup");
            Directory.CreateDirectory(album);
            File.Copy(fixture,file+".tmp");
            File.Move(file+".tmp",file);
            Expect(1,"Download renamed");
            if(!advertise.WaitOne(1000) || pendingUsb!=1)throw new Exception("Missing wake signal");
            File.Copy(file,Path.Combine(album,"dup.m4a"));
            Thread.Sleep(800);
            Expect(1,"Store ID duplicate");
            File.Delete(Path.Combine(album,"dup.m4a"));
            Directory.Move(album,album+"-renamed");
            Thread.Sleep(1200);
            if(!library.Snapshot()[0].Contains("-renamed"))throw new Exception("Directory rename missed");
            Directory.Move(album+"-renamed",album);
            File.Delete(file);
            Expect(0,"Removal");
            using(var src=File.OpenRead(fixture))
            using(var dst=File.Open(file,FileMode.Create,FileAccess.Write,FileShare.Read)){
                src.CopyTo(dst);dst.Flush();
                Thread.Sleep(3000);
                Expect(0,"Still open for writing");
            }
            Expect(1,"Write completed");
            File.WriteAllText(extra,"test");
            File.SetLastWriteTimeUtc(extra,DateTime.UtcNow.AddMinutes(-1));
            Thread.Sleep(700);Expect(1,"Unlisted MP3 excluded");
            File.WriteAllText(list,@"Test\Album\sample.mp3");
            Expect(2,"MP3 list changed");
            File.Delete(list);Expect(1,"MP3 list removed");
            string flag=Path.Combine(home,"include-mp3");
            File.WriteAllText(flag,"");
            Expect(2,"Enable all iTunes MP3s");
            string incoming=Directory.CreateDirectory(Path.Combine(temp,"Incoming")).FullName;
            File.Copy(extra,Path.Combine(incoming,"new.MP3"));
            string moved=Path.Combine(Roots()[0],"New album");
            Directory.Move(incoming,moved);
            Expect(3,"Moved album directly under Music");
            File.Copy(extra,Path.Combine(Roots()[0],"loose.mp3"));
            Expect(4,"Loose MP3");
            File.Delete(flag);Expect(1,"Disable all MP3s");
            File.Delete(Path.Combine(Roots()[0],"loose.mp3"));
            File.Delete(Path.Combine(moved,"new.MP3"));Directory.Delete(moved);
            File.Delete(extra);File.Delete(file);
            Expect(0,"Source removed");
            string apple=Path.Combine(Roots()[1],"Test","Album");
            Directory.CreateDirectory(apple);
            File.Copy(fixture,Path.Combine(apple,"apple.m4a"));
            Expect(1,"Apple Music folder created");
            File.Delete(Path.Combine(apple,"apple.m4a"));
        }
        // Only remove known test files and empty directories.
        File.Delete(Path.Combine(home,"library-status.txt"));
        foreach(string dir in new[]{album,Path.Combine(Roots()[1],"Test","Album"),home}){
            var d=new DirectoryInfo(dir);
            while(d!=null && !d.FullName.Equals(temp,StringComparison.OrdinalIgnoreCase) && d.Exists && d.GetFileSystemInfos().Length==0){
                d.Delete();d=d.Parent;
            }
        }
        Directory.Delete(temp);
    }
}
