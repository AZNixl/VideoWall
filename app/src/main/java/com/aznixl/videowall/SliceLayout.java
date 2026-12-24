package com.aznixl.videowall;

/** Display positions map to stable slice IDs. Players, clipping ranges and audio never move. */
final class SliceLayout {
    final int[] order;
    int mode;
    int full=-1;
    Mosaic custom;
    SliceLayout(int count) { order=new int[count]; reset(); }
    void reset(){
        custom=null;mode=WallLayoutEngine.GRID;
        for(int i=0;i<order.length;i++)order[i]=i;
    }
    void swap(int a,int b){
        for(int k=0;k<order.length;k++){
            if(order[k]==a)order[k]=b;
            else if(order[k]==b)order[k]=a;
        }
    }
    void top(int id){
        custom=null;
        if(mode!=WallLayoutEngine.COMPOSITE)mode=WallLayoutEngine.TOP_GRID;
        swap(id,order[mode==WallLayoutEngine.COMPOSITE?1:0]);
    }
    void primary(int id){
        custom=null;
        mode=WallLayoutEngine.COMPOSITE;
        swap(id,order[0]);
    }
    WallLayoutEngine.Box[] boxes(int w,int h){
        int n=order.length;
        if(full>=0)return WallLayoutEngine.calculate(w,h,n,n,mode,true,full,order).boxes;
        if(custom!=null)return custom.plan(w,h,n,order).boxes;
        if(n==2 && mode==WallLayoutEngine.TOP_GRID){
            int y=Math.min(Math.round(w*9f/16),h/2);
            WallLayoutEngine.Box[] result=new WallLayoutEngine.Box[2];
            result[order[0]]=new WallLayoutEngine.Box(0,0,w,y,false);
            result[order[1]]=new WallLayoutEngine.Box(0,y,w,h,false);
            return result;
        }
        return WallLayoutEngine.calculate(w,h,n,n,mode,true,-1,order).boxes;
    }
}
