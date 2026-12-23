package com.aznixl.videowall;

import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 单文件实验页，不写入常规视频墙的进度和会话。 */
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.PlaybackException;

@androidx.media3.common.util.UnstableApi
public final class SliceActivity extends AppCompatActivity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private int n,focus;
    private long duration;
    private int budget, generation;
    private volatile boolean opened;
    private String stage="准备";
    private static final int MB=1024*1024;
    private static String memory(){
        Runtime r=Runtime.getRuntime();
        return (r.totalMemory()-r.freeMemory())/MB+"/"+r.maxMemory()/MB+" MB";
    }
    private void record(String event){
        stage=event;
        getSharedPreferences("slice_diag",0).edit().putString("last",event+" · "+n+" 路 · 堆 "+memory()+" · "+new java.util.Date()).apply();
    }
    private volatile long heartbeat;
    private volatile String operation="启动";
    private Thread watcher;
    private void watch(){
        heartbeat=SystemClock.uptimeMillis();
        Thread main=Looper.getMainLooper().getThread();
        watcher=new Thread(()->{
            long saved=-1;
            try{
                while(!Thread.currentThread().isInterrupted()){
                    Thread.sleep(500);
                    long stamp=heartbeat;
                    if(!opened || stamp==saved || SystemClock.uptimeMillis()-stamp<2000)continue;
                    saved=stamp;
                    StringBuilder trace=new StringBuilder(new java.util.Date()+" · "+operation+" · "+memory());
                    for(StackTraceElement frame:main.getStackTrace()){
                        trace.append("\n").append(frame);
                        if(trace.length()>1800)break;
                    }
                    getSharedPreferences("slice_diag",0).edit().putString("stall",trace.toString()).commit();
                }
            }catch(InterruptedException ignored){}
        },"SliceWatch");
        watcher.start();
    }
    static void diagnostics(android.app.Activity ctx){
        new Thread(()->{
            android.content.SharedPreferences sp=ctx.getSharedPreferences("slice_diag",0);
            StringBuilder msg=new StringBuilder("最近运行采样\n").append(sp.getString("last","暂无"));
            if(Build.VERSION.SDK_INT>=30)try{
                android.app.ActivityManager am=ctx.getSystemService(android.app.ActivityManager.class);
                boolean found=false;
                for(android.app.ApplicationExitInfo e:am.getHistoricalProcessExitReasons(null,0,8)){
                    int k=e.getReason();
                    msg.append("\n").append(new java.util.Date(e.getTimestamp())).append(" · ")
                       .append(k==6?"ANR":k==16?"应用更新":"原因 "+k);
                    if(k!=6 || found)continue;
                    try(java.io.InputStream in=e.getTraceInputStream()){
                        if(in==null)continue;
                        java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(in));
                        String line;int lines=0;
                        for(int j=0;j<4000 && (line=reader.readLine())!=null;j++){
                            if(line.startsWith("\"main\"")){found=true;msg.append("\n系统主线程：");}
                            if(!found)continue;
                            if(line.isEmpty()||lines>=22)break;
                            String t=line.trim();
                            if(t.startsWith("at ")||t.startsWith("native:")||t.startsWith("\"main\"")||t.startsWith("- waiting")){
                                msg.append("\n").append(t);lines++;
                            }
                        }
                    }catch(Exception ignored){}
                }
                if(!found)msg.append("\n系统未提供可读的 ANR 主线程栈");
            }catch(RuntimeException ignored){msg.append("\n退出记录不可用");}
            msg.append("\n\n最近主线程延迟采样（不等于 ANR）\n").append(sp.getString("stall","暂无"));
            ctx.runOnUiThread(()->{
                if(ctx.isFinishing()||ctx.isDestroyed())return;
                new MaterialAlertDialogBuilder(ctx).setTitle("切片诊断").setMessage(msg.toString())
                    .setNeutralButton("复制诊断",(d,w)->ctx.getSystemService(android.content.ClipboardManager.class)
                        .setPrimaryClip(android.content.ClipData.newPlainText("切片诊断",msg.toString())))
                    .setPositiveButton("关闭",null).show();
            });
        },"ReadExit").start();
    }
    private void audio(int i,boolean on){
        ExoPlayer p=engines[i];if(p==null||broken[i])return;
        p.setVolume(on?1f:0f);
        p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO,!on)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,true).build());
    }
    private boolean playing,seeking,foreground;
    private final boolean slice=true;
    private FrameLayout grid;
    private FrameLayout[] boxes;
    private WallVideoView[] views;
    private TextView[] labels;
    private TextView status,play;
    private SeekBar bar;
    private final ExoPlayer[] engines=new ExoPlayer[9];
    private final long[] first=new long[9], requested=new long[9];
    private final boolean[] broken=new boolean[9];
    private int dp(int v){ return WallUi.dp(this,v); }
    private TextView button(String name,View.OnClickListener click){
        TextView t=new TextView(this);
        t.setText(name); t.setTextSize(16); t.setTextColor(PlayerUi.TEXT);
        t.setGravity(Gravity.CENTER); t.setPadding(dp(10),0,dp(10),0); t.setMinHeight(dp(48));
        t.setBackground(WallUi.ripple(this,PlayerUi.BUTTON,10,PlayerUi.FOCUS));
        t.setOnClickListener(click); return t;
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        n=getIntent().getIntExtra("count",0);
        if(n<2 || n>9 || getIntent().getData()==null){finish();return;}
         views=new WallVideoView[n]; boxes=new FrameLayout[n];
        labels=new TextView[n]; 
        LinearLayout page=new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff000000);
        page.setOnApplyWindowInsetsListener((v,in)->{
            v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());return in;
        });
        LinearLayout top=new LinearLayout(this);
        top.addView(button("返回",v->finish()));
        status=button("准备中",null); top.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        play=button("播放",v->runWall(!playing));top.addView(play);
        top.addView(button("复位",v->{for(WallVideoView view:views)view.setMode(0);}));
        page.addView(top);
        grid=new FrameLayout(this);grid.setMotionEventSplittingEnabled(false);
        page.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        bar=new SeekBar(this);bar.setMax(10000);bar.setEnabled(false);
        bar.setContentDescription(slice ? "各段相对进度" : "公共进度");
        page.addView(bar,new LinearLayout.LayoutParams(-1,dp(48)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){seeking=true;}
            public void onStopTrackingTouch(SeekBar b){seeking=false;seekAll(b.getProgress());}
            public void onProgressChanged(SeekBar b,int p,boolean user){if(user&&!seeking)seekAll(p);}
        });
        for(int i=0;i<n;i++) add(i);
        grid.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            WallLayoutEngine.Plan plan=WallLayoutEngine.calculate(r-l,b-t,n,n,
                slice ? WallLayoutEngine.GRID : WallLayoutEngine.TOP_GRID,true,-1,null);
            for(int i=0;i<n;i++){
                WallLayoutEngine.Box q=plan.boxes[i];if(q==null)continue;
                FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(q.width,q.height,Gravity.TOP|Gravity.LEFT);
                lp.leftMargin=q.x;lp.topMargin=q.y;boxes[i].setLayoutParams(lp);
            }
        });
        setContentView(page);select(0);
        play.setEnabled(false);
        new Thread(()->{
            long ms=0;
            android.media.MediaMetadataRetriever reader=new android.media.MediaMetadataRetriever();
            try{
                reader.setDataSource(this,getIntent().getData());
                ms=Long.parseLong(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
            }catch(Exception ignored){}finally{try{reader.release();}catch(Exception ignored){}}
            long result=ms;
            ui.post(()->{
                if(isDestroyed()||isFinishing())return;
                if(result<1000L*n){status.setText("时长不足或不可读");return;}
                duration=result;
                if(foreground)open();
            });
        },"slice-duration").start();
        Toast.makeText(this,"轻点选声音，双指缩放平移。底部进度条联动所有窗口",Toast.LENGTH_LONG).show();
    }
    private void add(int i){
        FrameLayout box=boxes[i]=new FrameLayout(this);
        WallVideoView view=views[i]=new WallVideoView(this);
        box.addView(view,new FrameLayout.LayoutParams(-1,-1));
        TextView label=labels[i]=button("第 "+(i+1)+" 路",null);label.setClickable(false);
        label.setMinHeight(dp(26));label.setTextSize(13);
        box.addView(label,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT));
        grid.addView(box,new FrameLayout.LayoutParams(1,1));
        GestureDetector taps=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onSingleTapUp(MotionEvent e){select(i);
                if(broken[i]&&retryAt[i]==0){attempts[i]=0;retryAt[i]=SystemClock.elapsedRealtime();}
                return true;}
        });
        box.setOnTouchListener(new View.OnTouchListener(){
            float x,y,span; boolean multi;
            public boolean onTouch(View v,MotionEvent e){
                taps.onTouchEvent(e);
                if(e.getPointerCount()!=2){multi=false;return true;}
                float u=(e.getX(0)+e.getX(1))/2, w=(e.getY(0)+e.getY(1))/2;
                float dist=Math.max(dp(8),(float)Math.hypot(e.getX(1)-e.getX(0),e.getY(1)-e.getY(0)));
                if(multi && e.getActionMasked()==MotionEvent.ACTION_MOVE)view.gesture(dist/span,x,y,u,w);
                x=u;y=w;span=dist;multi=true;return true;
            }
        });
    }
    private long cut(int i){return duration*i/n;}
    private void open(){
        if(opened)return;
        heartbeat=SystemClock.uptimeMillis();opened=true;
        budget=(int)Math.max(2*MB,Math.min(12*MB,Runtime.getRuntime().maxMemory()/5/n));
        record("初始化，每路目标 "+budget/MB+" MB");
        play.setEnabled(true);bar.setEnabled(true);
        for(int i=0;i<n;i++){
            int slot=i;
            ui.postDelayed(()->{if(foreground&&!isFinishing()&&engines[slot]==null)prepare(slot);},i*180L);
        }
        select(0);runWall(new Prefs(this).autoPlay());ui.post(tick);
    }
    private final long[] retryAt=new long[9], idleSince=new long[9], bufferEnd=new long[9], resumeAt=new long[9];
    private final int[] attempts=new int[9], failedGen=new int[9];
    private long nextRepair;
    private void fail(int i,String reason,boolean transientError,Throwable cause){
        if(broken[i])return;
        broken[i]=true;
        failedGen[i]=generation;
        resumeAt[i]=engines[i]==null?0:Math.max(0,engines[i].getCurrentPosition());
        requested[i]=first[i]=idleSince[i]=0;
        String detail=(i+1)+" · "+reason;
        if(cause!=null)detail+=" · "+cause.getClass().getSimpleName()+": "+cause.getMessage();
        getSharedPreferences("slice_diag",0).edit().putString("failure",detail).apply();
        boolean auto=transientError&&attempts[i]<2;
        retryAt[i]=auto?SystemClock.elapsedRealtime()+(attempts[i]==0?1500:4500):0;
        labels[i].setText((i+1)+" · "+reason+(auto?" 待重试":" 点按重试"));
    }
    private void repair(long now){
        if(seeking||isFinishing()||now<nextRepair||(generation>0 && nextSlot<n))return;
        for(int i=0;i<n;i++){
            if(!broken[i]||retryAt[i]==0||now<retryAt[i])continue;
            retryAt[i]=0;attempts[i]++;nextRepair=now+1200;
            ExoPlayer old=engines[i];engines[i]=null;
            if(old!=null)try{old.release();}catch(RuntimeException ignored){}
            labels[i].setText((i+1)+" · 重试 "+attempts[i]);
            broken[i]=false;prepare(i);return;
        }
    }
    private void prepare(int i){
        operation="初始化第"+(i+1)+"路";
        try{
            androidx.media3.exoplayer.DefaultLoadControl control=new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1200,3500,300,600)
                    .setTargetBufferBytes(budget).setPrioritizeTimeOverSizeThresholds(false).build();
            ExoPlayer p=new ExoPlayer.Builder(this).setLoadControl(control).setReleaseTimeoutMs(350).build();engines[i]=p;
            audio(i,focus==i && new Prefs(this).audioMode()!=Prefs.AUDIO_MUTE);
            p.setVideoTextureView(views[i]);
            p.setRepeatMode(Player.REPEAT_MODE_ONE);
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC);
            p.addListener(new Player.Listener(){
                @Override public void onVideoSizeChanged(VideoSize size){
                    if(engines[i]!=p||broken[i])return;
                    views[i].videoSize(Math.round(size.width*size.pixelWidthHeightRatio),size.height);
                }
                @Override public void onRenderedFirstFrame(){
                    if(engines[i]!=p||broken[i])return;
                    if(requested[i]>0){first[i]=SystemClock.elapsedRealtime()-requested[i];requested[i]=0;}
                }
                @Override public void onPlayerError(PlaybackException error){
                    if(engines[i]!=p)return;
                    int code=error.errorCode;
                    fail(i,"错误 "+code,code==1004||code==1003||code==2000||code==4001||code==4003,error.getCause());
                }
            });
            androidx.media3.common.MediaItem.ClippingConfiguration clip=
                new androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(cut(i)).setEndPositionMs(cut(i+1)).build();
            p.setMediaItem(new androidx.media3.common.MediaItem.Builder().setUri(getIntent().getData())
                .setClippingConfiguration(clip).build());
            boolean restore=attempts[i]>0&&failedGen[i]==generation;
            if(restore)p.seekTo(Math.min(resumeAt[i],Math.max(0,cut(i+1)-cut(i)-200)));
            p.prepare();
            if(!restore && generation>0 && (i-baseSlot+n)%n<nextSlot)seekOne(i,lastValue);
            p.setPlayWhenReady(playing);
        }catch(RuntimeException ex){fail(i,"初始化失败",true,ex);}
    }
    private void select(int i){
        focus=i;boolean mute=new Prefs(this).audioMode()==Prefs.AUDIO_MUTE;
        for(int k=0;k<n;k++){
            boxes[k].setForeground(k==i?PlayerUi.frame(this,true):null);
            audio(k,!mute&&i==k);
        }
    }
    private void runWall(boolean on){
        playing=on&&foreground;
        play.setText(playing?"暂停":"播放");
        for(ExoPlayer p:engines)if(p!=null)p.setPlayWhenReady(playing);
    }
    private int lastValue;
    private int nextSlot,baseSlot;
    private long started;
    private final Runnable advance=new Runnable(){public void run(){
        if(!foreground||isFinishing()||nextSlot>=n)return;
        long now=SystemClock.elapsedRealtime();
        if(nextSlot>0){
            int prev=(baseSlot+nextSlot-1)%n;
            if(requested[prev]>0 && !broken[prev] && now-started<700){ui.postDelayed(this,50);return;}
        }
        int slot=(baseSlot+nextSlot++)%n;
        started=now;
        seekOne(slot,lastValue);
        if(nextSlot<n)ui.postDelayed(this,80);
    }};
    private void seekAll(int value){
        if(!foreground||!opened)return;
        generation++;lastValue=value;nextSlot=0;baseSlot=focus;
        ui.removeCallbacks(advance);
        record("拖动定位 "+value/100+"%");
        ui.postDelayed(advance,100);
    }
    private void seekOne(int i,int value){
        if(broken[i]||engines[i]==null)return;
        long len=cut(i+1)-cut(i);
        idleSince[i]=0;
        requested[i]=SystemClock.elapsedRealtime();first[i]=0;
        operation="定位第"+(i+1)+"路";
        try{engines[i].seekTo(Math.min(len-200,len*value/10000));}
        catch(RuntimeException ex){
            fail(i,"定位失败",true,ex);resumeAt[i]=len*value/10000;
        }
    }
    private long sampled;
    private final Runnable tick=new Runnable(){public void run(){
        if(!foreground)return;
        heartbeat=SystemClock.uptimeMillis();
        operation="刷新状态";
        long clock=SystemClock.elapsedRealtime();repair(clock);
        int ready=0;long slow=0;
        for(int i=0;i<n;i++){
            ExoPlayer p=engines[i];if(p==null||broken[i])continue;
            int state=p.getPlaybackState();
            if(state==Player.STATE_BUFFERING&&playing&&!seeking){
                long end=p.getBufferedPosition();
                if(idleSince[i]==0||end!=bufferEnd[i]){idleSince[i]=clock;bufferEnd[i]=end;}
                else if(clock-idleSince[i]>15000){fail(i,"缓冲超时",true,null);continue;}
            }else idleSince[i]=0;
            if(state==Player.STATE_READY)ready++;
            long pos=p.getCurrentPosition();
            if(i==focus&&!seeking&&state==Player.STATE_READY)
                bar.setProgress((int)(pos*10000/(cut(i+1)-cut(i))));
            slow=Math.max(slow,first[i]);
            String text=(i+1)+" · "+(state==Player.STATE_BUFFERING?"缓冲中":
                p.isPlaying() && SystemClock.uptimeMillis()-views[i].frameTime>1800 ? "等画面" : PlayerUi.time(cut(i)+pos));
            if(!text.contentEquals(labels[i].getText()))labels[i].setText(text);
        }
        status.setText("M3 "+ready+"/"+n+" · "+memory());
        if(SystemClock.elapsedRealtime()-sampled>3000){
            sampled=SystemClock.elapsedRealtime();
            record("就绪 "+ready+"/"+n+" · 首帧 "+slow+"ms");
        }
        ui.postDelayed(this,250);
    }};
    @Override protected void onResume(){super.onResume();foreground=true;watch();if(duration>0){
            if(!opened)open();else{
                for(int i=0;i<n;i++)if(!broken[i]&&engines[i]==null)prepare(i);
                if(generation>0&&nextSlot<n)ui.post(advance);ui.removeCallbacks(tick);ui.post(tick);
            }
        }}
    @Override protected void onPause(){foreground=false;operation="暂停";ui.removeCallbacks(advance);java.util.Arrays.fill(idleSince,0);ui.removeCallbacks(tick);seeking=false;if(play!=null)runWall(false);if(watcher!=null)watcher.interrupt();super.onPause();}
    @Override protected void onDestroy(){
        ui.removeCallbacksAndMessages(null);
        for(ExoPlayer p:engines)if(p!=null)p.release();
        super.onDestroy();
    }
}
