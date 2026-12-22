package com.aznixl.videowall;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.*;

/** 在默认布局上对共享边界进行单调映射，保持相邻视频严丝合缝。 */
final class WallDividers extends View {
    private final SharedPreferences store;
    private final Runnable relayout;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int slop;
    private final List<Handle> handles = new ArrayList<>();
    private String key = "";
    private Axis horizontal, vertical;
    private Handle active;
    private float down;
    private int origin;
    private boolean moved;
    private long lastTap;
    private String lastId = "";

    private int dp(int n) { return WallUi.dp(getContext(), n); }

    WallDividers(Context context, Runnable relayout) {
        super(context);
        this.relayout = relayout;
        store = context.getSharedPreferences("wall_dividers_v1", Context.MODE_PRIVATE);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private final class Axis {
        final int[] base, cuts;
        final int length, gap;
        final String prefix;
        Axis(TreeSet<Integer> edges, int length, String prefix) {
            this.length = length;
            this.prefix = prefix;
            base = new int[edges.size()];
            int i = 0, smallest = length;
            for (int edge : edges) {
                base[i] = edge;
                if (i > 0) smallest = Math.min(smallest, edge - base[i-1]);
                i++;
            }
            gap = Math.max(1, Math.min(dp(64), smallest * 2 / 3));
            cuts = base.clone();
            for (i = 1; i < cuts.length - 1; i++) {
                int want = Math.round(length * store.getFloat(prefix+i, base[i]/(float)length));
                cuts[i] = Math.max(cuts[i-1]+gap,
                        Math.min(want, length - gap * (cuts.length-1-i)));
            }
        }
        int map(int edge) { return cuts[Arrays.binarySearch(base,edge)]; }
        void move(int i, int want) {
            for (float ratio : new float[]{.25f, 1f/3, .5f, 2f/3, .75f}) {
                int snap = Math.round(length * ratio);
                if (Math.abs(want-snap) <= dp(6)) { want = snap; break; }
            }
            if (Math.abs(want-base[i]) <= dp(5)) want = base[i];
            cuts[i] = Math.max(cuts[i-1]+gap, Math.min(cuts[i+1]-gap, want));
        }
        void reset() {
            SharedPreferences.Editor editor = store.edit();
            for (int i=1; i<cuts.length-1; i++) editor.remove(prefix+i);
            editor.apply();
            System.arraycopy(base,0,cuts,0,base.length);
        }
    }

    private final class Handle {
        final Axis axis;
        final int index;
        final boolean x;
        final int cx, cy;
        Handle(Axis axis, int index, boolean x, int cx, int cy) {
            this.axis=axis; this.index=index; this.x=x; this.cx=cx; this.cy=cy;
        }
        String id() { return axis.prefix+index; }
    }

    void adjust(WallLayoutEngine.Plan plan, int width, int height,
                int count, int mode, boolean fill, int zoom) {
        handles.clear();
        if (zoom >= 0 || count < 2) {
            cancelDrag(); key=""; invalidate(); return;
        }
        String next = mode+":"+count+":"+fill+":"+(width>=height ? "L" : "P")+":";
        if (horizontal==null || vertical==null || !next.equals(key) || horizontal.length!=width || vertical.length!=height) {
            cancelDrag();
            key=next;
            TreeSet<Integer> xs=new TreeSet<>(), ys=new TreeSet<>();
            xs.add(0); xs.add(width); ys.add(0); ys.add(height);
            for (WallLayoutEngine.Box b:plan.boxes) if (b!=null) {
                xs.add(b.x); xs.add(b.x+b.width);
                ys.add(b.y); ys.add(b.y+b.height);
            }
            horizontal=new Axis(xs,width,key+"x");
            vertical=new Axis(ys,height,key+"y");
        }
        for (int i=0; i<plan.boxes.length; i++) {
            WallLayoutEngine.Box b=plan.boxes[i];
            if (b==null) continue;
            plan.boxes[i]=new WallLayoutEngine.Box(horizontal.map(b.x),vertical.map(b.y),
                    horizontal.map(b.x+b.width),vertical.map(b.y+b.height),b.secondary);
        }
        addHandles(horizontal,true,plan);
        addHandles(vertical,false,plan);
        invalidate();
    }

    private void addHandles(Axis a, boolean x, WallLayoutEngine.Plan plan) {
        for (int i=1; i<a.cuts.length-1; i++) {
            int cut=a.cuts[i], start=Integer.MAX_VALUE, end=0;
            for (WallLayoutEngine.Box b:plan.boxes) {
                if (b==null || (x ? b.x : b.y)!=cut) continue;
                int first=x ? b.y : b.x;
                start=Math.min(start,first);
                end=Math.max(end,first+(x ? b.height : b.width));
            }
            if (start>=end) continue;
            int middle=start+Math.round((end-start)*(x ? .42f : .58f));
            handles.add(new Handle(a,i,x,x ? cut : middle,x ? middle : cut));
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        for (Handle h:handles) {
            float dx=dp(h.x ? 4 : 17), dy=dp(h.x ? 17 : 4);
            paint.setColor(0xB51A202B);
            canvas.drawRoundRect(h.cx-dx-3,h.cy-dy-3,h.cx+dx+3,h.cy+dy+3,dp(6),dp(6),paint);
            paint.setColor(active!=null && active.id().equals(h.id()) ? PlayerUi.FOCUS : 0xE6FFFFFF);
            canvas.drawRoundRect(h.cx-dx,h.cy-dy,h.cx+dx,h.cy+dy,dp(5),dp(5),paint);
        }
    }

    void clearLayout() {
        cancelDrag();
        lastTap = 0;
        key = "";
        handles.clear();
        invalidate();
    }

    boolean dragging() { return active!=null; }
    void cancelDrag() {
        if (active!=null) {
            active.axis.cuts[active.index]=origin;
            active=null;
            invalidate();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if (action==MotionEvent.ACTION_DOWN) {
            if (active!=null) cancelDrag();
            double best=dp(22);
            for (Handle h:handles) {
                double distance=Math.hypot(event.getX()-h.cx,event.getY()-h.cy);
                if (distance<best) { best=distance; active=h; }
            }
            if (active==null) {
                lastTap=0;
                return false;
            }
            origin=active.axis.cuts[active.index];
            down=active.x ? event.getX() : event.getY();
            moved=false;
            invalidate();
            return true;
        }
        if (active==null) return true;
        if (action==MotionEvent.ACTION_CANCEL || event.getPointerCount()!=1) {
            cancelDrag(); lastTap=0; relayout.run(); return true;
        }
        float delta=(active.x ? event.getX() : event.getY())-down;
        if (Math.abs(delta)>slop) moved=true;
        if (moved) active.axis.move(active.index,origin+Math.round(delta));
        if (action==MotionEvent.ACTION_UP) {
            Handle h=active;
            active=null;
            long now=event.getEventTime();
            if (moved) {
                store.edit().putFloat(h.id(),h.axis.cuts[h.index]/(float)h.axis.length).apply();
                lastTap=0;
            } else if (lastId.equals(h.id()) && now-lastTap<=ViewConfiguration.getDoubleTapTimeout()) {
                h.axis.reset();
                lastTap=0;
            } else {
                lastId=h.id(); lastTap=now;
            }
        }
        if (moved || action==MotionEvent.ACTION_UP) relayout.run();
        return true;
    }
}
