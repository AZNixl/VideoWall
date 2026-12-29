package com.aznixl.videowall;
import java.util.*;

/** No decoding or database I/O during text input. Resolution uses the short display edge. */
final class WallFilter {
    static final String[] SHAPES={"全部方向","横屏","竖屏","正方形","方向未知"};
    static final String[] TIMES={"全部时长","不足 1 分钟","1 至不足 5 分钟","5 至不足 30 分钟","30 分钟及以上","时长未知"};
    static final String[] SIZES={"全部分辨率","低于 720p","720–1079p","1080–1439p","1440–2159p","2160p 及以上","分辨率未知"};
    String query="";
    int shape,time,size;
    String[] words=new String[0];
    void search(String text){query=text.trim();words=query.toLowerCase(Locale.ROOT).split("\\s+");}
    boolean matches(String title,String folder,int width,int height,long duration){
        int shortEdge=Math.min(width,height);
        int orientation=shortEdge<=0?4:width>height?1:width<height?2:3;
        int length=duration<=0?5:duration<60000?1:duration<300000?2:duration<1800000?3:4;
        int resolution=shortEdge<=0?6:shortEdge<720?1:shortEdge<1080?2:shortEdge<1440?3:shortEdge<2160?4:5;
        if((shape!=0&&shape!=orientation)||(time!=0&&time!=length)||(size!=0&&size!=resolution))return false;
        if(query.isEmpty())return true;
        String both=(title+" "+folder).toLowerCase(Locale.ROOT);
        for(String word:words)if(!both.contains(word))return false;
        return true;
    }
    static <T> List<T> sample(List<T> source,int n,Random rng){
        List<T> shuffled=new ArrayList<>(new LinkedHashSet<>(source));
        if(n<1||n>16||n>shuffled.size())throw new IllegalArgumentException();
        Collections.shuffle(shuffled,rng);return new ArrayList<>(shuffled.subList(0,n));
    }
    static <T> boolean move(List<T> list,T from,T to){
        int a=list.indexOf(from),b=list.indexOf(to);if(a<0||b<0||a==b)return false;
        list.add(b,list.remove(a));return true;
    }
}
