package com.aznixl.videowall;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.*;
import android.view.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

final class WallTools {
    static int dp(Activity a,int v){return WallUi.dp(a,v);}
    static LinearLayout column(Activity a){
        LinearLayout p=new LinearLayout(a);p.setOrientation(LinearLayout.VERTICAL);
        int d=dp(a,18);p.setPadding(d,0,d,d);return p;
    }
    static TextView text(Activity a,String s){
        TextView t=new TextView(a);t.setText(s);t.setTextSize(16);t.setPadding(0,dp(a,8),0,dp(a,4));return t;
    }
    static EditText field(Activity a,LinearLayout p,String label,String value){
        p.addView(text(a,label));EditText e=new EditText(a);e.setTextSize(17);e.setSingleLine(true);
        e.setText(value);e.setContentDescription(label);e.setSelectAllOnFocus(true);p.addView(e);return e;
    }
    static ScrollView scroll(Activity a,View p){ScrollView s=new ScrollView(a);s.addView(p);return s;}
    static void hint(Activity a,String s){Toast.makeText(a,s,Toast.LENGTH_SHORT).show();}
    static void speed(Activity a,boolean all,float current,java.util.function.Consumer<Float> change){
        float[] rates={0.5f,0.75f,1f,1.25f,1.5f,1.75f,2f};String[] items=new String[rates.length];
        for(int i=0;i<items.length;i++)items[i]=(!all&&rates[i]==current?"✓  ":"")+rates[i]+"×";
        new MaterialAlertDialogBuilder(a).setTitle(all?"全部窗口倍速":"当前窗口倍速")
            .setItems(items,(d,i)->change.accept(rates[i])).setNegativeButton("取消",null).show();
    }
    static void play(Activity a,ClipPlan p){
        a.startActivity(new Intent(a,SliceActivity.class).setData(Uri.parse(p.sources[0]))
            .putExtra("count",p.sources.length).putExtra("sources",p.sources).putExtra("starts",p.start)
            .putExtra("ends",p.end).putExtra("step",p.step));
    }
    static void range(Activity a,Uri uri,long duration,long left,long right,boolean fixed){
        LinearLayout p=column(a);
        p.addView(text(a,"总时长 "+ClipPlan.time(duration)+" · 可直接输入秒数"));
        EditText from=field(a,p,"起点",ClipPlan.time(left));
        EditText to=field(a,p,"终点",ClipPlan.time(right));
        EditText gap=fixed?field(a,p,"相邻窗口时间差（秒）","10"):null;
        if(fixed)p.addView(text(a,"各路等长、起点依次后移，各路到自己的终点后循环。缓冲、独立倍速和锁定会影响同步。"));
        int[] counts={2,4,6,9};RadioGroup choices=new RadioGroup(a);choices.setOrientation(LinearLayout.HORIZONTAL);
        for(int c:counts){RadioButton r=new RadioButton(a);r.setId(View.generateViewId());r.setText(c+"路");r.setTextSize(15);choices.addView(r,new RadioGroup.LayoutParams(0,-2,1));}
        choices.check(choices.getChildAt(0).getId());p.addView(choices);
        AlertDialog dialog=new MaterialAlertDialogBuilder(a).setTitle(fixed?"固定间隔":"范围等分")
            .setView(scroll(a,p)).setNegativeButton("取消",null).setPositiveButton("开始切片",null).show();
        dialog.getButton(-1).setOnClickListener(v->{try{
            long delta=fixed?ClipPlan.parse(gap.getText().toString()):0;
            if(fixed&&delta<1)throw new IllegalArgumentException("间隔必须大于零");
            int count=counts[choices.indexOfChild(choices.findViewById(choices.getCheckedRadioButtonId()))];
            ClipPlan plan=ClipPlan.split(uri.toString(),duration,ClipPlan.parse(from.getText().toString()),ClipPlan.parse(to.getText().toString()),count,delta);
            dialog.dismiss();play(a,plan);
        }catch(IllegalArgumentException ex){hint(a,ex.getMessage());}});
    }
}
