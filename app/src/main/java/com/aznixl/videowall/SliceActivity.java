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
    private final AutoBorders borders=new AutoBorders(()->{});
    private final Handler ui=new Handler(Looper.getMainLooper());
    private int n,focus;
    private SliceGroups groups;
    private android.net.Uri[] sources;
    private boolean measured,grouped;
    private String label(int i){return groups.label(i);}
    private String segment(int i){return groups.counts.length==1?"第 "+(i+1)+" 段":label(i);}
    private void initSources(){
        String[] urls=getIntent().getStringArrayExtra("groupUris");
        int[] sizes=getIntent().getIntArrayExtra("groupCounts");
        if(urls==null&&sizes==null&&getIntent().getData()!=null){
            urls=new String[]{getIntent().getData().toString()};sizes=new int[]{getIntent().getIntExtra("count",0)};
        }
        if(urls==null||sizes==null||urls.length!=sizes.length)throw new IllegalArgumentException();
        groups=new SliceGroups(sizes);n=groups.total;grouped=sizes.length>1;
        sources=new android.net.Uri[urls.length];
        for(int i=0;i<urls.length;i++){
            if(urls[i]==null||urls[i].isEmpty())throw new IllegalArgumentException();
            sources[i]=android.net.Uri.parse(urls[i]);
        }
    }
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
    private int sound=Prefs.AUDIO_FOCUS;
    private TextView soundButton;
    private final String[] soundNames={"全部出声","单路独听","全部静音"};
    private void chooseSound(){
        new MaterialAlertDialogBuilder(this).setTitle("时间切片 · 声音")
            .setSingleChoiceItems(soundNames,sound,(dialog,index)->{
                dialog.dismiss();
                if(index==sound)return;
                sound=index;
                getSharedPreferences("slice_audio",0).edit().putInt("mode",sound).apply();
                refreshSound();
            }).setNegativeButton("取消",null).show();
    }
    private int soundSlot,soundBase;
    private final Runnable configureSound=new Runnable(){public void run(){
        if(!foreground||isFinishing()||soundSlot>=n)return;
        int i=(soundBase+soundSlot++)%n;
        audio(i);
        if(soundSlot<n)ui.postDelayed(this,150);
    }};
    private void refreshSound(){
        soundButton.setText(sound==Prefs.AUDIO_ALL?"全声":sound==Prefs.AUDIO_MUTE?"静音":"独听");
        soundButton.setContentDescription("切片音频："+soundNames[sound]);
        ui.removeCallbacks(configureSound);
        // Silence deselected streams immediately; stagger decoder transitions separately.
        for(int k=0;k<n;k++)if(engines[k]!=null&&!slots[k].broken)engines[k].setVolume(gain(k));
        soundBase=focus;soundSlot=0;
        if(foreground&&initialized>0)ui.post(configureSound);
    }
    private float gain(int i){
        if(sound==Prefs.AUDIO_ALL)return (float)(1.0/Math.sqrt(n));
        return sound==Prefs.AUDIO_FOCUS&&focus==i?1f:0f;
    }
    private void audio(int i){
        boolean on=gain(i)>0;
        ExoPlayer p=engines[i];if(p==null||slots[i].broken)return;
        p.setVolume(gain(i));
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
    private final ExoPlayer[] engines=new ExoPlayer[SliceGroups.LIMIT];
    private final long[] first=new long[SliceGroups.LIMIT], requested=new long[SliceGroups.LIMIT];
    private SliceRecovery[] slots;
    private final SliceLoadControl[] controls=new SliceLoadControl[SliceGroups.LIMIT];
    private final AtomicLong[] lastFrame=new AtomicLong[SliceGroups.LIMIT];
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
        FinishUi.applyTheme(this);
        try{initSources();}catch(IllegalArgumentException bad){finish();return;}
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
        int initial=new Prefs(this).audioMode()==Prefs.AUDIO_MUTE?Prefs.AUDIO_MUTE:Prefs.AUDIO_FOCUS;
        sound=getSharedPreferences("slice_audio",0).getInt("mode",initial);
        if(sound<0||sound>=soundNames.length)sound=initial;
        soundButton=button("独听",v->chooseSound());top.addView(soundButton);
        top.addView(button("布局",v->layoutMenu()));
        fullButton=button("全屏",v->setFull(layout.full<0?focus:-1));
        top.addView(fullButton);
        play=button("播放",v->runWall(!playing));top.addView(play);
        top.addView(button("复位",v->{for(WallVideoView view:views){borders.bypass(view);view.setMode(0);}}));
        grid=new FrameLayout(this);grid.setMotionEventSplittingEnabled(false);
        bar=new SeekBar(this);bar.setMax(10000);bar.setEnabled(false);
        bar.setContentDescription("各段相对进度");
        for(int j=0;j<top.getChildCount();j++){
            View control=top.getChildAt(j);
            if(control!=status)control.setPadding(dp(4),0,dp(4),0);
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
        new Thread(()->{
            for(int g=0;g<sources.length;g++){
                if(isDestroyed()||isFinishing())return;
                long ms=0;
                android.media.MediaMetadataRetriever reader=new android.media.MediaMetadataRetriever();
                try{
                    reader.setDataSource(this,sources[g]);
                    ms=Long.parseLong(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                }catch(Exception ignored){}finally{try{reader.release();}catch(Exception ignored){}}
                try{groups.measure(g,ms);}catch(IllegalArgumentException bad){
                    ui.post(()->{if(!isDestroyed()&&!isFinishing())new MaterialAlertDialogBuilder(this)
                        .setMessage(bad.getMessage()).setPositiveButton("返回选片",(d,j)->finish()).setOnCancelListener(d->finish()).show();});
                    return;
                }
            }
            ui.post(()->{
                if(isDestroyed()||isFinishing())return;
                measured=true;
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
        WallLayoutEngine.Box[] plan=grouped&&layout.full<0?groups.grouped(w,h,layout.order):layout.boxes(w,h);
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
            segment(id)+" 移到顶部横置",segment(id)+" 设为主屏","当前画面比例","恢复默认布局和顺序","按视频分区"};
        int[] keys=sources.length>1?new int[]{8,0,1,2,3,4,5,6,7}:n==2?new int[]{0,1,4,6,7}:new int[]{0,1,2,3,4,5,6,7};
        String[] names=new String[keys.length];
        for(int j=0;j<keys.length;j++)names[j]=(keys[j]==(grouped?8:layout.mode)?"✓  ":"")+items[keys[j]];
        new MaterialAlertDialogBuilder(this).setTitle("播放布局 · "+segment(id))
            .setItems(names,(d,j)->{
                int key=keys[j];
                if(key!=6)grouped=(key==8||key==7)&&sources.length>1;
                if(key==8)layout.reset();
                else if(key<4)layout.mode=key;
                else if(key==4)layout.top(id);
                else if(key==5)layout.primary(id);
                else if(key==6){
                    new MaterialAlertDialogBuilder(this).setTitle(segment(id)+" 画面")
                        .setSingleChoiceItems(new String[]{"完整显示","裁剪填满","拉伸铺满"},views[id].mode(),
                            (dialog,index)->{views[id].changeMode(index);dialog.dismiss();}).show();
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
        else if(commit && to==from){grouped=false;layout.top(from);arrange();}
    }
    private void add(int i){
        FrameLayout box=boxes[i]=new FrameLayout(this);
        WallVideoView view=views[i]=new WallVideoView(this);
        view.setSurfaceTextureListener(null); // Only Media3 owns this surface, not the system player.
        box.addView(view,new FrameLayout.LayoutParams(-1,-1));
        TextView label=labels[i]=button(label(i),null);label.setClickable(false);
        label.setMinHeight(dp(26));label.setTextSize(13);
        label.setSingleLine(true);label.setPadding(dp(4),0,dp(4),0);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(sources.length>1)label.setTextColor(new int[]{0xffaff2ff,0xffffd899,0xffb5ffbb,0xfff6baff}[groups.source[i]]);
        box.addView(label,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT));
        grid.addView(box,new FrameLayout.LayoutParams(1,1));
        GestureDetector taps=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            @Override public void onLongPress(MotionEvent e){
                if(!foreground||dragging>=0||layout.full>=0)return;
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
                    labels[i].setText(label(i)+" · 等待重试");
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
    private long cut(int i){return groups.start[i];}
    private void open(){
        if(opened)return;
        heartbeat=SystemClock.uptimeMillis();opened=true;
        for(int i=0;i<n;i++)borders.bind(views[i],sources[groups.source[i]]);
        budget=(int)Math.max(2*MB,Math.min(12*MB,Runtime.getRuntime().maxMemory()/5/n));
        burstLimit=(int)Math.max(budget,Math.min(20L*MB,Runtime.getRuntime().maxMemory()*45/100/n));
        record("初始化，每路目标 "+budget/1024+" KiB");
        logEvent("Media3 1.9.5 · "+n+" 路 · 每路目标/补读水位 "+budget/1024+"/"+burstLimit/1024+" KiB");
        play.setEnabled(true);bar.setEnabled(true);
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
    private long length(int i){return groups.end[i]-groups.start[i];}
    private boolean locating(){return seeking || (generation>0 && nextSlot<n);}
    private void fail(int i,String reason,boolean retryable,boolean stall,Throwable cause){
        SliceRecovery r=slots[i];
        if(r.broken||isDestroyed()||isFinishing())return;
        ExoPlayer p=engines[i];
        long pos=p==null?r.target:p.getCurrentPosition();
        if(requested[i]!=0 && pos==0 && r.target>0)pos=r.target;
        r.fail(SystemClock.elapsedRealtime(),SliceRecovery.clamp(length(i),pos),retryable,stall);
        String detail=label(i)+"路 "+reason+" @"+pos+"ms · 峰值 "+(controls[i]==null?0:controls[i].highWater/1024)+" KiB";
        if(p!=null)detail+=" · 缓冲 "+p.getTotalBufferedDuration()+"ms · 加载 "+p.isLoading();
        if(cause!=null){
            String msg=String.valueOf(cause.getMessage()).replace('\n',' ');
            detail+=" · "+cause.getClass().getSimpleName()+": "+msg.substring(0,Math.min(160,msg.length()));
        }
        logEvent(detail);
        requested[i]=first[i]=0;
        if(p!=null && p.getPlayerError()==null)try{p.pause();}catch(RuntimeException ignored){}
        labels[i].setText(label(i)+" · "+reason+(r.due!=0?" 待重试":" 点按重试"));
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
        logEvent(label(i)+"路 重建 #"+slots[i].attempts+" @"+slots[i].target+"ms");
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
        logEvent(label(i)+"路 单路关键帧定位 @"+anchor+"ms");
        try{
            p.setSeekParameters(new SeekParameters(0,after*1000));
            p.seekTo(target);
        }catch(RuntimeException ex){
            fail(i,"补定位失败",true,true,ex);
        }finally{p.setSeekParameters(SeekParameters.CLOSEST_SYNC);}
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
            audio(i);
            p.setVideoTextureView(views[i]);
            p.setRepeatMode(Player.REPEAT_MODE_ONE);
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC);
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
                    .setStartPositionMs(cut(i)).setEndPositionMs(groups.end[i]).build();
            p.setMediaItem(new androidx.media3.common.MediaItem.Builder().setUri(sources[groups.source[i]])
                .setClippingConfiguration(clip).build(),r.target);
            p.prepare();
            if(!r.broken)p.setPlayWhenReady(playing);
        }catch(RuntimeException ex){fail(i,"初始化失败",true,false,ex);}
    }
    private void select(int i){
        int previous=focus;
        focus=i;
        overlay.select(i);
        if(sound==Prefs.AUDIO_FOCUS&&previous!=i){audio(previous);audio(i);}
    }
    private void runWall(boolean on){
        playing=on&&foreground;overlay.playback(playing);
        play.setText(playing?"暂停":"播放");
        for(int i=0;i<n;i++){
            slots[i].resetSample();
            if(engines[i]!=null&&!slots[i].broken)engines[i].setPlayWhenReady(playing);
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
        generation++;lastValue=value;nextSlot=0;baseSlot=focus;
        ui.removeCallbacks(advance);
        record("拖动定位 "+value/100+"%");
        ui.postDelayed(advance,100);
    }
    private void seekOne(int i,int value){
        SliceRecovery r=slots[i];
        long clock=SystemClock.elapsedRealtime();
        r.userSeek(SliceRecovery.relative(length(i),value),clock);
        if(r.broken){
            if(r.due!=0)labels[i].setText(label(i)+" · 等待重试");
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
        int ready=0;long slow=0;
        for(int i=0;i<n;i++){
            ExoPlayer p=engines[i];SliceRecovery r=slots[i];
            if(p==null||r.broken)continue;
            int state=p.getPlaybackState();
            long pos=p.getCurrentPosition();
            long frame=lastFrame[i].get();
            boolean fresh=frame!=0 && clock-frame<1800;
            if(playing&&!locating()&&state==Player.STATE_BUFFERING){
                boolean empty=!p.isLoading() && p.getTotalBufferedDuration()<500;
                if(r.stalled(clock,p.getBufferedPosition(),empty)){
                    stalled(i,p,clock);
                    if(r.broken)continue;
                }
            }else if(p.isPlaying()&&!locating()){
                if(r.healthy(clock,pos,fresh))logEvent(label(i)+"路 稳定播放 5 秒，重试计数复位");
            }else r.resetSample();
            if(state==Player.STATE_READY)ready++;
            if(i==focus&&!locating()&&state==Player.STATE_READY)
                bar.setProgress((int)(pos*10000/length(i)));
            slow=Math.max(slow,first[i]);
            String text=label(i)+" · "+(state==Player.STATE_BUFFERING?(r.attempts>0?"恢复中 "+r.attempts:"缓冲中"):
                p.isPlaying() && !fresh ? "等画面" : PlayerUi.time(cut(i)+pos));
            if(!text.contentEquals(labels[i].getText()))labels[i].setText(text);
        }
        status.setText(""+ready+"/"+n);
        if(SystemClock.elapsedRealtime()-sampled>3000){
            sampled=SystemClock.elapsedRealtime();
            record("就绪 "+ready+"/"+n+" · 首帧 "+slow+"ms");
        }
        ui.postDelayed(this,250);
    }};
    @Override protected void onResume(){
        super.onResume();foreground=true;borders.resume(this);watch();
        if(soundButton!=null)refreshSound();
        if(!measured)return;
        if(!opened){open();return;}
        if(initialized<n)ui.post(bootstrap);
        if(generation>0&&nextSlot<n)ui.post(advance);
        ui.removeCallbacks(tick);ui.post(tick);
    }
    @Override protected void onPause(){borders.pause();
        endDrag(false);
        ui.removeCallbacks(configureSound);
        foreground=false;operation="暂停";seeking=false;
        ui.removeCallbacks(advance);ui.removeCallbacks(bootstrap);ui.removeCallbacks(tick);
        if(play!=null)runWall(false);
        if(watcher!=null)watcher.interrupt();
        super.onPause();
    }
    @Override protected void onDestroy(){borders.reset();
        ui.removeCallbacksAndMessages(null);
        for(int i=0;i<engines.length;i++)retire(i);
        super.onDestroy();
    }
}
