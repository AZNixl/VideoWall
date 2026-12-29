package com.aznixl.videowall;
import java.util.*;
/** Run with java -ea after compiling alongside WallFilter and BorderScan. */
public final class LibraryCheck {
    static int[] frame(int x,int y){
        int[] p=new int[320*180];for(int j=y;j<180-y;j++)Arrays.fill(p,j*320+x,(j+1)*320-x,0xff808080);return p;
    }
    public static void main(String[] args){
        WallFilter f=new WallFilter();f.search("旅行  MOV");f.shape=2;f.size=3;f.time=2;
        assert f.matches("A.mov","电影/旅行",1080,1920,60000);
        assert !f.matches("A.mov","视频",1080,1920,60000);
        assert !f.matches("A.mov","旅行",1920,1080,60000);
        assert !f.matches("A.mov","旅行",1080,1920,300000);
        assert !f.matches("A.mov","旅行",720,1280,60000);
        f.search("");f.size=6;f.shape=4;f.time=5;assert f.matches("a","b",0,0,0);
        List<Integer> source=new ArrayList<>();for(int i=0;i<16;i++)source.add(i);
        Random rand=new Random(8);
        for(int n=1;n<=16;n++)for(int k=0;k<100;k++){
            List<Integer> draw=WallFilter.sample(source,n,rand);assert new HashSet<>(draw).size()==n&&source.get(0)==0;
            int first=draw.get(0);WallFilter.move(draw,first,draw.get(n-1));assert draw.get(n-1)==first;
            WallFilter.move(draw,first,draw.get(0));assert draw.get(0)==first;
        }
        for(int[] xy:new int[][]{{0,0},{0,20},{35,0},{32,18}}){
            BorderScan scan=new BorderScan(320,180);for(int i=0;i<5;i++)scan.add(frame(xy[0],xy[1]));
            assert Math.abs(scan.result()[0]-Math.max(0,xy[0]-1)/320f)<.001;
            assert Math.abs(scan.result()[1]-Math.max(0,xy[1]-1)/180f)<.001;
        }
        BorderScan dark=new BorderScan(320,180);for(int i=0;i<5;i++)dark.add(new int[320*180]);assert dark.result()[1]==0;
        BorderScan unsafe=new BorderScan(320,180);for(int i=0;i<4;i++)unsafe.add(frame(0,20));
        int[] withCaption=frame(0,20);Arrays.fill(withCaption,170*320+10,170*320+100,-1);unsafe.add(withCaption);assert unsafe.result()[1]==0;
        System.out.println("PASS filter intersections, 1600 draws/moves, symmetric bars, dark frames, subtitle veto");
    }
}
