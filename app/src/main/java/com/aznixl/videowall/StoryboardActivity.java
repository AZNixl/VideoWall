package com.aznixl.videowall;

import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.concurrent.*;

/** A grid of stills or sampled frames. No player is allocated per thumbnail. */
public final class StoryboardActivity extends AppCompatActivity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private FrameReader reader;
    private Uri uri;
    private long duration,left,span;
    private int density=4;
    private boolean active,dynamic;
    private volatile int epoch;
    private SeekBar seek;
    private TextView title;
    private Button mode,size,scope;
    private GridLayout board;
    private ImageView[] images;
    private TextView[] badges;
    private final Runnable refresh=this::rebuild;
    private Button button(LinearLayout row,String name,View.OnClickListener act){
        Button b=new Button(this);b.setText(name);b.setTextSize(15);b.setPadding(0,0,0,0);b.setOnClickListener(act);
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1));return b;
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);uri=getIntent().getData();if(uri==null){finish();return;}
        reader=new FrameReader(this);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfff3f6f5);root.setOnApplyWindowInsetsListener((v,in)->{v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());return in;});
        LinearLayout row=new LinearLayout(this);root.addView(row);
        button(row,"返回",v->finish());size=button(row,"4×4",v->density(density==6?2:density+1));
        scope=button(row,"全片",v->{if(duration==0)return;
            new MaterialAlertDialogBuilder(this).setTitle("浏览范围").setItems(new String[]{"全片","半片","四分之一","八分之一"},(d,j)->{
                span=Math.min(duration,Math.max(1000,duration/(1<<j)));left=Math.min(left,duration-span);
                scope.setText(new String[]{"全片","1/2","1/4","1/8"}[j]);syncBar();rebuild();}).show();});
        mode=button(row,"静态",v->{dynamic=!dynamic;mode.setText(dynamic?"动态":"静态");rebuild();});
        button(row,"切片",v->{if(duration>0)WallTools.range(this,uri,duration,left,left+span,false);});
        title=WallTools.text(this,"正在读取时长…");title.setGravity(Gravity.CENTER);title.setTextColor(0xff1c3841);root.addView(title);
        board=new GridLayout(this);board.setMotionEventSplittingEnabled(false);root.addView(board,new LinearLayout.LayoutParams(-1,0,1));
        ScaleGestureDetector scale=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            float ratio;
            @Override public boolean onScaleBegin(ScaleGestureDetector d){ratio=1;return true;}
            @Override public boolean onScale(ScaleGestureDetector d){ratio*=d.getScaleFactor();return true;}
            @Override public void onScaleEnd(ScaleGestureDetector d){if(ratio>1.18f||ratio<0.85f)ui.post(()->density(density+(ratio>1?-1:1)));}
        });scale.setQuickScaleEnabled(false);pinch=scale;
        seek=new SeekBar(this);seek.setMax(10000);seek.setEnabled(false);seek.setContentDescription("浏览起点");root.addView(seek,new LinearLayout.LayoutParams(-1,WallTools.dp(this,46)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){ui.removeCallbacks(refresh);rebuild();}
            public void onProgressChanged(SeekBar b,int p,boolean user){if(!user||duration==0)return;
                if(span==duration){span=Math.max(1000,duration/2);scope.setText("1/2");}
                left=(duration-span)*p/10000;epoch++;caption();ui.removeCallbacks(refresh);ui.postDelayed(refresh,250);}
        });
        TextView help=WallTools.text(this,"轻点播放 · 长按预览 · 捏合调密度 · 拖动平移范围");help.setGravity(Gravity.CENTER);help.setTextColor(0xff274454);root.addView(help);setContentView(root);
        worker.execute(()->{long len=reader.duration(uri);ui.post(()->{
            if(isFinishing()||isDestroyed())return;
            if(len<1000||len>Integer.MAX_VALUE*1000L){title.setText("时长不足或原视频不可读");return;}
            duration=span=len;seek.setEnabled(true);rebuild();});});
    }
    private ScaleGestureDetector pinch;
    private boolean pinchActive;
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(pinch==null)return super.dispatchTouchEvent(e);
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN)pinchActive=false;
        if(e.getPointerCount()>1&&!pinchActive){pinchActive=true;
            MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();}
        pinch.onTouchEvent(e);return pinchActive||super.dispatchTouchEvent(e);
    }
    private void density(int d){density=Math.max(2,Math.min(6,d));size.setText(density+"×"+density);rebuild();}
    private void syncBar(){seek.setProgress(span==duration?0:(int)(left*10000/(duration-span)));}
    private void caption(){title.setText(PlayerUi.time(left)+" — "+PlayerUi.time(left+span)+(dynamic?"  ·  轮转抽帧":"  ·  关键帧"));}
    private void rebuild(){
        if(!active||duration<=0)return;
        ui.removeCallbacks(refresh);int token=++epoch;caption();board.removeAllViews();board.setColumnCount(density);board.setRowCount(density);
        int count=density*density;images=new ImageView[count];badges=new TextView[count];
        for(int i=0;i<count;i++){
            long begin=left+span*i/count,end=left+span*(i+1)/count;
            FrameLayout tile=new FrameLayout(this);tile.setBackgroundColor(0xff233037);
            ImageView image=images[i]=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);tile.addView(image,new FrameLayout.LayoutParams(-1,-1));
            TextView tag=badges[i]=new TextView(this);tag.setTextColor(0xffffffff);tag.setTextSize(density>=5?11:13);tag.setGravity(Gravity.CENTER);
            tag.setText(PlayerUi.time(begin));tag.setBackgroundColor(0xb0000000);tile.addView(tag,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            GridLayout.LayoutParams lp=new GridLayout.LayoutParams(GridLayout.spec(i/density,1f),GridLayout.spec(i%density,1f));lp.width=lp.height=0;lp.setMargins(1,1,1,1);board.addView(tile,lp);
            tile.setOnClickListener(v->play(begin,duration));
            tile.setOnLongClickListener(v->{preview(begin,end);return true;});
        }
        sample(token,0,0);
    }
    private void sample(int token,int index,int phase){
        if(!active||token!=epoch)return;
        int count=images.length;long from=left+span*index/count,end=left+span*(index+1)/count;
        long pos=from+Math.min(5000,end-from-1)*phase/4;
        worker.execute(()->{
            if(token!=epoch)return;Bitmap frame=reader.frame(uri,pos,phase!=0);
            ui.post(()->{
                if(token!=epoch||!active)return;
                if(frame!=null){images[index].setImageBitmap(frame);badges[index].setText(PlayerUi.time(pos));
                    ((View)images[index].getParent()).setOnClickListener(v->play(pos,duration));}
                else if(images[index].getDrawable()==null)badges[index].setText("无图 · "+PlayerUi.time(from));
                int next=(index+1)%count;
                if(next!=0||dynamic)ui.postDelayed(()->sample(token,next,next==0?(phase+1)%4:phase),next==0?500:15);
            });
        });
    }
    private void play(long from,long to){
        long end=Math.min(duration,Math.max(from+1000,to));from=Math.min(from,end-1000);
        WallTools.play(this,ClipPlan.split(uri.toString(),duration,from,end,1,0));
    }
    private void preview(long from,long to){
        String[] names={"预览 5 秒（循环）","此区间实时切片","收藏该区间"};
        new MaterialAlertDialogBuilder(this).setTitle(PlayerUi.time(from)+" – "+PlayerUi.time(to)).setItems(names,(d,j)->{
            if(j==0)play(from,Math.min(to,from+5000));
            else if(j==1)WallTools.range(this,uri,duration,from,to,false);
            else ClipShelf.save(this,uri,"缩略图 · "+PlayerUi.time(from),from,to,from);
        }).show();
    }
    @Override protected void onResume(){super.onResume();active=true;rebuild();}
    @Override protected void onPause(){active=false;epoch++;ui.removeCallbacks(refresh);worker.execute(reader::close);super.onPause();}
    @Override protected void onDestroy(){epoch++;ui.removeCallbacksAndMessages(null);worker.execute(reader::close);worker.shutdown();super.onDestroy();}
}
