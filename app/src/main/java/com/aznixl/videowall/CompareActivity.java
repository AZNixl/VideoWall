package com.aznixl.videowall;

import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 同片多看，不写入常规视频墙的进度和会话。 */
public final class CompareActivity extends AppCompatActivity {
    static void choose(MainActivity ctx, MediaItem item) {
        Uri uri=item.uri();
        new MaterialAlertDialogBuilder(ctx).setTitle("同片多看")
            .setItems(new String[]{"多区域 · 全景＋局部","时间切片 · 全片等分","指定范围等分","固定时间间隔","动态缩略图墙","片段收藏","切片诊断"},(d,mode)->{
                if(mode==6){SliceActivity.diagnostics(ctx);return;}
                if(mode==5){ClipShelf.show(ctx);return;}
                if(mode==4){ctx.startActivity(new Intent(ctx,StoryboardActivity.class).setData(uri));return;}
                if(mode==2||mode==3){
                    if(item.durationMs>0)WallTools.range(ctx,uri,item.durationMs,0,item.durationMs,mode==3);
                    else new Thread(()->{
                        FrameReader reader=new FrameReader(ctx);long ms=reader.duration(uri);reader.close();
                        ctx.runOnUiThread(()->{
                            if(ctx.isFinishing()||ctx.isDestroyed())return;
                            if(ms<=0)WallTools.hint(ctx,"无法读取时长");else WallTools.range(ctx,uri,ms,0,ms,mode==3);
                        });
                    },"clip-duration").start();
                    return;
                }
                int[] sizes=mode==0 ? new int[]{3,4,5} : new int[]{2,4,6,9};
                String[] names=new String[sizes.length];
                for(int i=0;i<sizes.length;i++) names[i]=sizes[i]+" 路";
                new MaterialAlertDialogBuilder(ctx).setTitle("选择路数")
                    .setItems(names,(dialog,index)->ctx.startActivity(new Intent(ctx,mode==1 ? SliceActivity.class : CompareActivity.class)
                        .setData(uri).putExtra("count",sizes[index]))).show();
            }).show();
    }

