package com.aznixl.videowall;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Build;

/** One worker, no seek on live players. */
final class BarSampler {
    static float[] sample(Context context,android.net.Uri source){
        MediaMetadataRetriever m=new MediaMetadataRetriever();
        try{
            m.setDataSource(context,source);
            long ms=Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if(ms<1000)return null;
            BorderScan scan=null;int[] pixels=null;int w=0,h=0;
            for(int pct:new int[]{13,31,49,67,85}){
                if(Thread.currentThread().isInterrupted())return null;
                Bitmap frame=null;
                try{
                    int mode=MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                    if(Build.VERSION.SDK_INT>=27)frame=m.getScaledFrameAtTime(ms*pct*10,mode,384,384);
                    else frame=m.getFrameAtTime(ms*pct*10,mode);
                    if(frame==null)continue;
                    if(Math.max(frame.getWidth(),frame.getHeight())>384){
                        float s=384f/Math.max(frame.getWidth(),frame.getHeight());
                        Bitmap small=Bitmap.createScaledBitmap(frame,Math.max(1,Math.round(frame.getWidth()*s)),Math.max(1,Math.round(frame.getHeight()*s)),true);
                        if(small!=frame)frame.recycle();frame=small;
                    }
                    if(scan==null){w=frame.getWidth();h=frame.getHeight();scan=new BorderScan(w,h);pixels=new int[w*h];}
                    if(frame.getWidth()!=w||frame.getHeight()!=h)continue;
                    frame.getPixels(pixels,0,w,0,0,w,h);scan.add(pixels);
                }finally{if(frame!=null)frame.recycle();}
            }
            return scan==null?null:scan.result();
        }catch(Exception e){return null;}finally{try{m.release();}catch(Exception ignored){}}
    }
}
