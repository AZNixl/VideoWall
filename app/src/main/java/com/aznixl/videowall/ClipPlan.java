package com.aznixl.videowall;

import java.util.Locale;

/** Absolute, half-open millisecond bounds, including overlapping fixed-offset streams. */
final class ClipPlan {
    final String[] sources;
    final long[] start,end;
    final long step;
    ClipPlan(String[] u,long[] a,long[] b,long spacing) {
        if(u==null||a==null||b==null||u.length<1||u.length>9||a.length!=u.length||b.length!=u.length)
            throw new IllegalArgumentException("请选择 1 至 9 个片段");
        for(int i=0;i<u.length;i++) if(u[i]==null||u[i].isEmpty()||a[i]<0||b[i]<=a[i]||b[i]-a[i]<1000||b[i]>Integer.MAX_VALUE*1000L)
            throw new IllegalArgumentException("每段至少 1 秒，结束须晚于开始");
        sources=u.clone();start=a.clone();end=b.clone();step=spacing;
    }
    static ClipPlan split(String uri,long duration,long from,long to,int n,long step){
        if(n<1||n>9||duration<=0||duration>Integer.MAX_VALUE*1000L||from<0||from>=to||to>duration)
            throw new IllegalArgumentException("请检查起止时间，不能超过视频时长");
        long span=to-from;
        if(step<0||step>span||(step>0 && span-step*(n-1)<1000))
            throw new IllegalArgumentException("间隔过长，请减小间隔或路数");
        if(step==0&&span<n*1000L)throw new IllegalArgumentException("每段至少 1 秒，请减少路数");
        String[] u=new String[n];long[] a=new long[n],b=new long[n];
        for(int i=0;i<n;i++){
            u[i]=uri;
            a[i]=from+(step==0?span*i/n:step*i);
            b[i]=step==0?from+span*(i+1)/n:a[i]+span-step*(n-1);
        }
        return new ClipPlan(u,a,b,step);
    }
    static long parse(String text){
        String[] parts=text.trim().replace('：',':').split(":",-1);
        if(parts.length>3)throw invalid();
        long total=0;
        for(int i=0;i<parts.length;i++){
            String s=parts[i];boolean last=i==parts.length-1;
            if(!s.matches(last?"[0-9]{1,10}(\\.[0-9]{1,3})?":"[0-9]{1,10}"))throw invalid();
            long ms=new java.math.BigDecimal(s).movePointRight(3).longValueExact();
            if(i>0&&ms>=60000)throw invalid();
            total=total*60+ms;
            if(total>Integer.MAX_VALUE*1000L)throw invalid();
        }
        return total;
    }
    static IllegalArgumentException invalid(){return new IllegalArgumentException("请输入秒数、分:秒或时:分:秒（最多三位小数）");}
    static String time(long ms){
        String s=String.format(Locale.ROOT,"%02d:%02d:%02d",ms/3600000,ms/60000%60,ms/1000%60);
        return ms%1000==0?s:s+String.format(Locale.ROOT,".%03d",ms%1000);
    }
}
