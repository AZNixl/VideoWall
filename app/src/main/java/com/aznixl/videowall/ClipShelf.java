package com.aznixl.videowall;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import org.json.*;

/** Only metadata is stored; no edits, duplicates of the media, or changes to whole-video stars. */
final class ClipShelf {
    static SharedPreferences store(Context c){return c.getSharedPreferences("wall_clip_shelf",0);}
    static void save(Activity a,Uri uri,String title,long min,long max,long pos){
        if(max-min<1000){WallTools.hint(a,"当前片段不足一秒");return;}
        LinearLayout p=WallTools.column(a);
        EditText name=WallTools.field(a,p,"名称",title);
        EditText start=WallTools.field(a,p,"起点 · 秒或时:分:秒",ClipPlan.time(min));
        EditText end=WallTools.field(a,p,"终点",ClipPlan.time(max));
        long now=Math.min(max,Math.max(min,pos));
        p.addView(WallTools.text(a,"当前位置 "+ClipPlan.time(now)));
        LinearLayout row=new LinearLayout(a);p.addView(row);
        for(int j=0;j<2;j++){
            EditText e=j==0?start:end;Button b=new Button(a);b.setText(j==0?"设为起点":"设为终点");
            b.setOnClickListener(v->e.setText(ClipPlan.time(now)));row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        }
        AlertDialog dialog=new MaterialAlertDialogBuilder(a).setTitle("收藏时间片段").setView(WallTools.scroll(a,p))
            .setPositiveButton("收藏",null).setNegativeButton("取消",null).show();
        dialog.getButton(-1).setOnClickListener(v->{try{
            long x=ClipPlan.parse(start.getText().toString()),y=ClipPlan.parse(end.getText().toString());
            if(x<min||y>max||y-x<1000)throw new IllegalArgumentException("请在当前范围内选择至少一秒");
            String titleText=name.getText().toString().trim();
            JSONObject json=new JSONObject().put("uri",uri.toString()).put("title",titleText.isEmpty()?"未命名片段":titleText)
                .put("start",x).put("end",y).put("added",System.currentTimeMillis());
            store(a).edit().putString(UUID.randomUUID().toString(),json.toString()).apply();
            dialog.dismiss();WallTools.hint(a,"已加入片段收藏 · 不复制原视频");
        }catch(IllegalArgumentException|JSONException ex){WallTools.hint(a,ex.getMessage());}});
    }
    static void show(Activity a){
        ArrayList<JSONObject> entries=new ArrayList<>();
        for(Map.Entry<String,?> e:store(a).getAll().entrySet())try{
            JSONObject o=new JSONObject(e.getValue().toString());
            if(o.has("uri")&&o.has("start")&&o.has("end"))entries.add(o.put("id",e.getKey()));
        }catch(JSONException ignored){}
        entries.sort((x,y)->Long.compare(y.optLong("added"),x.optLong("added")));
        if(entries.isEmpty()){WallTools.hint(a,"暂无收藏 · 在切片工具或视频墙窗口菜单中添加");return;}
        String[] names=new String[entries.size()];boolean[] checked=new boolean[names.length];
        for(int i=0;i<names.length;i++){
            JSONObject o=entries.get(i);names[i]=o.optString("title")+"\n"+ClipPlan.time(o.optLong("start"))+" – "+ClipPlan.time(o.optLong("end"));
        }
        // Generate thumbnails only for visible rows. Never store private frames on shared storage.
        FrameReader thumbnails=new FrameReader(a);
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        ListView list=new ListView(a);
        list.setAdapter(new BaseAdapter(){
            @Override public int getCount(){return entries.size();}
            @Override public Object getItem(int i){return entries.get(i);}
            @Override public long getItemId(int i){return i;}
            @Override public android.view.View getView(int i,android.view.View old,android.view.ViewGroup parent){
                LinearLayout row=(LinearLayout)old;
                if(row==null){
                    row=new LinearLayout(a);row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    ImageView image=new ImageView(a);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    row.addView(image,new LinearLayout.LayoutParams(WallTools.dp(a,74),WallTools.dp(a,56)));
                    CheckBox check=new CheckBox(a);check.setTextSize(16);check.setFocusable(false);check.setClickable(false);
                    row.addView(check,new LinearLayout.LayoutParams(0,-2,1));row.setMinimumHeight(WallTools.dp(a,78));
                }
                CheckBox check=(CheckBox)row.getChildAt(1);check.setText(names[i]);check.setChecked(checked[i]);
                ImageView image=(ImageView)row.getChildAt(0);image.setImageDrawable(null);
                if(image.getTag() instanceof java.util.concurrent.atomic.AtomicBoolean)
                    ((java.util.concurrent.atomic.AtomicBoolean)image.getTag()).set(false);
                java.util.concurrent.atomic.AtomicBoolean tag=new java.util.concurrent.atomic.AtomicBoolean(true);image.setTag(tag);
                JSONObject entry=entries.get(i);Uri src=Uri.parse(entry.optString("uri"));long at=entry.optLong("start");
                if(!closed.get())pool.execute(()->{
                    if(closed.get()||!tag.get())return;
                    android.graphics.Bitmap thumb=thumbnails.frame(src,at,true);
                    a.runOnUiThread(()->{if(!closed.get()&&image.getTag()==tag)image.setImageBitmap(thumb);});
                });
                return row;
            }
        });
        list.setOnItemClickListener((parent,row,i,id)->{
            checked[i]=!checked[i];((CheckBox)((LinearLayout)row).getChildAt(1)).setChecked(checked[i]);
        });
        AlertDialog d=new MaterialAlertDialogBuilder(a).setTitle("片段收藏 · 可跨视频选 1–9 段").setView(list)
            .setPositiveButton("播放",null).setNegativeButton("关闭",null).setNeutralButton("移除",null).show();
        d.setOnDismissListener(dialog->{closed.set(true);pool.execute(thumbnails::close);pool.shutdown();});
        for(int key:new int[]{-1,-3})d.getButton(key).setOnClickListener(v->{
            ArrayList<JSONObject> chosen=new ArrayList<>();for(int i=0;i<checked.length;i++)if(checked[i])chosen.add(entries.get(i));
            int n=chosen.size();if(n==0){WallTools.hint(a,"请先选择片段");return;}
            if(key==-3){new MaterialAlertDialogBuilder(a).setMessage("移除 "+n+" 条收藏？不会删除原视频。")
                .setNegativeButton("取消",null).setPositiveButton("移除",(dlg,j)->{
                    SharedPreferences.Editor ed=store(a).edit();for(JSONObject o:chosen)ed.remove(o.optString("id"));ed.apply();d.dismiss();show(a);
                }).show();return;}
            if(n>9){WallTools.hint(a,"同时最多播放 9 段");return;}
            String[] u=new String[n];long[] x=new long[n],y=new long[n];
            for(int i=0;i<n;i++){JSONObject o=chosen.get(i);u[i]=o.optString("uri");x[i]=o.optLong("start");y[i]=o.optLong("end");}
            try{ClipPlan plan=new ClipPlan(u,x,y,0);d.dismiss();WallTools.play(a,plan);}
            catch(IllegalArgumentException ex){WallTools.hint(a,ex.getMessage());}
        });
    }
}
