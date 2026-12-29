package com.aznixl.videowall;

import android.content.Context;
import org.json.*;
import java.util.*;

/** 最近及命名视频墙共用的快照，不持有播放器、文件内容或临时授权。 */
final class WallSession {
    static final class Row {
        long id, added, bytes;
        int position, mode;
        int level=100, audible=100;
        int policy, interval;
        int sourceOverride=-1, positionOverride=-1;
        boolean running, locked;
        float scale, x, y, trimX, trimY;

        Row(MediaItem item, int ms, boolean playing, boolean lock, WallVideoView view) {
            id=item.id; added=item.dateAdded; bytes=item.sizeBytes;
            position=Math.max(0,ms); running=playing; locked=lock;
            trimX=view.trimX();trimY=view.trimY();
            mode=view.mode(); scale=view.scaleFactor(); x=view.panX(); y=view.panY();
        }

        Row(JSONObject o) throws JSONException {
            policy=WallPolicy.validMode(o.optInt("policy",0));
            sourceOverride=o.optInt("sourceOverride",-1);
            positionOverride=o.optInt("positionOverride",-1);
            if (sourceOverride<0 || sourceOverride>2) sourceOverride=-1;
            if (positionOverride<0 || positionOverride>1) positionOverride=-1;
            interval=policy==WallPolicy.TIMED ? WallPolicy.interval(o.optInt("interval",30)) : 0;
            level=Math.max(0,Math.min(100,o.optInt("level",100)));
            audible=Math.max(1,Math.min(100,o.optInt("audible",100)));
            id=o.getLong("id"); added=o.getLong("added"); bytes=o.getLong("bytes");
            position=Math.max(0,o.getInt("ms")); mode=o.getInt("mode");
            running=o.getBoolean("play"); locked=o.getBoolean("lock");
            trimX=(float)o.optDouble("trimX",0);trimY=(float)o.optDouble("trimY",0);
            scale=(float)o.getDouble("scale"); x=(float)o.getDouble("x"); y=(float)o.getDouble("y");
            if (!Float.isFinite(scale) || !Float.isFinite(x) || !Float.isFinite(y))
                throw new JSONException("Invalid transform");
        }

        boolean matches(MediaItem item) {
            return item.id==id && item.dateAdded==added && item.sizeBytes==bytes;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id",id).put("added",added).put("bytes",bytes)
                    .put("policy",policy).put("interval",interval)
                    .put("sourceOverride",sourceOverride).put("positionOverride",positionOverride)
                    .put("level",level).put("audible",audible)
                    .put("ms",position).put("mode",mode).put("play",running).put("lock",locked)
                    .put("trimX",trimX).put("trimY",trimY)
                    .put("scale",scale).put("x",x).put("y",y);
        }
    }

    final List<Row> rows=new ArrayList<>();
    int layout, audio, focus, shuffle;
    boolean fill, manual, random;
    int[] flat, top;

    private static android.content.SharedPreferences store(Context c) {
        return c.getSharedPreferences("wall_session_v1",Context.MODE_PRIVATE);
    }
    static void clear(Context c) { store(c).edit().remove("last").apply(); }

    private JSONArray order(int[] ids) {
        JSONArray a=new JSONArray();
        for (int i=0;i<rows.size();i++) a.put(ids[i]);
        return a;
    }
    private int[] parse(JSONArray a) throws JSONException {
        int[] ids=new int[rows.size()];
        boolean[] used=new boolean[ids.length];
        for (int i=0;i<ids.length;i++) {
            int id=a.getInt(i);
            if (id<0 || id>=ids.length || used[id]) throw new JSONException("Invalid order");
            used[id]=true; ids[i]=id;
        }
        return ids;
    }

    void save(Context context) {
        String raw=encode();if(raw!=null)store(context).edit().putString("last",raw).apply();
    }
    String encode() {
        try {
            JSONArray a=new JSONArray();
            for (Row row:rows) a.put(row.json());
            JSONObject o=new JSONObject().put("rows",a).put("layout",layout).put("fill",fill)
                    .put("audio",audio).put("focus",focus).put("shuffle",shuffle).put("random",random)
                    .put("manual",manual).put("flat",order(flat)).put("top",order(top));
            return o.toString();
        } catch (JSONException | RuntimeException ignored) { return null; }
    }

    static WallSession load(Context context,int limit) {
        return decode(store(context).getString("last",""),limit);
    }
    static WallSession decode(String raw,int limit){
        try {
            if (raw.isEmpty()) return null;
            JSONObject o=new JSONObject(raw);
            JSONArray a=o.getJSONArray("rows");
            if (a.length()==0 || a.length()>limit) return null;
            WallSession s=new WallSession();
            Set<Long> seen=new HashSet<>();
            for (int i=0;i<a.length();i++) {
                Row row=new Row(a.getJSONObject(i));
                if (!seen.add(row.id)) return null;
                s.rows.add(row);
            }
            s.layout=o.getInt("layout"); s.fill=o.getBoolean("fill");
            s.audio=o.getInt("audio"); s.focus=o.getInt("focus");
            s.shuffle=o.getInt("shuffle"); s.random=o.getBoolean("random");
            s.manual=o.getBoolean("manual");
            if (s.layout<0 || s.layout>3 || s.shuffle<0 || s.shuffle>2
                    || s.focus<0 || s.focus>=a.length()
                    || (s.audio<0 || s.audio>Prefs.AUDIO_DUCK)) return null;
            s.flat=s.parse(o.getJSONArray("flat")); s.top=s.parse(o.getJSONArray("top"));
            return s;
        } catch (JSONException | RuntimeException ignored) { return null; }
    }

    int[] remap(int[] order,List<Integer> kept) {
        int[] result=new int[Math.max(4,kept.size())];
        int j=0;
        for (int old:order) {
            int index=kept.indexOf(old);
            if (index>=0) result[j++]=index;
        }
        for (;j<result.length;j++) result[j]=j;
        return result;
    }
}
