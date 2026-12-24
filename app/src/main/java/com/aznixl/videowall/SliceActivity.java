package com.aznixl.videowall;

import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.StuckPlayerException;
import java.util.concurrent.atomic.AtomicLong;

/** 同片多看，不写入常规视频墙的进度和会话。 */
@androidx.media3.common.util.UnstableApi
public final class SliceActivity extends AppCompatActivity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private int n,focus;
    private long duration;
    private ClipPlan clips;
    private final boolean[] locked=new boolean[9],frozen=new boolean[9];
    private final float[] rate=new float[9];
    private long checkSync,realignAfter;
    private int syncCursor;
    private boolean holdingStart;
    private long startDeadline;
    private void releaseStart(long now,int ready){
        if(!holdingStart||initialized<n)return;
        if(ready<n&&startDeadline==0)startDeadline=now+2500;
        if(ready<n&&now<startDeadline)return;
        holdingStart=false;
        for(int i=0;i<n;i++)if(engines[i]!=null&&!slots[i].broken)
            engines[i].setPlayWhenReady(playing&&!frozen[i]);
    }
    private void tools(){
        if(!opened){WallTools.hint(this,"正在准备视频");return;}
        int id=focus;
        String[] actions={locked[id]?"解除进度锁定":"锁定进度 · 不跟随公共拖动",
            frozen[id]?"解除冻结":"冻结当前画面 · 保持位置", "当前倍速 · "+rate[id]+"×","全部窗口倍速",
            "收藏时间片段","复位全部画面缩放","切片诊断"};
        new MaterialAlertDialogBuilder(this).setTitle("第 "+(id+1)+" 段 · "+PlayerUi.time(cut(id))+" – "+PlayerUi.time(clips.end[id]))
            .setItems(actions,(d,k)->{
                if(k==0){locked[id]=!locked[id];WallTools.hint(this,locked[id]?"已锁定，继续独立播放":"已解除锁定");}
                if(k==1){frozen[id]=!frozen[id];slots[id].resetSample();
                    if(engines[id]!=null&&!slots[id].broken)engines[id].setPlayWhenReady(playing&&!frozen[id]&&!holdingStart);}
                if(k==2||k==3)WallTools.speed(this,k==3,rate[id],speed->{
                    for(int j=0;j<n;j++)if(j==id||k==3){rate[j]=speed;
                        if(engines[j]!=null&&!slots[j].broken)engines[j].setPlaybackSpeed(speed);}
                });
                if(k==4){long pos=engines[id]==null?slots[id].target:engines[id].getCurrentPosition();
                    ClipShelf.save(this,android.net.Uri.parse(clips.sources[id]),"片段 "+(id+1)+" · "+PlayerUi.time(cut(id)),cut(id),clips.end[id],cut(id)+pos);}
                if(k==5)for(WallVideoView view:views)view.setMode(0);
                if(k==6)diagnostics(this);
            }).setNegativeButton("关闭",null).show();
    }
    private int leader(){
        for(int j=0;j<n;j++){int k=(focus+j)%n;if(!locked[k]&&!frozen[k]&&!slots[k].broken)return k;}
        return -1;
    }
    // Fixed-offset windows have equal duration. Correct large drift one lane at a time,
    // never competing with a gesture, rebuild, heterogeneous speed or a locked window.
    private void align(long now){
        if(clips.step<=0||!playing||locating()||initialized<n||now<checkSync||now<nextRepair||now<realignAfter)return;
        checkSync=now+1200;
        int anchor=leader();if(anchor<0)return;
        ExoPlayer ref=engines[anchor];if(ref==null||!ref.isPlaying())return;
        long len=length(anchor),pos=ref.getCurrentPosition();
        if(len<4000||pos<600||pos>len-1200)return;
        for(int k=0;k<n;k++){
            int i=(syncCursor+k)%n;ExoPlayer p=engines[i];
            if(i==anchor||locked[i]||frozen[i]||rate[i]!=rate[anchor]||slots[i].broken||p==null||!p.isPlaying())continue;
            long diff=Math.abs(pos-p.getCurrentPosition());
            if(Math.min(diff,len-diff)<950||now-lastCorrection[i]<18000)continue;
            lastCorrection[i]=now;syncCursor=(i+1)%n;checkSync=now+1800;
            try{p.seekTo(pos);}catch(RuntimeException ex){fail(i,"校时失败",true,true,ex);}return;
        }
    }
    private final long[] lastCorrection=new long[9];
    private int budget, burstLimit, generation;
    private volatile boolean opened;
    private static final int MB=1024*1024;
    private static String memory(){
        Runtime r=Runtime.getRuntime();
        return (r.totalMemory()-r.freeMemory())/MB+"/"+r.maxMemory()/MB+" MB";
    }
    private void record(String event){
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
            msg.append("\n\n本次切片恢复记录（最近 10 条）\n").append(sp.getString("recovery","暂无"));
            msg.append("\n\n进程退出历史");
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
        ExoPlayer p=engines[i];if(p==null||slots[i].broken)return;
        p.setVolume(on?1f:0f);
        p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO,!on)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,true).build());
    }
    private boolean playing,seeking,foreground;
    private SliceLayout layout;
    private TextView fullButton;
    private final androidx.activity.OnBackPressedCallback leaveFull = new androidx.activity.OnBackPressedCallback(false){
        @Override public void handleOnBackPressed(){setFull(-1);}
    };
    private int dragging=-1,hover=-1;
    private final String[] layouts={"自适应宫格","横向一字排开","顶部＋主屏＋右侧栏","顶部固定＋等分宫格"};
    private CompareOverlay overlay;
    private FrameLayout grid;
    private FrameLayout[] boxes;
    private WallVideoView[] views;
    private TextView[] labels;
    private TextView status,play;
    private SeekBar bar;
    private final ExoPlayer[] engines=new ExoPlayer[9];
    private final long[] first=new long[9], requested=new long[9];
    private SliceRecovery[] slots;
    private final SliceLoadControl[] controls=new SliceLoadControl[9];
    private final AtomicLong[] lastFrame=new AtomicLong[9];
    private final java.util.ArrayDeque<String> log=new java.util.ArrayDeque<>();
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
        if(n<1 || n>9 || getIntent().getData()==null){finish();return;}
        java.util.Arrays.fill(rate,1f);
        layout=new SliceLayout(n);
        slots=new SliceRecovery[n];
        for(int i=0;i<n;i++)slots[i]=new SliceRecovery();
        views=new WallVideoView[n]; boxes=new FrameLayout[n];
        labels=new TextView[n];
        CompareOverlay page=overlay=new CompareOverlay(this,boxes,labels);
        page.setBackgroundColor(0xff000000);
        page.setOnApplyWindowInsetsListener((v,in)->{
            v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());return in;
        });
        LinearLayout top=new LinearLayout(this);
        getOnBackPressedDispatcher().addCallback(this,leaveFull);
        top.addView(button("返回",v->{if(layout.full>=0)setFull(-1);else finish();}));
        status=button("准备中",v->diagnostics(this)); top.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        status.setSingleLine(true);status.setTextSize(14);
        status.setPadding(0,0,0,0);
        top.addView(button("布局",v->layoutMenu()));
        fullButton=button("全屏",v->setFull(layout.full<0?focus:-1));
        top.addView(fullButton);
        play=button("播放",v->runWall(!playing));top.addView(play);
        top.addView(button("工具",v->tools()));
        grid=new FrameLayout(this);grid.setMotionEventSplittingEnabled(false);
        bar=new SeekBar(this);bar.setMax(10000);bar.setEnabled(false);
        bar.setContentDescription("各段相对进度");
        for(int j=0;j<top.getChildCount();j++){
            View control=top.getChildAt(j);
            if(control!=status)control.setPadding(dp(7),0,dp(7),0);
        }
        page.attach(grid,top,bar,dp(48));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){seeking=true;}
            public void onStopTrackingTouch(SeekBar b){seeking=false;seekAll(b.getProgress());}
            public void onProgressChanged(SeekBar b,int p,boolean user){if(user&&!seeking)seekAll(p);}
        });
        for(int i=0;i<n;i++) add(i);
        grid.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->arrange());
        setContentView(page);select(0);
        play.setEnabled(false);
        if(getIntent().hasExtra("sources")){
            try{
                clips=new ClipPlan(getIntent().getStringArrayExtra("sources"),getIntent().getLongArrayExtra("starts"),
                    getIntent().getLongArrayExtra("ends"),getIntent().getLongExtra("step",0));
                if(clips.sources.length!=n){finish();return;}
                duration=clips.end[n-1];
            }catch(IllegalArgumentException bad){finish();}
            return;
        }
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
                clips=ClipPlan.split(getIntent().getData().toString(),result,0,result,n,0);
                duration=result;
                if(foreground)open();
            });
        },"slice-duration").start();
    }
    private void setFull(int id){
        if(layout.full==id||dragging>=0)return;
        layout.full=id;
        boolean full=id>=0;
        if(full && focus!=id)select(id);
        leaveFull.setEnabled(full);
        fullButton.setText(full?"还原":"全屏");
        androidx.core.view.WindowInsetsControllerCompat bars=
            androidx.core.view.WindowCompat.getInsetsController(getWindow(),overlay);
        if(full){
            bars.setSystemBarsBehavior(androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars());
        }else{
            bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            bars.setSystemBarsBehavior(androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_DEFAULT);
        }
        arrange();
    }
    private void arrange(){
        int w=grid.getWidth(),h=grid.getHeight();
        if(w<2||h<2)return;
        WallLayoutEngine.Box[] plan=layout.boxes(w,h);
        for(int i=0;i<n;i++){
            WallLayoutEngine.Box q=plan[i];
            // Keep all TextureViews attached; off-screen slots receive no touch or accessibility focus.
            boxes[i].setTranslationX(q==null?w+1f:0f);
            boxes[i].setImportantForAccessibility(q==null?View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if(q==null)continue;
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(q.width,q.height,Gravity.TOP|Gravity.LEFT);
            lp.leftMargin=q.x;lp.topMargin=q.y;
            boxes[i].setLayoutParams(lp);
            FrameLayout.LayoutParams tag=(FrameLayout.LayoutParams)labels[i].getLayoutParams();
            tag.bottomMargin=Math.max(0,Math.min(q.height-dp(26),dp(48)-(h-q.y-q.height)));
            labels[i].setLayoutParams(tag);
        }
    }
    private void layoutMenu(){
        int id=focus;
        String[] items={layouts[0],layouts[1],layouts[2],layouts[3],
            "第 "+(id+1)+" 段移到顶部横置","第 "+(id+1)+" 段设为主屏","当前画面比例","恢复默认布局和顺序","自由分区与模板"};
        int[] keys=n==1?new int[]{6,7}:n==2?new int[]{0,1,4,6,8,7}:new int[]{0,1,2,3,4,5,6,8,7};
        String[] names=new String[keys.length];
        for(int j=0;j<keys.length;j++)names[j]=(keys[j]==(layout.custom==null?layout.mode:8)?"✓  ":"")+items[keys[j]];
        new MaterialAlertDialogBuilder(this).setTitle("播放布局 · 第 "+(id+1)+" 段")
            .setItems(names,(d,j)->{
                int key=keys[j];
                if(key==8){MosaicEditor.show(this,n,layout.custom,m->{layout.custom=m;if(layout.full>=0)setFull(-1);else arrange();});return;}
                if(key<4){layout.custom=null;layout.mode=key;}
                else if(key==4)layout.top(id);
                else if(key==5)layout.primary(id);
                else if(key==6){
                    new MaterialAlertDialogBuilder(this).setTitle("第 "+(id+1)+" 段画面")
                        .setSingleChoiceItems(new String[]{"完整显示","裁剪填满","拉伸铺满"},views[id].mode(),
                            (dialog,index)->{views[id].setMode(index);dialog.dismiss();}).show();
                    return;
                }else layout.reset();
                if(layout.full>=0)setFull(-1);else arrange();
            }).setNegativeButton("关闭",null).show();
    }
    private int hit(int source,MotionEvent event){
        float x=boxes[source].getLeft()+event.getX(),y=boxes[source].getTop()+event.getY();
        for(int k=0;k<n;k++){
            View v=boxes[k];
            if(x>=v.getLeft()&&x<v.getRight()&&y>=v.getTop()&&y<v.getBottom())return k;
        }
        return -1;
    }
    private void endDrag(boolean commit){
        if(dragging<0)return;
        int from=dragging,to=hover;
        dragging=hover=-1;
        boxes[from].setAlpha(1f);
        overlay.select(focus);
        if(commit && to>=0 && from!=to){layout.swap(from,to);arrange();}
        else if(commit && to==from){layout.top(from);arrange();}
    }
    private void add(int i){
        FrameLayout box=boxes[i]=new FrameLayout(this);
        WallVideoView view=views[i]=new WallVideoView(this);
        view.setSurfaceTextureListener(null); // Only Media3 owns this surface, not the system player.
        box.addView(view,new FrameLayout.LayoutParams(-1,-1));
        TextView label=labels[i]=button("第 "+(i+1)+" 路",null);label.setClickable(false);
        label.setMinHeight(dp(26));label.setTextSize(13);
        box.addView(label,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT));
        grid.addView(box,new FrameLayout.LayoutParams(1,1));
        GestureDetector taps=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            @Override public void onLongPress(MotionEvent e){
                if(n<2||!foreground||dragging>=0||layout.full>=0)return;
                dragging=hover=i;
                box.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                box.setAlpha(0.65f);
                Toast.makeText(SliceActivity.this,"松手置顶横排，拖到另一格交换",Toast.LENGTH_SHORT).show();
            }
            @Override public boolean onDoubleTap(MotionEvent e){
                if(foreground)setFull(layout.full<0?i:-1);
                return true;
            }
            public boolean onSingleTapUp(MotionEvent e){if(focus!=i)select(i);
                if(slots[i].broken && slots[i].due==0){
                    slots[i].manual(SystemClock.elapsedRealtime());
                    labels[i].setText((i+1)+" · 等待重试");
                }
                return true;}
        });
        box.setOnTouchListener(new View.OnTouchListener(){
            float x,y,span; boolean multi;
            public boolean onTouch(View v,MotionEvent e){
                taps.onTouchEvent(e);
                int action=e.getActionMasked();
                if(dragging==i){
                    if(action==MotionEvent.ACTION_CANCEL||e.getPointerCount()!=1)endDrag(false);
                    else{
                        hover=hit(i,e);
                        if(action==MotionEvent.ACTION_UP)endDrag(true);
                        else if(action==MotionEvent.ACTION_MOVE)overlay.select(hover);
                        return true;
                    }
                }
                if(e.getPointerCount()!=2){multi=false;return true;}
                float u=(e.getX(0)+e.getX(1))/2, w=(e.getY(0)+e.getY(1))/2;
                float dist=Math.max(dp(8),(float)Math.hypot(e.getX(1)-e.getX(0),e.getY(1)-e.getY(0)));
                if(multi && e.getActionMasked()==MotionEvent.ACTION_MOVE)view.gesture(dist/span,x,y,u,w);
                x=u;y=w;span=dist;multi=true;return true;
            }
        });
    }
    private long cut(int i){return clips.start[i];}
    private void open(){
        if(opened)return;
        heartbeat=SystemClock.uptimeMillis();opened=true;
        budget=(int)Math.max(2*MB,Math.min(12*MB,Runtime.getRuntime().maxMemory()/5/n));
        burstLimit=(int)Math.max(budget,Math.min(20L*MB,Runtime.getRuntime().maxMemory()*45/100/n));
        record("初始化，每路目标 "+budget/1024+" KiB");
        logEvent("Media3 1.9.5 · "+n+" 路 · 每路目标/补读水位 "+budget/1024+"/"+burstLimit/1024+" KiB");
        play.setEnabled(true);bar.setEnabled(true);
        holdingStart=clips.step>0;
        select(focus);runWall(new Prefs(this).autoPlay());ui.post(bootstrap);ui.post(tick);
    }
    private void logEvent(String event){
        if(log.size()==10)log.removeFirst();
        log.addLast(android.text.format.DateFormat.format("HH:mm:ss",System.currentTimeMillis())+" "+event);
        getSharedPreferences("slice_diag",0).edit().putString("recovery",android.text.TextUtils.join("\n",log)).apply();
    }
    private int initialized, cursor;
    private long nextRepair;
    private final Runnable bootstrap=new Runnable(){public void run(){
        if(!foreground||isFinishing()||initialized>=n)return;
        if(initialized>0){
            long prev=requested[initialized-1];
            if(prev>0&&SystemClock.elapsedRealtime()-prev<550){ui.postDelayed(this,50);return;}
        }
        prepare(initialized++);
        if(initialized<n)ui.postDelayed(this,180);
    }};
    private long length(int i){return clips.end[i]-clips.start[i];}
    private boolean locating(){return seeking || (generation>0 && nextSlot<n);}
    private void fail(int i,String reason,boolean retryable,boolean stall,Throwable cause){
        SliceRecovery r=slots[i];
        if(r.broken||isDestroyed()||isFinishing())return;
        ExoPlayer p=engines[i];
        long pos=p==null?r.target:p.getCurrentPosition();
        if(requested[i]!=0 && pos==0 && r.target>0)pos=r.target;
        r.fail(SystemClock.elapsedRealtime(),SliceRecovery.clamp(length(i),pos),retryable,stall);
        String detail=(i+1)+"路 "+reason+" @"+pos+"ms · 峰值 "+(controls[i]==null?0:controls[i].highWater/1024)+" KiB";
        if(p!=null)detail+=" · 缓冲 "+p.getTotalBufferedDuration()+"ms · 加载 "+p.isLoading();
        if(cause!=null){
            String msg=String.valueOf(cause.getMessage()).replace('\n',' ');
            detail+=" · "+cause.getClass().getSimpleName()+": "+msg.substring(0,Math.min(160,msg.length()));
        }
        logEvent(detail);
        requested[i]=first[i]=0;
        if(p!=null && p.getPlayerError()==null)try{p.pause();}catch(RuntimeException ignored){}
        labels[i].setText((i+1)+" · "+reason+(r.due!=0?" 待重试":" 点按重试"));
    }
    private void retire(int i){
        ExoPlayer old=engines[i];
        engines[i]=null;controls[i]=null;
        if(old!=null)try{old.release();}catch(RuntimeException ignored){}
    }
    private void repair(long now){
        if(locating()||isFinishing()||now<nextRepair||initialized<n)return;
        int i=SliceRecovery.next(slots,cursor,now);
        if(i<0){
            // Terminal failures shouldn't retain decoders, but never release a batch on one tick.
            for(int k=0;k<n;k++)if(slots[k].broken && slots[k].due==0 && engines[k]!=null){
                retire(k);
                nextRepair=SystemClock.elapsedRealtime()+1200;
                return;
            }
            return;
        }
        cursor=(i+1)%n;
        operation="重建第"+(i+1)+"路";
        retire(i);
        slots[i].begin();
        logEvent((i+1)+"路 重建 #"+slots[i].attempts+" @"+slots[i].target+"ms");
        prepare(i);
        nextRepair=SystemClock.elapsedRealtime()+1200;
    }
    // A seek to 0 is special in ClippingMediaPeriod: it never adjusts to a sync point.
    // Ask for a point just inside this slice, without wrapping the end or moving other slots.
    private void resync(int i,ExoPlayer p,long anchor){
        long target=anchor+1;
        long after=Math.min(8000,length(i)-200-target);
        if(after<=0 || !p.isCurrentMediaItemSeekable() || p.getCurrentTracks().isEmpty())return;
        requested[i]=SystemClock.elapsedRealtime();first[i]=0;
        logEvent((i+1)+"路 单路关键帧定位 @"+anchor+"ms");
        try{
            p.setSeekParameters(new SeekParameters(0,after*1000));
            p.seekTo(target);
        }catch(RuntimeException ex){
            fail(i,"补定位失败",true,true,ex);
        }finally{p.setSeekParameters(clips.step>0?SeekParameters.EXACT:SeekParameters.CLOSEST_SYNC);}
    }
    private void prepare(int i){
        operation="初始化第"+(i+1)+"路";
        SliceRecovery r=slots[i];
        int epoch=generation;
        AtomicLong pulse=lastFrame[i]=new AtomicLong();
        requested[i]=SystemClock.elapsedRealtime();first[i]=0;
        try{
            SliceLoadControl control=controls[i]=new SliceLoadControl(budget,burstLimit);
            ExoPlayer p=new ExoPlayer.Builder(this).setLoadControl(control).setReleaseTimeoutMs(350).build();engines[i]=p;
            audio(i,focus==i && new Prefs(this).audioMode()!=Prefs.AUDIO_MUTE);
            p.setVideoTextureView(views[i]);
            p.setRepeatMode(Player.REPEAT_MODE_ONE);
            p.setPlaybackSpeed(rate[i]);
            p.setSeekParameters(clips.step>0?SeekParameters.EXACT:SeekParameters.CLOSEST_SYNC);
            // Media3 installs its own TextureView listener. Do not use WallVideoView.frameTime here.
            p.setVideoFrameMetadataListener((pts,release,format,mediaFormat)->pulse.set(SystemClock.elapsedRealtime()));
            p.addListener(new Player.Listener(){
                private boolean syncOnTracks=r.trySync && r.attempts>0;
                @Override public void onTracksChanged(Tracks tracks){
                    if(!syncOnTracks||tracks.isEmpty()||engines[i]!=p||r.broken)return;
                    syncOnTracks=false;
                    if(epoch==generation && foreground && !seeking && p.getPlaybackState()==Player.STATE_BUFFERING)
                        resync(i,p,r.target);
                }
                @Override public void onVideoSizeChanged(VideoSize size){
                    if(engines[i]!=p||r.broken)return;
                    views[i].videoSize(Math.round(size.width*size.pixelWidthHeightRatio),size.height);
                }
                @Override public void onRenderedFirstFrame(){
                    if(engines[i]!=p||r.broken)return;
                    pulse.set(SystemClock.elapsedRealtime());
                    if(requested[i]>0){first[i]=pulse.get()-requested[i];requested[i]=0;}
                }
                @Override public void onPlayerError(PlaybackException error){
                    if(engines[i]!=p||r.broken)return;
                    int c=error.errorCode;
                    Throwable cause=error.getCause();
                    boolean stall=cause instanceof StuckPlayerException;
                    boolean retry=stall||c==PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK||
                        c==PlaybackException.ERROR_CODE_TIMEOUT||c==PlaybackException.ERROR_CODE_IO_UNSPECIFIED||
                        c==PlaybackException.ERROR_CODE_DECODER_INIT_FAILED||c==PlaybackException.ERROR_CODE_DECODING_FAILED||
                        c==PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED;
                    fail(i,"错误 "+c,retry,stall,cause);
                }
            });
            androidx.media3.common.MediaItem.ClippingConfiguration clip=
                new androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(cut(i)).setEndPositionMs(clips.end[i]).build();
            p.setMediaItem(new androidx.media3.common.MediaItem.Builder().setUri(android.net.Uri.parse(clips.sources[i]))
                .setClippingConfiguration(clip).build(),r.target);
            p.prepare();
            if(!r.broken)p.setPlayWhenReady(playing&&!frozen[i] && !holdingStart);
        }catch(RuntimeException ex){fail(i,"初始化失败",true,false,ex);}
    }
    private void select(int i){
        focus=i;boolean mute=new Prefs(this).audioMode()==Prefs.AUDIO_MUTE;
        overlay.select(i);
        for(int k=0;k<n;k++){
            audio(k,!mute&&i==k);
        }
    }
    private void runWall(boolean on){
        playing=on&&foreground;overlay.playback(playing);
        play.setText(playing?"暂停":"播放");
        for(int i=0;i<n;i++){
            slots[i].resetSample();
            if(engines[i]!=null&&!slots[i].broken)engines[i].setPlayWhenReady(playing&&!frozen[i]&&!holdingStart);
        }
    }
    private int lastValue;
    private int nextSlot,baseSlot;
    private long started;
    private final Runnable advance=new Runnable(){public void run(){
        if(!foreground||isFinishing()||nextSlot>=n)return;
        long now=SystemClock.elapsedRealtime();
        if(nextSlot>0){
            int prev=(baseSlot+nextSlot-1)%n;
            if(requested[prev]>0 && !slots[prev].broken && now-started<700){ui.postDelayed(this,50);return;}
        }
        int slot=(baseSlot+nextSlot++)%n;
        started=now;
        seekOne(slot,lastValue);
        if(nextSlot<n)ui.postDelayed(this,80);
    }};
    private void seekAll(int value){
        if(!foreground||!opened)return;
        int lead=leader();
        if(lead<0){for(int j=0;j<n;j++)if(!locked[j]&&!frozen[j]){lead=j;break;}}
        if(lead<0){WallTools.hint(this,"全部进度已锁定或冻结");return;}
        realignAfter=SystemClock.elapsedRealtime()+5000;
        generation++;lastValue=value;nextSlot=0;baseSlot=lead;
        ui.removeCallbacks(advance);
        record("拖动定位 "+value/100+"%");
        ui.postDelayed(advance,100);
    }
    private void seekOne(int i,int value){
        if(locked[i]||frozen[i])return;
        SliceRecovery r=slots[i];
        long clock=SystemClock.elapsedRealtime();
        long target=SliceRecovery.relative(length(i),value);
        if(clips.step>0 && playing && !holdingStart && baseSlot!=i && !locked[baseSlot]&&!frozen[baseSlot]
                && !slots[baseSlot].broken && engines[baseSlot]!=null && engines[baseSlot].isPlaying())
            target=SliceRecovery.clamp(length(i),engines[baseSlot].getCurrentPosition());
        r.userSeek(target,clock);
        if(r.broken){
            if(r.due!=0)labels[i].setText((i+1)+" · 等待重试");
            return;
        }
        if(engines[i]==null)return; // bootstrap will use r.target directly
        requested[i]=clock;first[i]=0;
        operation="定位第"+(i+1)+"路";
        try{engines[i].seekTo(r.target);}
        catch(RuntimeException ex){fail(i,"定位失败",true,true,ex);}
    }
    private void stalled(int i,ExoPlayer p,long clock){
        if(clock<nextRepair||initialized<n)return;
        SliceRecovery r=slots[i];
        if(r.attempts==0){
            r.target=SliceRecovery.clamp(length(i),p.getCurrentPosition());
            if(p.isCurrentMediaItemSeekable()&&!p.getCurrentTracks().isEmpty() && r.target+201<length(i)){
                r.begin();
                nextRepair=clock+1200;
                resync(i,p,r.target);
                return;
            }
        }
        fail(i,"缓冲停滞",true,true,null);
    }
    private long sampled;
    private final Runnable tick=new Runnable(){public void run(){
        if(!foreground||isFinishing())return;
        heartbeat=SystemClock.uptimeMillis();
        operation="刷新状态";
        repair(SystemClock.elapsedRealtime());
        long clock=SystemClock.elapsedRealtime();
        int lead=leader();if(lead<0)lead=focus;
        int ready=0;long slow=0;
        for(int i=0;i<n;i++){
            ExoPlayer p=engines[i];SliceRecovery r=slots[i];
            if(p==null||r.broken)continue;
            int state=p.getPlaybackState();
            long pos=p.getCurrentPosition();
            long frame=lastFrame[i].get();
            boolean fresh=frame!=0 && clock-frame<1800;
            if(playing&&!holdingStart&&!frozen[i]&&!locating()&&state==Player.STATE_BUFFERING){
                boolean empty=!p.isLoading() && p.getTotalBufferedDuration()<500;
                if(r.stalled(clock,p.getBufferedPosition(),empty)){
                    stalled(i,p,clock);
                    if(r.broken)continue;
                }
            }else if(p.isPlaying()&&!locating()){
                if(r.healthy(clock,pos,fresh))logEvent((i+1)+"路 稳定播放 5 秒，重试计数复位");
            }else r.resetSample();
            if(state==Player.STATE_READY)ready++;
            if(i==lead&&!locating()&&state==Player.STATE_READY)
                bar.setProgress((int)(pos*10000/length(i)));
            slow=Math.max(slow,first[i]);
            String text=(i+1)+(locked[i]?" 锁":"")+(rate[i]!=1f?" "+rate[i]+"×":"")+" · "+(frozen[i]?"冻结":state==Player.STATE_BUFFERING?(r.attempts>0?"恢复中 "+r.attempts:"缓冲中"):
                p.isPlaying() && !fresh ? "等画面" : PlayerUi.time(cut(i)+pos));
            if(!text.contentEquals(labels[i].getText()))labels[i].setText(text);
        }
        releaseStart(clock,ready);
        align(clock);
        status.setText("M3 "+ready+"/"+n);
        if(SystemClock.elapsedRealtime()-sampled>3000){
            sampled=SystemClock.elapsedRealtime();
            record("就绪 "+ready+"/"+n+" · 首帧 "+slow+"ms");
        }
        ui.postDelayed(this,250);
    }};
    @Override protected void onResume(){
        super.onResume();foreground=true;watch();
        if(duration<=0)return;
        if(!opened){open();return;}
        if(initialized<n)ui.post(bootstrap);
        if(generation>0&&nextSlot<n)ui.post(advance);
        ui.removeCallbacks(tick);ui.post(tick);
    }
    @Override protected void onPause(){
        endDrag(false);
        foreground=false;operation="暂停";seeking=false;
        ui.removeCallbacks(advance);ui.removeCallbacks(bootstrap);ui.removeCallbacks(tick);
        if(play!=null)runWall(false);
        if(watcher!=null)watcher.interrupt();
        super.onPause();
    }
    @Override protected void onDestroy(){
        ui.removeCallbacksAndMessages(null);
        for(int i=0;i<engines.length;i++)retire(i);
        super.onDestroy();
    }
}
