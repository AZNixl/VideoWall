package com.aznixl.videowall;

/** Standalone Java 17 check; run with -ea. */
public final class ClipToolsCheck {
    private static void reject(Runnable action){
        try{action.run();throw new AssertionError("invalid input accepted");}catch(IllegalArgumentException expected){}
    }
    public static void main(String[] args){
        for(long t:new long[]{0,1,1000,60000,3600012,7472288,2147483647L})assert ClipPlan.parse(ClipPlan.time(t))==t;
        for(String bad:new String[]{"-1","",":5","1:60","1:00:60","NaN","1.0001","1:2:3:4"})reject(()->ClipPlan.parse(bad));
        assert ClipPlan.parse("35：00")==2100000L;
        assert ClipPlan.parse("10.25")==10250;
        for(int n=1;n<=9;n++)for(int i=0;i<1000;i++){
            long left=i*3000L,right=left+120001+i;
            ClipPlan p=ClipPlan.split("file",right+500,left,right,n,0);
            ClipPlan f=ClipPlan.split("file",right+500,left,right,n,10000);
            assert p.start[0]==left&&p.end[n-1]==right&&f.start[0]==left&&f.end[n-1]==right;
            for(int k=1;k<n;k++){
                assert p.start[k]==p.end[k-1];assert f.start[k]-f.start[k-1]==10000;
                assert f.end[k]-f.start[k]==f.end[0]-f.start[0];
            }
        }
        reject(()->ClipPlan.split("a",81000,0,80999,9,10000));
        reject(()->ClipPlan.split("a",5000,0,6000,4,0));
        reject(()->ClipPlan.split("a",5000,0,5000,6,0));
        reject(()->new ClipPlan(new String[]{"a"},new long[]{1000},new long[]{999},0));
        ClipPlan multi=new ClipPlan(new String[]{"a","b"},new long[]{5000,0},new long[]{9000,3000},0);
        assert multi.sources[1].equals("b")&&multi.end[0]==9000;
        for(int n=2;n<=16;n++){
            Mosaic m=new Mosaic(4);int count=n-1;
            // Fill with complete rows first, then split rows until the requested count fits.
            int side=(int)Math.ceil(Math.sqrt(n));m=new Mosaic(side);int rest=n-side;
            for(int y=0;y<side;y++){
                int extra=Math.min(rest,side-1);rest-=extra;
                for(int x=0;x<extra;x++)assert m.put(y*side+x,y*side+x);
                assert m.put(y*side+extra,(y+1)*side-1);
            }
            assert m.complete(n)&&!m.put(0,0)&&Mosaic.unpack(m.pack(),n+1)==null;
            Mosaic saved=Mosaic.unpack(m.pack(),n);assert saved!=null&&saved.pack().equals(m.pack());
            int[] order=new int[n];for(int j=0;j<n;j++)order[j]=n-1-j;
            for(int w:new int[]{1081,2401}){
                int h=3482-w,area=0;var boxes=saved.plan(w,h,n,order).boxes;
                for(var a:boxes){area+=a.width*a.height;for(var b:boxes)if(a!=b)assert a.x+a.width<=b.x||b.x+b.width<=a.x||a.y+a.height<=b.y||b.y+b.height<=a.y;}
                assert area==w*h;
            }
        }
        System.out.println("PASS: 9000 range/interval pairs, parsing, invalid bounds, mixed sources, 2-16 lane templates");
    }
}
