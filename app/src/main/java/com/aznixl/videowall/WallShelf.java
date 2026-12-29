package com.aznixl.videowall;
import android.app.Activity;
import android.content.SharedPreferences;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import java.util.function.Consumer;

/** Separate from autosave: opening a preset never overwrites that preset. */
final class WallShelf {
    private final Activity a;
    private final SharedPreferences db;
    WallShelf(Activity host){a=host;db=a.getSharedPreferences("named_walls_v1",0);}
    private void message(String s){Toast.makeText(a,s,Toast.LENGTH_SHORT).show();}
    void save(WallSession wall){
        String data=wall==null?null:wall.encode();
        if(data==null){message("请等视频墙准备完成");return;}
        edit(null,data,null);
    }
    private void edit(String old,String raw,Consumer<WallSession> resume){
        EditText input=new EditText(a);input.setHint("例如：旅行对比");input.setSingleLine(true);input.setSelectAllOnFocus(true);
        if(old!=null)input.setText(old);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(40)});
        AlertDialog dlg=new MaterialAlertDialogBuilder(a).setTitle(old==null?"保存当前视频墙":"重命名视频墙").setView(input)
                .setNegativeButton("取消",null).setPositiveButton("保存",null).show();
        dlg.getButton(-1).setOnClickListener(v->{
            String name=input.getText().toString().trim();if(name.isEmpty()){input.setError("请填写名称");return;}
            Runnable write=()->{
                SharedPreferences.Editor e=db.edit();if(old!=null)e.remove(old);e.putString(name,raw).apply();
                dlg.dismiss();message("已保存："+name);if(resume!=null)show(resume);
            };
            if(!name.equals(old)&&db.contains(name))new MaterialAlertDialogBuilder(a).setMessage("覆盖已有的「"+name+"」？")
                .setPositiveButton("覆盖",(d,i)->write.run()).setNegativeButton("取消",null).show();else write.run();
        });
    }
    void show(Consumer<WallSession> resume){
        ArrayList<String> names=new ArrayList<>(db.getAll().keySet());Collections.sort(names,String.CASE_INSENSITIVE_ORDER);
        if(names.isEmpty()){message("播放中点击布局 → 保存当前视频墙");return;}
        String[] rows=new String[names.size()];
        for(int i=0;i<rows.length;i++){
            String name=names.get(i);WallSession w=WallSession.decode(db.getString(name,""),16);
            rows[i]=name+"  ·  "+(w==null?"记录不可用":w.rows.size()+" 路");
        }
        new MaterialAlertDialogBuilder(a).setTitle("我的视频墙").setItems(rows,(dialog,i)->{
            String name=names.get(i),raw=db.getString(name,"");
            new MaterialAlertDialogBuilder(a).setTitle(name).setItems(new String[]{"恢复播放","重命名","删除会话"},(d,k)->{
                if(k==0){WallSession wall=WallSession.decode(raw,16);if(wall!=null)resume.accept(wall);else message("记录不可用");}
                else if(k==1)edit(name,raw,resume);
                else new MaterialAlertDialogBuilder(a).setMessage("删除「"+name+"」？不会删除视频。")
                    .setNegativeButton("取消",null).setPositiveButton("删除",(x,j)->{db.edit().remove(name).apply();if(!db.getAll().isEmpty())show(resume);}).show();
            }).setNegativeButton("返回",(d,k)->show(resume)).show();
        }).setNegativeButton("关闭",null).show();
    }
}
