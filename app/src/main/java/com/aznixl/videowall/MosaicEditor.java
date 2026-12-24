package com.aznixl.videowall;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.function.Consumer;

final class MosaicEditor extends View {
    private final int n;
    private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextView note;
    private Mosaic draft;
    private int from=-1,to=-1;
    private MosaicEditor(Activity a,int count,Mosaic initial,TextView note){
        super(a);this.n=count;this.note=note;
        draft=initial==null?new Mosaic(Math.max(2,(int)Math.ceil(Math.sqrt(n)))):Mosaic.unpack(initial.pack(),n);
        update();
    }
    static void show(Activity a,int n,Mosaic current,Consumer<Mosaic> apply){
        if(n<2){WallTools.hint(a,"自由布局至少需要两路");return;}
        SharedPreferences store=a.getSharedPreferences("mosaic_templates",0);
        LinearLayout p=WallTools.column(a);TextView info=WallTools.text(a,"");p.addView(info);
        MosaicEditor editor=new MosaicEditor(a,n,current,info);
        p.addView(editor,new LinearLayout.LayoutParams(-1,WallTools.dp(a,250)));
        LinearLayout row=new LinearLayout(a);p.addView(row);
        for(String name:new String[]{"网格","撤销","补齐","清空"}){
            Button b=new Button(a);b.setText(name);b.setPadding(0,0,0,0);row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
            b.setOnClickListener(v->{Mosaic m=editor.draft;
                if(name.equals("网格")){
                    int min=Math.max(2,(int)Math.ceil(Math.sqrt(n)));
                    editor.draft=new Mosaic(m.side>=6?min:m.side+1);
                }else if(name.equals("撤销")){if(!m.rects.isEmpty())m.rects.remove(m.rects.size()-1);}
                else if(name.equals("补齐")){
                    if(m.left()!=n-m.rects.size()){WallTools.hint(a,"剩余格数需等于未分配的路数，先拖出大窗口");return;}
                    for(int i=0;i<m.side*m.side;i++)m.put(i,i);
                }else m.rects.clear();
                editor.update();
            });
        }
        p.addView(WallTools.text(a,"点击单格或拖出矩形。按绘制顺序分配窗口，铺满后可应用。切换网格会清空草稿。"));
        AlertDialog dlg=new MaterialAlertDialogBuilder(a).setTitle("自由分区 · "+n+" 路").setView(WallTools.scroll(a,p))
            .setNegativeButton("取消",null).setNeutralButton("模板",null).setPositiveButton("应用",null).show();
        dlg.getButton(-1).setOnClickListener(v->{
            if(!editor.draft.complete(n)){WallTools.hint(a,"请恰好划分 "+n+" 个窗口并铺满");return;}
            dlg.dismiss();apply.accept(editor.draft);
        });
        dlg.getButton(-3).setOnClickListener(v->{
            String[] options=new String[6];
            for(int j=0;j<6;j++){
                int slot=j%3+1;boolean exists=store.contains(n+"/"+slot);
                options[j]=(j<3?"读取":exists?"覆盖保存":"保存")+"模板 "+slot+(j<3&&!exists?" · 空":"");
            }
            new MaterialAlertDialogBuilder(a).setTitle(n+" 路模板").setItems(options,(d,j)->{
                String key=n+"/"+(j%3+1);
                if(j<3){Mosaic m=Mosaic.unpack(store.getString(key,""),n);
                    if(m==null){WallTools.hint(a,"模板为空");return;}editor.draft=m;editor.update();}
                else if(editor.draft.complete(n)){store.edit().putString(key,editor.draft.pack()).apply();WallTools.hint(a,"模板已保存");}
                else WallTools.hint(a,"请先完成分区");
            }).show();
        });
    }
    private void update(){note.setText(draft.side+"×"+draft.side+" 网格 · 已分配 "+draft.rects.size()+"/"+n+" · 余 "+draft.left()+" 格");invalidate();}
    @Override protected void onDraw(Canvas c){
        float w=(float)getWidth()/draft.side,h=(float)getHeight()/draft.side;
        brush.setColor(0xffe1e7e9);for(int i=0;i<draft.side;i++)for(int j=0;j<draft.side;j++)c.drawRect(i*w+2,j*h+2,(i+1)*w-2,(j+1)*h-2,brush);
        int k=0;brush.setTextAlign(Paint.Align.CENTER);brush.setTextSize(16*getResources().getDisplayMetrics().scaledDensity);
        for(int[] p:draft.rects){brush.setColor(0xffb0d5d2);c.drawRect(p[0]*w+2,p[1]*h+2,p[2]*w-2,p[3]*h-2,brush);
            brush.setColor(0xff153c43);c.drawText(String.valueOf(++k),(p[0]+p[2])*w/2,(p[1]+p[3])*h/2-(brush.descent()+brush.ascent())/2,brush);}
        if(from>=0){int s=draft.side;brush.setColor(0x804079fa);c.drawRect(Math.min(from%s,to%s)*w,Math.min(from/s,to/s)*h,(Math.max(from%s,to%s)+1)*w,(Math.max(from/s,to/s)+1)*h,brush);}
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        int s=draft.side;int k=Math.max(0,Math.min(s-1,(int)(e.getY()*s/getHeight())))*s+Math.max(0,Math.min(s-1,(int)(e.getX()*s/getWidth())));
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:getParent().requestDisallowInterceptTouchEvent(true);from=to=k;break;
            case MotionEvent.ACTION_MOVE:to=k;break;
            case MotionEvent.ACTION_UP:
                if(draft.rects.size()>=n||!draft.put(from,k))Toast.makeText(getContext(),"窗口已满或区域重叠",Toast.LENGTH_SHORT).show();
                else if(draft.left()<n-draft.rects.size()||(draft.rects.size()==n&&draft.left()>0)){
                    draft.rects.remove(draft.rects.size()-1);Toast.makeText(getContext(),"请为剩余窗口留出合适的格数",Toast.LENGTH_SHORT).show();}
                from=-1;update();break;
            case MotionEvent.ACTION_CANCEL:from=-1;break;
        }
        invalidate();return true;
    }
}
