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
public final class CompareActivity extends AppCompatActivity {
    static void choose(MainActivity ctx, Uri uri) {
        new MaterialAlertDialogBuilder(ctx).setTitle("同片多看 · 实验")
            .setItems(new String[]{"多区域 · 全景＋局部","时间切片 · 分段循环"},(d,mode)->{
                int[] sizes=mode==0 ? new int[]{3,4,5} : new int[]{2,4,6,9};
                String[] names=new String[sizes.length];
                for(int i=0;i<sizes.length;i++) names[i]=sizes[i]+" 路";
                new MaterialAlertDialogBuilder(ctx).setTitle("选择路数 · 建议先试最少路数")
                    .setItems(names,(dialog,index)->ctx.startActivity(new Intent(ctx,CompareActivity.class)
                        .setData(uri).putExtra("slice",mode==1).putExtra("count",sizes[index]))).show();
            }).show();
    }

    private final Handler ui=new Handler(Looper.getMainLooper());
    private FrameLayout grid;
    private TextView play, status;
    private SeekBar bar;
    private int n,ready,focus,duration;
    private boolean slice,playing,failed,seeking,foreground,initialized;
    private FrameLayout[] boxes;
    private WallVideoView[] views;
    private MediaPlayer[] players;
    private TextView[] labels;
    private long[] lastSeek;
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
        n=getIntent().getIntExtra("count",0); slice=getIntent().getBooleanExtra("slice",false);
        if(n<2 || n>9 || getIntent().getData()==null){finish();return;}
        players=new MediaPlayer[n]; views=new WallVideoView[n]; boxes=new FrameLayout[n];
        labels=new TextView[n]; lastSeek=new long[n];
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
        for(WallVideoView view:views)view.setVideoURI(getIntent().getData());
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
        view.setOnErrorListener((mp,what,extra)->{fail("第 "+(i+1)+" 路失败，请减少路数");return true;});
        view.setOnPreparedListener(mp->{
            if(failed || isFinishing())return;
            players[i]=mp;mp.setVolume(0,0);
            if(++ready==n)initPlayback();
        });
        view.setOnCompletionListener(mp->{
            if(playing&&!failed){
                seek(i,start(i));
                if(!failed && playing)try{mp.start();}catch(RuntimeException ex){fail("重播失败");}
            }
        });
    }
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
        for(int k=0;k<n;k++){
            boxes[k].setForeground(k==focus?PlayerUi.frame(this,true):null);
            float level=k==focus&&!mute?1f:0f;
            if(players[k]!=null)try{players[k].setVolume(level,level);}catch(RuntimeException ignored){}
        }
    }
    private void seek(int i,int pos){
        try{
            lastSeek[i]=SystemClock.uptimeMillis();
            if(Build.VERSION.SDK_INT>=26)players[i].seekTo(pos,MediaPlayer.SEEK_CLOSEST);
            else players[i].seekTo(pos);
        }catch(RuntimeException e){fail("定位失败");}
    }
    private void seekAll(int value){
        if(!initialized||failed)return;
        for(int i=0;i<n;i++)seek(i,start(i)+(int)((long)(end(i)-start(i)-1)*value/10000));
    }
    private void runWall(boolean on){
        if(!initialized||failed||on&&!foreground)return;
        ui.removeCallbacks(tick);playing=on;
        try{
            for(MediaPlayer p:players)if(on)p.start();else if(p.isPlaying())p.pause();
            play.setText(on?"暂停":"播放");if(on)ui.postDelayed(tick,100);
        }catch(RuntimeException e){fail("播放失败，请减少路数");}
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!playing||failed)return;
        try{
            int clock=players[0].getCurrentPosition();
            if(!seeking){
                bar.setProgress((int)Math.min(10000,clock*10000L/end(0)));
                long now=SystemClock.uptimeMillis();
                for(int i=0;i<n;i++){
                    if(!slice && now-lastSeek[i]<650)continue;
                    int pos=players[i].getCurrentPosition();
                    if(slice && pos>=end(i))seek(i,start(i));
                    if(!slice && i>0 && Math.abs(pos-clock)>250)seek(i,clock);
                }
            }
        }catch(RuntimeException e){fail("播放中断");}
        if(!failed)ui.postDelayed(this,100);
    }};
    private void fail(String reason){
        if(failed)return;
        failed=true;playing=false;ui.removeCallbacks(tick);status.setText(reason);play.setEnabled(false);bar.setEnabled(false);
        for(WallVideoView v:views)if(v!=null)v.stopPlayback();
        Toast.makeText(this,reason,Toast.LENGTH_LONG).show();
    }
    @Override protected void onResume(){super.onResume();foreground=true;initPlayback();}
    @Override protected void onPause(){foreground=false;runWall(false);super.onPause();}
    @Override protected void onDestroy(){failed=true;ui.removeCallbacksAndMessages(null);if(views!=null)for(WallVideoView v:views)if(v!=null)v.stopPlayback();super.onDestroy();}
}
