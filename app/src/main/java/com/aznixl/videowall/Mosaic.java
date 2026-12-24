package com.aznixl.videowall;

import java.util.ArrayList;

/** A complete, non-overlapping tiling. Coordinates are cells, not pixels. */
final class Mosaic {
    final int side;
    final ArrayList<int[]> rects=new ArrayList<>();
    Mosaic(int size){if(size<2||size>6)throw new IllegalArgumentException();side=size;}
    boolean put(int a,int b){
        if(a<0||b<0||a>=side*side||b>=side*side)return false;
        int x=Math.min(a%side,b%side),y=Math.min(a/side,b/side);
        int r=Math.max(a%side,b%side)+1,t=Math.max(a/side,b/side)+1;
        for(int[] p:rects)if(x<p[2]&&r>p[0]&&y<p[3]&&t>p[1])return false;
        rects.add(new int[]{x,y,r,t});return true;
    }
    int left(){int free=side*side;for(int[] p:rects)free-=(p[2]-p[0])*(p[3]-p[1]);return free;}
    boolean complete(int n){return rects.size()==n&&left()==0;}
    String pack(){StringBuilder s=new StringBuilder().append(side);for(int[] p:rects)for(int v:p)s.append(v);return s.toString();}
    static Mosaic unpack(String s,int n){
        if(s==null||s.length()!=1+4*n||!s.matches("[0-6]+"))return null;
        int side=s.charAt(0)-48;if(side<2)return null;
        Mosaic m=new Mosaic(side);
        for(int i=1;i<s.length();i+=4){
            int x=s.charAt(i)-48,y=s.charAt(i+1)-48,r=s.charAt(i+2)-48,t=s.charAt(i+3)-48;
            if(x>=r||y>=t||r>side||t>side||!m.put(y*side+x,(t-1)*side+r-1))return null;
        }
        return m.complete(n)?m:null;
    }
    WallLayoutEngine.Plan plan(int w,int h,int capacity,int[] order){
        WallLayoutEngine.Plan out=new WallLayoutEngine.Plan(capacity);out.columns=out.rows=side;
        for(int i=0;i<rects.size();i++){
            int[] p=rects.get(i);
            out.boxes[order[i]]=new WallLayoutEngine.Box(w*p[0]/side,h*p[1]/side,w*p[2]/side,h*p[3]/side,false);
        }
        return out;
    }
}
