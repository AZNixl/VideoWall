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
    private boolean opened;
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
    static void diagnostics(android.app.Activity ctx){
        StringBuilder msg=new StringBuilder("最近采样（不是崩溃结论）\n").append(ctx.getSharedPreferences("slice_diag",0).getString("last","暂无"));
        if(Build.VERSION.SDK_INT>=30){
            try{
                android.app.ActivityManager am=ctx.getSystemService(android.app.ActivityManager.class);
                for(android.app.ApplicationExitInfo e:am.getHistoricalProcessExitReasons(null,0,3)){
                    int k=e.getReason();
                    String reason=k==3?"低内存":k==4?"Java 崩溃":k==5?"原生崩溃":k==6?"无响应":"原因码 "+k;
                    msg.append("\n\n").append(new java.util.Date(e.getTimestamp())).append(" · ").append(reason).append(" · PSS ").append(e.getPss()/1024).append(" MB");
                }
            }catch(RuntimeException ignored){msg.append("\n系统记录不可用");}
        }
        new MaterialAlertDialogBuilder(ctx).setTitle("切片诊断 · 应用进程退出历史").setMessage(msg.toString()).setPositiveButton("关闭",null).show();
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
            public boolean onSingleTapUp(MotionEvent e){select(i);return true;}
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
        opened=true;
        budget=(int)Math.max(2*MB,Math.min(12*MB,Runtime.getRuntime().maxMemory()/5/n));
        record("初始化，每路目标 "+budget/MB+" MB");
        play.setEnabled(true);bar.setEnabled(true);
        for(int i=0;i<n;i++){
            int slot=i;
            ui.postDelayed(()->{if(foreground&&!isFinishing()&&engines[slot]==null)prepare(slot);},i*180L);
        }
        select(0);runWall(new Prefs(this).autoPlay());ui.post(tick);
    }
    private void prepare(int i){
        try{
            androidx.media3.exoplayer.DefaultLoadControl control=new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1200,3500,300,600)
                    .setTargetBufferBytes(budget).setPrioritizeTimeOverSizeThresholds(false).build();
            ExoPlayer p=new ExoPlayer.Builder(this).setLoadControl(control).build();engines[i]=p;
            audio(i,focus==i && new Prefs(this).audioMode()!=Prefs.AUDIO_MUTE);
            p.setVideoTextureView(views[i]);
            p.setRepeatMode(Player.REPEAT_MODE_ONE);
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC);
            p.addListener(new Player.Listener(){
                @Override public void onVideoSizeChanged(VideoSize size){
                    views[i].videoSize(Math.round(size.width*size.pixelWidthHeightRatio),size.height);
                }
                @Override public void onRenderedFirstFrame(){
                    if(requested[i]>0){first[i]=SystemClock.elapsedRealtime()-requested[i];requested[i]=0;}
                }
                @Override public void onPlayerError(PlaybackException error){
                    broken[i]=true;record("错误 "+error.errorCode);labels[i].setText((i+1)+" · 错误 "+error.errorCode);
                }
            });
            androidx.media3.common.MediaItem.ClippingConfiguration clip=
                new androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(cut(i)).setEndPositionMs(cut(i+1)).build();
            p.setMediaItem(new androidx.media3.common.MediaItem.Builder().setUri(getIntent().getData())
                .setClippingConfiguration(clip).build());
            p.prepare();
            if(generation>0)seekOne(i,lastValue);
            p.setPlayWhenReady(playing);
        }catch(RuntimeException ex){broken[i]=true;labels[i].setText("初始化失败");}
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
    private void seekAll(int value){
        if(!foreground||!opened)return;
        int batch=++generation;
        lastValue=value;
        record("拖动定位 "+value/100+"%");
        for(int j=0;j<n;j++){
            int slot=(focus+j)%n;
            ui.postDelayed(()->{
                if(foreground && batch==generation && !isFinishing())seekOne(slot,value);
            },j*90L);
        }
    }
    private void seekOne(int i,int value){
        if(broken[i]||engines[i]==null)return;
        long len=cut(i+1)-cut(i);
        requested[i]=SystemClock.elapsedRealtime();first[i]=0;
        try{engines[i].seekTo(Math.min(len-200,len*value/10000));}
        catch(RuntimeException ex){
            broken[i]=true;labels[i].setText("定位失败");record("定位异常 "+ex.getClass().getSimpleName());
            engines[i].release();engines[i]=null;
        }
    }
    private long sampled;
    private final Runnable tick=new Runnable(){public void run(){
        if(!foreground)return;
        int ready=0;long slow=0;
        for(int i=0;i<n;i++){
            ExoPlayer p=engines[i];if(p==null||broken[i])continue;
            int state=p.getPlaybackState();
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
    @Override protected void onResume(){super.onResume();foreground=true;if(duration>0){
            if(!opened)open();else{
                for(int i=0;i<n;i++)if(!broken[i]&&engines[i]==null)prepare(i);
                ui.removeCallbacks(tick);ui.post(tick);
            }
        }}
    @Override protected void onPause(){foreground=false;ui.removeCallbacks(tick);seeking=false;if(play!=null)runWall(false);super.onPause();}
    @Override protected void onDestroy(){
        ui.removeCallbacksAndMessages(null);
        for(ExoPlayer p:engines)if(p!=null)p.release();
        super.onDestroy();
    }
}
