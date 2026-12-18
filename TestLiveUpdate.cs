using Microsoft.Win32;
using System;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using System.Security.Cryptography;

partial class MusicSync {
    static readonly string home=Directory.CreateDirectory(Path.Combine(Path.GetTempPath(),"MusicSync-"+Guid.NewGuid())).FullName;
    [STAThread] static void Main(string[] args){
        try{
            var expected=new Version(args[0]+".0");
            var token=Environment.GetEnvironmentVariable("GH_TOKEN");
            File.WriteAllBytes(credential,ProtectedData.Protect(Encoding.UTF8.GetBytes(token),null,DataProtectionScope.CurrentUser));
            using(var key=Registry.CurrentUser.CreateSubKey(startup))
            using(var menu=new ContextMenuStrip()){
                key.SetValue("MusicSync","previous");
                UpdateMenu(menu);
                using(updates){
                    for(int i=0;i<120 && (updateStatus=="Automatic updates off" || updateStatus=="Checking GitHub");i++)Thread.Sleep(1000);
                    Console.WriteLine(updateStatus);
                    if(typeof(MusicSync).Assembly.GetName().Version==expected){
                        if(updateStatus!="Up to date" || (string)key.GetValue("MusicSync")!="previous")throw new Exception("Current version was not skipped");
                        return;
                    }
                    string folder=Path.Combine(home,"versions",expected.ToString());
                    string exe=Path.Combine(folder,"MusicSync.exe");
                    if((string)key.GetValue("MusicSync")!="\""+exe+"\"" || !File.Exists(exe) || !File.Exists(Path.Combine(folder,"MusicUsb.dll")))throw new Exception("Staging or startup selection failed");
                    CheckUpdates(null);
                    if(updateStatus!=expected+" ready for next sign-in" || Directory.GetDirectories(Path.Combine(home,"versions")).Length!=1)throw new Exception("Repeat check failed");
                }
            }
        }finally{
            Registry.CurrentUser.DeleteSubKey(startup,false);
            Directory.Delete(home,true);
        }
    }
}
