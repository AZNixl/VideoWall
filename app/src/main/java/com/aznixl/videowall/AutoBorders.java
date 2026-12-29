package com.aznixl.videowall;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.*;

/** One low-priority sampler for the whole process. Only immutable fractions are cached. */
final class AutoBorders {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(()->{
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    },"WallBorders"));
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Map<WallVideoView,Uri> targets=new LinkedHashMap<>();
    private final android.util.LruCache<Uri,float[]> cache=new android.util.LruCache<>(96);
    private final Set<WallVideoView> bypass=new HashSet<>();
    private final Runnable pump=this::next;
    private Future<?> task;
    private Uri active;
    private int generation;
    private boolean resumed,enabled,queued;
    private final Runnable changed;
    AutoBorders(Runnable changed){this.changed=changed;}
    static boolean enabled(Context c){return c.getSharedPreferences("videowall",0).getBoolean("auto_borders",false);}
    static void set(Context c,boolean on){c.getSharedPreferences("videowall",0).edit().putBoolean("auto_borders",on).apply();}
    void resume(Context c){
        resumed=true;boolean on=enabled(c);
        if(enabled!=on)bypass.clear();enabled=on;
        if(!on){for(WallVideoView v:targets.keySet())clear(v);return;}
        schedule(900);
    }
    private void clear(WallVideoView v){if(v.trimX()!=0||v.trimY()!=0)v.trim(0,0);}
    void toggle(Context c){
        pause();set(c,!enabled(c));resume(c);changed.run();
    }
    void pause(){
        resumed=false;queued=false;generation++;ui.removeCallbacks(pump);
        if(task!=null)task.cancel(true);task=null;active=null;
    }
    void reset(){pause();targets.clear();cache.evictAll();bypass.clear();}
    void forget(WallVideoView v){targets.remove(v);bypass.remove(v);}
    void bypass(WallVideoView v){bypass.add(v);clear(v);}
    void bind(WallVideoView v,Uri uri){
        if(v==null||uri==null)return;
        Uri old=targets.put(v,uri);if(!uri.equals(old))bypass.remove(v);
        if(!enabled){clear(v);return;}
        if(bypass.contains(v))return;
        float[] hit=cache.get(uri);
        if(hit!=null)apply(v,hit);else schedule(1000);
    }
    private void apply(WallVideoView v,float[] result){
        if(!bypass.contains(v)&&(v.trimX()!=result[0]||v.trimY()!=result[1])){
            v.trim(result[0],result[1]);changed.run();
        }
    }
    private void schedule(long delay){
        if(resumed&&enabled&&active==null&&!queued){queued=true;ui.postDelayed(pump,delay);}
    }
    private void next(){
        queued=false;
        if(!resumed||!enabled||active!=null)return;
        for(Map.Entry<WallVideoView,Uri> e:targets.entrySet()){
            WallVideoView v=e.getKey();Uri uri=e.getValue();if(bypass.contains(v))continue;
            float[] hit=cache.get(uri);if(hit!=null){apply(v,hit);continue;}
            Context app=v.getContext().getApplicationContext();int epoch=generation;active=uri;
            task=worker.submit(()->{
                float[] data=null;
                try{data=BarSampler.sample(app,uri);}catch(RuntimeException ignored){}
                final float[] result=data;
                ui.post(()->{
                    if(epoch!=generation||!resumed||!enabled)return;
                    active=null;task=null;
                    if(result!=null)cache.put(uri,result);
                    for(Map.Entry<WallVideoView,Uri> entry:targets.entrySet())if(uri.equals(entry.getValue())){
                        if(result!=null)apply(entry.getKey(),result);else bypass.add(entry.getKey());
                    }
                    schedule(300);
                });
            });return;
        }
    }
}
