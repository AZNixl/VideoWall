package com.aznixl.videowall;

/** Symmetric, persistent borders only. Bright pixels (e.g. subtitles) veto a cut. */
final class BorderScan {
    private final int w,h;
    private int usable, minX=Integer.MAX_VALUE,minY=Integer.MAX_VALUE,maxX,maxY;
    BorderScan(int width,int height){w=width;h=height;}
    private static int light(int c){return ((c>>16&255)*54+(c>>8&255)*183+(c&255)*19)>>8;}
    private boolean black(int[] p,int offset,int step,int count){
        int lit=0,bright=0;
        for(int i=0;i<count;i++,offset+=step){int value=light(p[offset]);
            if(value>28)lit++;
            if(value>68)bright++;
        }
        return lit*100<=count*2 && bright*300<=count;
    }
    private int band(int[] p,boolean horizontal){
        int len=horizontal?h:w,across=horizontal?w:h,step=horizontal?1:w,stride=horizontal?w:1;
        int a=0,b=0,limit=len/4;
        while(a<limit&&black(p,a*stride,step,across))a++;
        while(b<limit&&black(p,(len-1-b)*stride,step,across))b++;
        if(a>=limit||b>=limit||Math.abs(a-b)>Math.max(2,len/40))return 0;
        return Math.min(a,b);
    }
    void add(int[] p){
        if(w<32||h<32||p.length<w*h)return;
        int lit=0,total=0;
        for(int y=h/4;y<h*3/4;y+=2)for(int x=w/4;x<w*3/4;x+=2){if(light(p[y*w+x])>45)lit++;total++;}
        if(lit*5<total)return;
        int x=band(p,false),y=band(p,true);usable++;
        minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);
    }
    private float stable(int lo,int hi,int size){
        if(usable<3||lo<Math.max(3,size/50)||hi-lo>Math.max(2,size/40))return 0;
        return (lo-1f)/size;
    }
    float[] result(){return new float[]{stable(minX,maxX,w),stable(minY,maxY,h)};}
}
