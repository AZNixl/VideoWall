package com.aznixl.videowall;

/** Stable lane identity: display order never changes the source or its local boundaries. */
final class SliceGroups {
    static final int LIMIT=16;
    final int[] counts, source, local;
    final long[] start,end;
    final int total;
    static int cap(int videos){
        if(videos<1||videos>4)throw new IllegalArgumentException("请选择 1–4 部视频");
        return LIMIT/videos;
    }
    SliceGroups(int[] sizes){
        int max=cap(sizes.length),sum=0;counts=sizes.clone();
        for(int count:counts){
            if(count<2||count>max)throw new IllegalArgumentException("每部应选 2–"+max+" 路");
            sum+=count;
        }
        total=sum;source=new int[sum];local=new int[sum];start=new long[sum];end=new long[sum];
        int lane=0;
        for(int g=0;g<counts.length;g++)for(int j=0;j<counts[g];j++){
            source[lane]=g;local[lane++]=j;
        }
    }
    void measure(int g,long ms){
        int count=counts[g];
        if(ms<1000L*count||ms>Long.MAX_VALUE/count)throw new IllegalArgumentException((char)('A'+g)+" 时长不足或不可读，请减少路数或更换视频");
        for(int i=0;i<total;i++)if(source[i]==g){
            start[i]=ms*local[i]/count;end[i]=ms*(local[i]+1)/count;
        }
    }
    String label(int i){return (counts.length==1?"":String.valueOf((char)('A'+source[i])))+(local[i]+1);}
    // Each source occupies its own strip, or one quadrant for four sources.
    WallLayoutEngine.Box[] grouped(int w,int h,int[] order){
        WallLayoutEngine.Box[] out=new WallLayoutEngine.Box[total];int offset=0;
        int across=counts.length==4?2:w>=h?counts.length:1;
        int down=counts.length/across;
        for(int g=0;g<counts.length;g++){
            int x=w*(g%across)/across,y=h*(g/across)/down;
            int width=w*(g%across+1)/across-x,height=h*(g/across+1)/down-y;
            int n=counts[g],cols=1;double best=Double.MAX_VALUE;
            for(int c=1;c<=n;c++){
                int rows=(n+c-1)/c;
                double cost=Math.abs(Math.log((double)width*rows/(height*c)))+.32*(rows*c-n);
                if(cost<best){cols=c;best=cost;}
            }
            int rows=(n+cols-1)/cols;
            for(int j=0;j<n;j++){
                int row=j/cols,col=j%cols,k=Math.min(cols,n-row*cols);
                out[order[offset+j]]=new WallLayoutEngine.Box(x+width*col/k,y+height*row/rows,
                    x+width*(col+1)/k,y+height*(row+1)/rows,false);
            }
            offset+=n;
        }
        return out;
    }
}
