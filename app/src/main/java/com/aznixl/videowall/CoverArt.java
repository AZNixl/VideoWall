package com.aznixl.videowall;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.AtomicFile;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.*;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** No network requests from ordinary browsing. All durable output is private cover JPEGs. */
final class CoverArt {
    private final Activity host;
    private final Runnable changed;
    private final ExecutorService work=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean();
    private volatile boolean closed;
    private volatile String token="";
    private int searchGeneration;
    CoverArt(Activity a,Runnable op){host=a;changed=op;}
    void close(){closed=true;token="";work.shutdownNow();}
    private void post(Runnable action){host.runOnUiThread(()->{if(!closed&&!host.isFinishing()&&!host.isDestroyed())action.run();});}
    private void say(String text){post(()->Toast.makeText(host,text,Toast.LENGTH_LONG).show());}
    private static File root(Context c){return new File(c.getFilesDir(),"wall-covers");}
    static String key(MediaItem item){return item.id+"_"+item.dateAdded+"_"+item.sizeBytes+"_"+item.name.hashCode();}
    private static File file(Context c,MediaItem item){return new File(root(c),key(item)+".jpg");}
    static synchronized Bitmap read(Context c,MediaItem item){
        File f=file(c,item);if(!f.isFile())return null;
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=2;opts.inPreferredConfig=Bitmap.Config.RGB_565;
        try{return BitmapFactory.decodeFile(f.getPath(),opts);}catch(RuntimeException bad){return null;}
    }
    static synchronized int clear(Context c){
        File[] files=root(c).listFiles();int n=0;
        if(files!=null)for(File f:files)if(f.isFile()&&f.delete())n++;
        bump(c);return n;
    }
    static long version(Context c){return c.getSharedPreferences("cover_art",0).getLong("version",0);}
    private static void bump(Context c){c.getSharedPreferences("cover_art",0).edit().putLong("version",version(c)+1).apply();}
    private static synchronized void remove(Context c,MediaItem it){new AtomicFile(file(c,it)).delete();bump(c);}
    private static synchronized void write(Context c,MediaItem it,Bitmap image)throws IOException{
        File dir=root(c);if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        AtomicFile f=new AtomicFile(file(c,it));FileOutputStream stream=f.startWrite();
        try{
            if(!image.compress(Bitmap.CompressFormat.JPEG,88,stream))throw new IOException();
            f.finishWrite(stream);bump(c);
        }catch(IOException|RuntimeException err){f.failWrite(stream);throw err;}
    }
    private static Bitmap decode(byte[] bytes){
        if(bytes==null||bytes.length==0||bytes.length>12*1024*1024)return null;
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(o.outWidth<=0||o.outHeight<=0||o.outWidth>20000||o.outHeight>20000)return null;
        o.inSampleSize=1;while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>900)o.inSampleSize*=2;
        o.inJustDecodeBounds=false;return BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
    }
    private Bitmap extract(MediaItem item,int percent){
        MediaMetadataRetriever m=new MediaMetadataRetriever();
        try{
            m.setDataSource(host,item.uri());
            if(percent==0){Bitmap embedded=decode(m.getEmbeddedPicture());if(embedded!=null)return embedded;}
            long duration=item.durationMs;
            if(duration<=0)try{duration=Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));}catch(Exception ignored){}
            long t=duration<=0?-1:duration*(percent==0?15:percent)*10L;
            int mode=MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
            if(Build.VERSION.SDK_INT>=27)return m.getScaledFrameAtTime(t,mode,640,400);
            Bitmap raw=m.getFrameAtTime(t,mode);if(raw==null)return null;
            double scale=Math.min(640d/raw.getWidth(),400d/raw.getHeight());if(scale>=1)return raw;
            Bitmap small=Bitmap.createScaledBitmap(raw,Math.max(1,(int)(raw.getWidth()*scale)),Math.max(1,(int)(raw.getHeight()*scale)),true);
            if(small!=raw)raw.recycle();return small;
        }catch(RuntimeException ex){return null;}finally{try{m.release();}catch(Exception ignored){}}
    }
    void menu(MediaItem item){
        String[] actions={"本地刮削 · 内嵌封面优先","从视频选帧","联网搜索影视海报 · TMDB","恢复系统缩略图"};
        new MaterialAlertDialogBuilder(host).setTitle(item.name).setItems(actions,(d,i)->{
            if(busy.get()){say("正在提取封面，请稍后再试");return;}
            if(i==0)local(Collections.singletonList(item),0,false);
            if(i==1)new MaterialAlertDialogBuilder(host).setTitle("选择附近的关键帧").setItems(new String[]{"10%","25%","50%","75%","90%"},
                (dlg,j)->local(Collections.singletonList(item),new int[]{10,25,50,75,90}[j],false)).show();
            if(i==2)searchDialog(item);
            if(i==3)work.execute(()->{remove(host,item);post(changed);say("已恢复系统缩略图");});
        }).show();
    }
    void batch(List<MediaItem> items){
        if(items.isEmpty()){say("没有可处理的视频");return;}
        new MaterialAlertDialogBuilder(host).setTitle("批量刮削本地封面")
            .setMessage("共 "+items.size()+" 个视频，跳过已有自定义封面。优先读取内嵌图片，否则提取约 15% 位置的关键帧。全程离线，不修改视频。")
            .setPositiveButton("开始",(d,i)->local(new ArrayList<>(items),0,true)).setNegativeButton("取消",null).show();
    }
    private void local(List<MediaItem> items,int percent,boolean skip){
        if(!busy.compareAndSet(false,true)){say("已有任务正在进行");return;}
        AtomicBoolean stop=new AtomicBoolean();
        AlertDialog dialog=new MaterialAlertDialogBuilder(host).setTitle("提取本地封面").setMessage("正在准备…")
            .setNegativeButton("停止",(d,i)->stop.set(true)).show();
        dialog.setCanceledOnTouchOutside(false);dialog.setOnCancelListener(d->stop.set(true));
        work.execute(()->{
            int done=0,success=0,skipped=0;
            try{for(MediaItem item:items){
                if(stop.get()||closed)break;
                int index=++done;post(()->{if(dialog.isShowing())dialog.setMessage(index+" / "+items.size()+"\n"+item.name);});
                if(skip&&file(host,item).isFile()){skipped++;continue;}
                Bitmap bmp=null;
                try{bmp=extract(item,percent);if(bmp!=null&&!stop.get()&&!closed){write(host,item,bmp);success++;}}
                catch(IOException|RuntimeException ignored){}finally{if(bmp!=null)bmp.recycle();}
            }}finally{
                busy.set(false);int count=success;
                String info=(stop.get()?"已停止 · ":"")+"已保存 "+count+"，跳过 "+skipped+"，未保存 "+(items.size()-count-skipped);
                post(()->{if(dialog.isShowing())dialog.dismiss();if(count>0)changed.run();say(info);});
            }
        });
    }
    private void searchDialog(MediaItem item){
        LinearLayout box=new LinearLayout(host);box.setOrientation(LinearLayout.VERTICAL);int pad=WallUi.dp(host,20);box.setPadding(pad,0,pad,pad);
        EditText query=new EditText(host);query.setSingleLine(true);query.setHint("片名");query.setText(CoverTitle.guess(item.name));box.addView(query);
        EditText key=new EditText(host);key.setHint("TMDB API Read Access Token");key.setSingleLine(true);
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);if(Build.VERSION.SDK_INT>=26)key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setText(token);box.addView(key);
        TextView note=new TextView(host);note.setTextSize(15);note.setText("请确认片名。搜索会向 TMDB 提交上方文字，选中结果后下载海报，不上传视频或路径。令牌仅在本页会话内存中使用。\n\nThis product uses the TMDB API but is not endorsed or certified by TMDB.");box.addView(note);
        ScrollView scroll=new ScrollView(host);scroll.addView(box);
        AlertDialog d=new MaterialAlertDialogBuilder(host).setTitle("搜索电影或剧集").setView(scroll)
            .setPositiveButton("搜索",null).setNegativeButton("取消",null).setNeutralButton("清除令牌",null).show();
        d.getButton(-3).setOnClickListener(v->{token="";key.setText("");});
        d.getButton(-1).setOnClickListener(v->{String title=query.getText().toString().trim(),auth=key.getText().toString().trim();
            if(title.isEmpty()||title.length()>150){query.setError("请填写 1–150 字的片名");return;}
            if(auth.isEmpty()||auth.contains("\n")||auth.contains("\r")){key.setError("请填写自己的 TMDB 只读访问令牌");return;}
            token=auth;d.dismiss();search(item,title,auth);
        });
    }
    private static byte[] request(String url,String auth,int max)throws IOException{
        HttpsURLConnection con=(HttpsURLConnection)new URL(url).openConnection();
        try{
            con.setInstanceFollowRedirects(false);con.setConnectTimeout(8000);con.setReadTimeout(12000);
            if(auth!=null)con.setRequestProperty("Authorization","Bearer "+auth);
            int status=con.getResponseCode();if(status!=200)throw new IOException("HTTP "+status);
            try(InputStream input=con.getInputStream();ByteArrayOutputStream buf=new ByteArrayOutputStream()){
                byte[] bytes=new byte[16384];int read;
                while((read=input.read(bytes))!=-1){if(buf.size()+read>max)throw new IOException("大小受限");buf.write(bytes,0,read);}return buf.toByteArray();
            }
        }finally{con.disconnect();}
    }
    private void search(MediaItem item,String title,String auth){
        int epoch=++searchGeneration;say("正在查询 TMDB…");
        work.execute(()->{try{
            String url="https://api.themoviedb.org/3/search/multi?language=zh-CN&include_adult=false&query="+Uri.encode(title);
            JSONArray results=new JSONObject(new String(request(url,auth,1024*1024),java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("results");
            List<String> names=new ArrayList<>(),paths=new ArrayList<>();
            for(int i=0;i<results.length();i++){
                JSONObject obj=results.getJSONObject(i);String type=obj.optString("media_type"),path=obj.optString("poster_path");
                boolean movie="movie".equals(type);if(!movie&&!"tv".equals(type)||!path.matches("/[A-Za-z0-9_-]+\\.(jpg|png|jpeg)"))continue;
                String date=obj.optString(movie?"release_date":"first_air_date");
                names.add(obj.optString(movie?"title":"name")+(date.length()>=4?" · "+date.substring(0,4):"")+(movie?" · 电影":" · 剧集"));paths.add(path);
            }
            post(()->{if(epoch!=searchGeneration)return;if(names.isEmpty()){say("没有找到带海报的结果，请修改片名");return;}
                new MaterialAlertDialogBuilder(host).setTitle("选择匹配项 · TMDB").setItems(names.toArray(new String[0]),(d,i)->preview(item,names.get(i),paths.get(i),epoch))
                    .setNeutralButton("修改片名",(d,i)->searchDialog(item)).setNegativeButton("取消",null).show();});
        }catch(Exception ex){say("HTTP 401".equals(ex.getMessage())?"TMDB 令牌无效，请检查只读访问令牌":"查询失败，请检查网络或改用本地刮削");}});
    }
    private void preview(MediaItem item,String name,String path,int epoch){
        say("正在读取海报…");work.execute(()->{try{
            Bitmap image=decode(request("https://image.tmdb.org/t/p/w342"+path,null,3000000));if(image==null)throw new IOException();
            post(()->{if(epoch!=searchGeneration)return;ImageView v=new ImageView(host);v.setAdjustViewBounds(true);v.setMaxHeight(WallUi.dp(host,350));v.setImageBitmap(image);
                new MaterialAlertDialogBuilder(host).setTitle(name).setView(v).setNegativeButton("取消",null)
                    .setPositiveButton("设为封面",(d,i)->work.execute(()->{try{write(host,item,image);post(changed);say("已保存封面");}catch(Exception ex){say("海报保存失败");}})).show();});
        }catch(Exception ex){say("海报下载失败，原封面未改变");}});
    }
}