    private final Handler ui=new Handler(Looper.getMainLooper());
    private CompareOverlay overlay;
    private FrameLayout grid;
    private TextView play, status;
    private SeekBar bar;
    private int n,ready,focus,duration;
    private boolean slice,playing,failed,seeking,foreground,initialized;
    private FrameLayout[] boxes;
    private WallVideoView[] views;
    private MediaPlayer[] players;
    private TextView[] labels;
    private final long[] since=new long[9];
    private final boolean[] buffering=new boolean[9];
    private final boolean[] busy=new boolean[9], retried=new boolean[9], precise=new boolean[9];
    private final int[] target=new int[9], desired=new int[9], sent=new int[9];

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
        n=getIntent().getIntExtra("count",0); slice=false;
        if(n<2 || n>9 || getIntent().getData()==null){finish();return;}
        players=new MediaPlayer[n]; views=new WallVideoView[n]; boxes=new FrameLayout[n];
        labels=new TextView[n]; 
        CompareOverlay page=overlay=new CompareOverlay(this,boxes,labels);
        page.setBackgroundColor(0xff000000);
        page.setOnApplyWindowInsetsListener((v,in)->{
            v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());return in;
        });
        LinearLayout top=new LinearLayout(this);
        top.addView(button("返回",v->finish()));
        status=button("准备中",null); top.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        play=button("播放",v->runWall(!playing));top.addView(play);
        top.addView(button("复位",v->{for(WallVideoView view:views)view.setMode(0);}));
        grid=new FrameLayout(this);grid.setMotionEventSplittingEnabled(false);
        bar=new SeekBar(this);bar.setMax(10000);bar.setEnabled(false);
        bar.setContentDescription(slice ? "各段相对进度" : "公共进度");
        page.attach(grid,top,bar,dp(48));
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
                FrameLayout.LayoutParams tag=(FrameLayout.LayoutParams)labels[i].getLayoutParams();
                tag.bottomMargin=Math.max(0,dp(48)-(b-t-q.y-q.height));
                labels[i].setLayoutParams(tag);
            }
        });
        setContentView(page);select(0);
        for(WallVideoView view:views)view.setVideoURI(getIntent().getData());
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
        view.setOnErrorListener((mp,what,extra)->{
            if(!initialized)fail("第 "+(i+1)+" 路失败，请减少路数");
            else {players[i]=null;busy[i]=false;labels[i].setText("解码失败");}
            return true;
        });
        view.setOnPreparedListener(mp->{
            if(failed || isFinishing())return;
            players[i]=mp;mp.setVolume(0,0);
            mp.setOnInfoListener((p,what,extra)->{
                if(p!=players[i])return false;
                if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START)buffering[i]=true;
                if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END)buffering[i]=false;
                return false;
            });
            mp.setOnSeekCompleteListener(done->{
                if(failed || done!=players[i] || !busy[i])return;
                busy[i]=false;
                if(sent[i]!=desired[i]){dispatch(i);return;}
                try{
                    int pos=done.getCurrentPosition();
                    if(slice && !precise[i] && (pos<start(i)||pos>=end(i)-150)){
                        precise[i]=true;dispatch(i);return;
                    }
                    since[i]=SystemClock.uptimeMillis();
                    labels[i].setText(title(i));
                    if(playing && foreground)done.start();
                }catch(RuntimeException ex){labels[i].setText("恢复失败");}
            });
            if(initialized){select(focus);dispatch(i);}
            else if(++ready==n)initPlayback();
        });
        view.setOnCompletionListener(mp->{
            if(!failed && playing && foreground && !busy[i] && mp==players[i])request(i,0);
        });
    }
    private String title(int i){return slice ? PlayerUi.time(start(i))+" – "+PlayerUi.time(end(i)) : i==0 ? "全景" : "局部 "+i;}
    private int start(int i){return slice ? (int)((long)duration*i/n) : 0;}
    private int end(int i){return slice ? start(i+1) : duration;}
    private void initPlayback(){
        if(initialized || !foreground || failed || ready!=n)return;
        duration=players[0].getDuration();
        if(duration<(slice?n:1)*1000){fail("视频太短，请减少路数或换片");return;}
        initialized=true;
        for(int i=0;i<n;i++){
            if(!slice && i>0){
                views[i].restorePicture(0,2.5f,2f*(i-1)/(n-2)-1,0);
            }
            labels[i].setText(slice ? PlayerUi.time(start(i))+" – "+PlayerUi.time(end(i)) : i==0 ? "全景" : "局部 "+i);
        }
        status.setText(slice ? "时间切片" : "多区域");bar.setEnabled(true);select(0);seekAll(0);
        if(new Prefs(this).autoPlay())runWall(true);
    }
    private void select(int i){
        if(failed)return;
        focus=i;
        boolean mute=new Prefs(this).audioMode()==Prefs.AUDIO_MUTE;
        overlay.select(i);
        for(int k=0;k<n;k++){
            float level=k==focus&&!mute?1f:0f;
            if(players[k]!=null)try{players[k].setVolume(level,level);}catch(RuntimeException ignored){}
        }
    }
    private void request(int i,int value){
        int len=end(i)-start(i);
        target[i]=start(i)+(int)Math.min(len-Math.min(750,len/4),(long)len*value/10000);
        desired[i]++;
        precise[i]=slice && (target[i]-start(i)<2000 || end(i)-target[i]<2000);
        if(!busy[i])dispatch(i);
    }
    private void dispatch(int i){
        MediaPlayer p=players[i];
        if(failed || p==null)return;
        sent[i]=desired[i];busy[i]=true;since[i]=SystemClock.uptimeMillis();
        labels[i].setText("定位中");
        try{
            if(p.isPlaying())p.pause();
            if(Build.VERSION.SDK_INT>=26)p.seekTo(target[i],precise[i]?MediaPlayer.SEEK_CLOSEST:MediaPlayer.SEEK_CLOSEST_SYNC);
            else p.seekTo(target[i]);
        }catch(RuntimeException e){busy[i]=false;labels[i].setText("定位失败");}
    }
    private void seekAll(int value){
        if(!initialized||failed)return;

        for(int i=0;i<n;i++){
            retried[i]=false;
            request(i,value);
        }
    }
    private void runWall(boolean on){
        if(!initialized||failed||on&&!foreground)return;
        playing=on;overlay.playback(playing);play.setText(on?"暂停":"播放");ui.removeCallbacks(tick);
        for(int i=0;i<n;i++){
            MediaPlayer p=players[i];if(p==null||busy[i])continue;
            try{
                if(on){since[i]=SystemClock.uptimeMillis();p.start();}
                else if(p.isPlaying())p.pause();
            }catch(RuntimeException ignored){}
        }
        if(on)ui.post(tick);
    }
    private void rebuild(int i,int progress){
        WallVideoView v=views[i];
        int mode=v.mode();float scale=v.scaleFactor(),x=v.panX(),y=v.panY();
        retried[i]=true;busy[i]=true;players[i]=null;buffering[i]=false;
        since[i]=SystemClock.uptimeMillis();
        request(i,progress);precise[i]=true;
        labels[i].setText("重新加载");
        v.setVideoURI(getIntent().getData());v.restorePicture(mode,scale,x,y);
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!playing||failed||!foreground)return;
        long now=SystemClock.uptimeMillis();
        int progress=bar.getProgress(), count=0;
        boolean rebuilt=false,clock=false;
        for(int i=0;i<n;i++)try{
            MediaPlayer p=players[i];
            if(p==null)continue;
            long age=now-since[i];
            boolean frozen=now-Math.max(since[i],views[i].frameTime)>2200;
            if(!seeking && (busy[i]?age>3500:frozen)){
                if(!retried[i]&&!rebuilt){rebuild(i,progress);rebuilt=true;}
                else labels[i].setText(buffering[i]?"缓冲中":busy[i]?"定位超时":"停帧");
                continue;
            }
            if(busy[i])continue;
            int pos=p.getCurrentPosition();
            if(slice && pos>=end(i)){request(i,0);continue;}
            if(!clock&&!seeking){
                progress=(int)Math.max(0,Math.min(10000,(pos-start(i))*10000L/(end(i)-start(i))));
                bar.setProgress(progress);clock=true;
            }
            if(buffering[i])labels[i].setText("缓冲中");
            else if(!title(i).contentEquals(labels[i].getText()))labels[i].setText(title(i));
            count++;
        }catch(RuntimeException ex){labels[i].setText("状态异常");}
        status.setText(count<n?"就绪 "+count+"/"+n:slice?"时间切片":"多区域");
        if(!failed)ui.postDelayed(this,120);
    }};
    private void fail(String reason){
        if(failed)return;
        failed=true;playing=false;overlay.playback(false);ui.removeCallbacks(tick);status.setText(reason);play.setEnabled(false);bar.setEnabled(false);
        for(WallVideoView v:views)if(v!=null)v.stopPlayback();
        Toast.makeText(this,reason,Toast.LENGTH_LONG).show();
    }
    @Override protected void onResume(){super.onResume();foreground=true;initPlayback();}
    @Override protected void onPause(){foreground=false;seeking=false;runWall(false);super.onPause();}
    @Override protected void onDestroy(){failed=true;ui.removeCallbacksAndMessages(null);if(views!=null)for(WallVideoView v:views)if(v!=null)v.stopPlayback();super.onDestroy();}
}
