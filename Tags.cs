using System;
using System.IO;
using System.Text;
using System.Collections.Generic;
using System.Text.RegularExpressions;

static class Tags {
    static readonly Encoding Latin=Encoding.GetEncoding(28591);
    static int Read(byte[] b,int i) {
        return System.Net.IPAddress.NetworkToHostOrder(BitConverter.ToInt32(b,i));
    }
    static void Put(byte[] b,int i,int n) {
        BitConverter.GetBytes(System.Net.IPAddress.HostToNetworkOrder(n)).CopyTo(b,i);
    }
    static int Box(byte[] b,int start,int end,string key) {
        while(start<=end-8) {
            int n=Read(b,start);
            if(n<8 || n>end-start) break;
            if(Latin.GetString(b,start+4,4)==key) return start;
            start+=n;
        }
        return -1;
    }
    static string Text(byte[] b,int pos) {
        if(pos<0 || Read(b,pos)<24 || Latin.GetString(b,pos+12,4)!="data" ||
           Read(b,pos+8)!=Read(b,pos)-8 || Read(b,pos+16)!=1) return "";
        return Encoding.UTF8.GetString(b,pos+24,Read(b,pos)-24).TrimEnd((char)0);
    }
    static void Add(List<byte> extra,string key,byte[] value,int type) {
        byte[] tag=new byte[24+value.Length];
        Put(tag,0,tag.Length);
        Latin.GetBytes(key).CopyTo(tag,4);
        Put(tag,8,tag.Length-8);
        Latin.GetBytes("data").CopyTo(tag,12);
        Put(tag,16,type);
        value.CopyTo(tag,24);
        extra.AddRange(tag);
    }
    // Work only on the movie header. Leave audio offsets and total file size unchanged.
    static bool Fill(byte[] b, FileInfo file) {
        int udta=Box(b,8,b.Length,"udta");
        if(udta<0) return false;
        int meta=Box(b,udta+8,udta+Read(b,udta),"meta");
        if(meta<0) return false;
        int end=meta+Read(b,meta);
        int list=Box(b,meta+12,end,"ilst");
        if(list<0) return false;
        int free=list+Read(b,list);
        if(Box(b,free,end,"free")!=free) return false;
        Func<string,int> find=k=>Box(b,list+8,free,k);
        var extra=new List<byte>();
        string title=Path.GetFileNameWithoutExtension(file.Name);
        var prefix=Regex.Match(title,@"^(?:\d+-)?(\d{1,3})\s+");
        if(prefix.Success) title=title.Substring(prefix.Length);
        Action<string,string,string> fill=(key,sort,fallback)=>{
            if(find(key)>=0) return;
            string value=Text(b,find(sort));
            if(string.IsNullOrWhiteSpace(value)) value=fallback;
            if(!string.IsNullOrWhiteSpace(value)) Add(extra,key,Encoding.UTF8.GetBytes(value),1);
        };
        fill("\u00a9nam","sonm",title);
        fill("\u00a9ART","soar",file.Directory.Parent.Name);
        fill("\u00a9alb","soal",file.Directory.Name);
        int number;
        if(find("trkn")<0 && int.TryParse(prefix.Groups[1].Value,out number) && number>0) {
            byte[] track=new byte[8];
            Put(track,0,number);
            Add(extra,"trkn",track,0);
        }
        int left=Read(b,free)-extra.Count;
        if(extra.Count==0 || left<8) return false;
        Put(b,list,Read(b,list)+extra.Count);
        extra.CopyTo(b,free);
        Put(b,free+extra.Count,left);
        Latin.GetBytes("free").CopyTo(b,free+extra.Count+4);
        return true;
    }
    public static string Prepare(string input,string directory) {
        using(var src=File.OpenRead(input)) {
            var r=new BinaryReader(src);
            while(src.Position+8<=src.Length) {
                long start=src.Position;
                uint size=(uint)System.Net.IPAddress.NetworkToHostOrder(r.ReadInt32());
                string type=Encoding.ASCII.GetString(r.ReadBytes(4));
                if(size<8 || start+size>src.Length) break;
                if(type=="moov" && size<=32000000) {
                    src.Position=start;
                    byte[] header=r.ReadBytes((int)size);
                    if(!Fill(header,new FileInfo(input))) break;
                    Directory.CreateDirectory(directory);
                    string output=Path.Combine(directory,Path.GetFileName(input));
                    using(var dst=new FileStream(output,FileMode.CreateNew,FileAccess.Write)) {
                        src.Position=0;
                        src.CopyTo(dst);
                        dst.Position=start;
                        dst.Write(header,0,header.Length);
                    }
                    return output;
                }
                src.Position=start+size;
            }
        }
        return input;
    }
}
