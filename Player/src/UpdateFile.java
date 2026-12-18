package ca.musicsync.player;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

// Only the system installer receives temporary read access to this single file.
public final class UpdateFile extends ContentProvider {
    static final Uri URI=Uri.parse("content://ca.musicsync.player.update/MusicSyncPlayer.apk");
    static final String TYPE="application/vnd.android.package-archive";
    static File file(Context c){return new File(c.getFilesDir(),"MusicSyncPlayer.apk");}
    public boolean onCreate(){return true;}
    public String getType(Uri uri){return URI.equals(uri)?TYPE:null;}
    public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!URI.equals(uri)||!"r".equals(mode))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(getContext()),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
        if(!URI.equals(uri))return null;
        if(columns==null)columns=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor cursor=new MatrixCursor(columns);
        MatrixCursor.RowBuilder row=cursor.newRow();
        File f=file(getContext());
        for(String col:columns){
            if(OpenableColumns.DISPLAY_NAME.equals(col))row.add(f.getName());
            else if(OpenableColumns.SIZE.equals(col))row.add(f.length());
            else row.add(null);
        }
        return cursor;
    }
    public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    public int delete(Uri uri,String s,String[] args){throw new UnsupportedOperationException();}
    public int update(Uri uri,ContentValues values,String s,String[] args){throw new UnsupportedOperationException();}
}
