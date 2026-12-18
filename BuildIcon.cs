using System;
using System.IO;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

class BuildIcon {
    static Color ColorOf(string hex) {return ColorTranslator.FromHtml(hex);}
    static Bitmap Render(int size) {
        int n=size*4;
        using(var large=new Bitmap(n,n,PixelFormat.Format32bppArgb))
        using(var g=Graphics.FromImage(large)){
            g.SmoothingMode=SmoothingMode.AntiAlias;
            g.ScaleTransform(n/64f,n/64f);
            using(var tile=new GraphicsPath()){
                tile.AddArc(1,1,28,28,180,90);
                tile.AddArc(35,1,28,28,270,90);
                tile.AddArc(35,35,28,28,0,90);
                tile.AddArc(1,35,28,28,90,90);
                tile.CloseFigure();
                using(var b=new LinearGradientBrush(new Point(8,2),new Point(50,62),ColorOf("#1261CC"),ColorOf("#101B54"))) g.FillPath(b,tile);
            }
            // Paired notes with a mint return arrow.
            using(var mint=new SolidBrush(ColorOf("#59FFE0")))
            using(var pen=new Pen(mint,5.5f)){
                pen.StartCap=LineCap.Round;
                g.DrawArc(pen,9,9,36,36,170,92);
                g.FillPolygon(mint,new PointF[]{new PointF(23,2),new PointF(34,8),new PointF(23,17)});
            }
            g.FillPolygon(Brushes.White,new PointF[]{new PointF(21,23),new PointF(51,16),new PointF(51,43),new PointF(45,43),new PointF(45,25),new PointF(27,29),new PointF(27,48),new PointF(21,48)});
            g.FillEllipse(Brushes.White,10,41,17,14);
            g.FillEllipse(Brushes.White,34,36,17,14);
            var output=new Bitmap(size,size,PixelFormat.Format32bppArgb);
            using(var dest=Graphics.FromImage(output)){
                dest.InterpolationMode=InterpolationMode.HighQualityBicubic;
                dest.PixelOffsetMode=PixelOffsetMode.HighQuality;
                dest.DrawImage(large,0,0,size,size);
            }
            return output;
        }
    }
    static void Main(){
        int[] sizes={16,20,24,32,40,48,64,96,128,256};
        using(var writer=new BinaryWriter(File.Create("MusicSync.ico"))){
            writer.Write((short)0);writer.Write((short)1);writer.Write((short)sizes.Length);
            int offset=6+16*sizes.Length;
            foreach(int size in sizes) using(var img=Render(size)) using(var data=new MemoryStream()){
                if(size==256) img.Save("MusicSync.png",ImageFormat.Png);
                img.Save(data,ImageFormat.Png);
                writer.Write((byte)size);writer.Write((byte)size);writer.Write((short)0);
                writer.Write((short)1);writer.Write((short)32);
                writer.Write((int)data.Length);writer.Write(offset);
                long pos=writer.BaseStream.Position;
                writer.BaseStream.Position=offset;writer.Write(data.ToArray());
                offset+=(int)data.Length;writer.BaseStream.Position=pos;
            }
        }
    }
}
