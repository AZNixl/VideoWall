package com.aznixl.videowall;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.LruCache;

/** Keep extraction serialized and bounded; UI never waits for a frame or release. */
final class FrameReader {
    private final Context context;
    private MediaMetadataRetriever reader;
    private Uri source;
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(6*1024*1024){
        @Override protected int sizeOf(String key,Bitmap b){return b.getByteCount();}
    };
    FrameReader(Context c){context=c.getApplicationContext();}
    private void open(Uri uri){
        if(reader!=null&&uri.equals(source))return;
        close();reader=new MediaMetadataRetriever();reader.setDataSource(context,uri);source=uri;
    }
    void close(){if(reader!=null)try{reader.release();}catch(Exception ignored){}reader=null;source=null;}
    long duration(Uri uri){try{open(uri);return Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));}catch(Exception e){close();return 0;}}
    Bitmap frame(Uri uri,long ms,boolean exact){
        String key=uri+"#"+ms+"/"+exact;
        Bitmap hit=cache.get(key);if(hit!=null)return hit;
        try{
            open(uri);int mode=exact?MediaMetadataRetriever.OPTION_CLOSEST:MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
            Bitmap raw=Build.VERSION.SDK_INT>=27?reader.getScaledFrameAtTime(ms*1000L,mode,256,160):reader.getFrameAtTime(ms*1000L,mode);
            if(raw==null)return null;
            double scale=Math.min(256d/raw.getWidth(),160d/raw.getHeight());
            if(scale<1){Bitmap small=Bitmap.createScaledBitmap(raw,Math.max(1,(int)(raw.getWidth()*scale)),Math.max(1,(int)(raw.getHeight()*scale)),true);
                if(small!=raw)raw.recycle();raw=small;}
            cache.put(key,raw);return raw;
        }catch(RuntimeException e){close();return null;}
    }
}
