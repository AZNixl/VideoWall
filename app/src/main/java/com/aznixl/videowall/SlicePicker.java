package com.aznixl.videowall;

import android.content.Intent;
import android.view.Gravity;
import android.widget.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.List;

final class SlicePicker {
    static void show(MainActivity a,List<MediaItem> picked){
        int n=picked.size(),max=SliceGroups.cap(n);
        String[] uris=new String[n];int[] counts=new int[n];
        LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);
        int pad=WallUi.dp(a,20);body.setPadding(pad,0,pad,pad);
        TextView summary=new TextView(a);summary.setTextSize(17);summary.setTextColor(Palette.of(a).accent);
        Runnable update=()->{
            int sum=0;for(int c:counts)sum+=c;
            summary.setText("共 "+sum+" / 16 路 · 每部最多 "+max+" 路");
        };
        for(int i=0;i<n;i++){
            MediaItem item=picked.get(i);uris[i]=item.uri().toString();int index=i;
            LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(WallUi.dp(a,64));
            TextView title=new TextView(a);title.setText((char)('A'+i)+"  "+item.name);title.setTextSize(16);title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);title.setTextColor(Palette.of(a).textPrimary);
            row.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            String[] options=new String[max-1];for(int j=0;j<options.length;j++)options[j]=(j+2)+" 路";
            Spinner select=new Spinner(a);select.setContentDescription(title.getText()+" 切片数");
            ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_spinner_item,options);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);select.setAdapter(adapter);
            counts[i]=2;select.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(AdapterView<?> p){}
                public void onItemSelected(AdapterView<?> p,android.view.View v,int pos,long id){counts[index]=pos+2;update.run();}
            });
            row.addView(select,new LinearLayout.LayoutParams(WallUi.dp(a,104),WallUi.dp(a,52)));body.addView(row);
        }
        update.run();body.addView(summary);
        TextView note=new TextView(a);note.setTextSize(15);note.setTextColor(Palette.of(a).textSecondary);note.setPadding(0,pad/2,0,0);
        note.setText("每部按自身时长等分，各段独立循环。拖动进度条按相对进度联动。高分辨率视频建议先试少量窗口。");body.addView(note);
        ScrollView scroll=new ScrollView(a);scroll.addView(body);
        new MaterialAlertDialogBuilder(a).setTitle("多片时间切片").setView(scroll).setNegativeButton("取消",null)
            .setPositiveButton("开始切片",(d,j)->a.startActivity(new Intent(a,SliceActivity.class).setData(android.net.Uri.parse(uris[0]))
                .putExtra("groupUris",uris).putExtra("groupCounts",counts))).show();
    }
}
