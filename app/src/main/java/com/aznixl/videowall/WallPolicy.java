package com.aznixl.videowall;

import android.content.Context;
import android.widget.EditText;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** 每个窗口独立计时。换源只复制策略，不复制上一条的完成事件。 */
final class WallPolicy {
    static final int INHERIT=0, STOP=1, LOOP=2, NEXT=3, RANDOM=4, TIMED=5;
    static final String[] NAMES={"跟随全局设置","播完停止","单片循环","同文件夹顺序播放","播完随机换片","定时随机换片"};
    int mode, seconds;
    // -1 表示沿用视频墙来源和随机起播设置。
    int sourceOverride = -1, positionOverride = -1;

    int source(int fallback) {
        return sourceOverride >= 0 && sourceOverride <= 2 ? sourceOverride : fallback;
    }

    boolean randomPosition(boolean fallback) {
        return positionOverride < 0 ? fallback : positionOverride == 1;
    }

    void setSource(int source, int position) {
        sourceOverride = source >= 0 && source <= 2 ? source : -1;
        positionOverride = position == 0 || position == 1 ? position : -1;
    }

    void copyFrom(WallPolicy old) {
        configure(old.mode,old.seconds);
        setSource(old.sourceOverride,old.positionOverride);
    }

    long remainingSeconds(Prefs prefs) {
        return Math.max(0L,(period(prefs)*1000L-elapsed+999L)/1000L);
    }

    boolean automatic(Prefs prefs) {
        return effective(prefs) >= NEXT;
    }

    String status(Prefs prefs, boolean locked, boolean running, boolean allowed) {
        int type=effective(prefs);
        if (locked) return "已锁定";
        if (exhausted && type >= NEXT) return "无候选";
        if (type==LOOP) return "循环";
        if (type==STOP) return "播完停";
        if (ended) return allowed ? "换片中" : "待换片";
        if (type==TIMED) {
            long left=remainingSeconds(prefs);
            String value=left>=60 ? (left/60)+":"+(left%60<10 ? "0" : "")+(left%60) : left+"秒";
            return running && allowed ? value : "Ⅱ "+value;
        }
        return type==NEXT ? "顺序" : "播完随机";
    }
    long elapsed, last;
    boolean ended, exhausted, waitingAtEnd;

    static int validMode(int v) { return v>=0 && v<NAMES.length ? v : INHERIT; }
    static int interval(int v) { return v>=5 && v<=86400 ? v : 30; }
    int effective(Prefs p) { return mode==INHERIT ? p.defaultPolicy() : mode; }
    int period(Prefs p) { return seconds==0 ? p.rotationSeconds() : seconds; }
    String label(Prefs p) {
        int type=effective(p);
        return NAMES[type]+(type==TIMED ? " · "+period(p)+" 秒" : "");
    }
    void configure(int type,int duration) {
        mode=validMode(type);
        seconds=mode==TIMED ? interval(duration) : 0;
        restart();
    }
    void restart() {
        last=elapsed=0;
        ended=exhausted=waitingAtEnd=false;
    }
    boolean due(int type,int duration,long now,boolean allowed,boolean running) {
        long delta=last==0 ? 0 : Math.max(0,Math.min(1000,now-last));
        last=0;
        if (!allowed || exhausted || type<NEXT) return false;
        if (ended) return true;
        if (type!=TIMED || !running) return false;
        last=now;
        elapsed+=delta;
        return elapsed>=duration*1000L;
    }

    interface Change { void apply(int mode,int seconds); }

    static void choose(Context ctx,String title,int mode,int seconds,boolean global,Change result) {
        int first=global ? 1 : 0;
        String[] labels=java.util.Arrays.copyOfRange(NAMES,first,NAMES.length);
        new MaterialAlertDialogBuilder(ctx).setTitle(title)
                .setSingleChoiceItems(labels,mode-first,(dialog,index)->{
                    dialog.dismiss();
                    int chosen=index+first;
                    if (chosen==TIMED) chooseSeconds(ctx,seconds,result);
                    else result.apply(chosen,seconds);
                }).setNegativeButton("取消",null).show();
    }

    static void chooseSeconds(Context ctx,int current,Change result) {
        int[] values={5,10,15,30,60,120,300};
        String[] names={"5 秒","10 秒","15 秒","30 秒","1 分钟","2 分钟","5 分钟","自定义秒数"};
        int selected=values.length;
        for (int i=0;i<values.length;i++) if (values[i]==current) selected=i;
        new MaterialAlertDialogBuilder(ctx).setTitle("轮换间隔 · 当前 "+current+" 秒")
                .setSingleChoiceItems(names,selected,(dialog,index)->{
                    dialog.dismiss();
                    if (index<values.length) { result.apply(TIMED,values[index]); return; }
                    EditText input=new EditText(ctx);
                    input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
                    input.setText(String.valueOf(current));
                    input.setSelectAllOnFocus(true);
                    androidx.appcompat.app.AlertDialog custom=new MaterialAlertDialogBuilder(ctx)
                            .setTitle("自定义间隔（5～86400 秒）").setView(input)
                            .setPositiveButton("确定",null).setNegativeButton("取消",null).create();
                    custom.show();
                    custom.getButton(-1).setOnClickListener(v->{
                        int n=0;
                        try { n=Integer.parseInt(input.getText().toString()); }
                        catch (NumberFormatException ignored) {}
                        if (n<5 || n>86400) { input.setError("请输入 5～86400 的整数"); return; }
                        custom.dismiss();
                        result.apply(TIMED,n);
                    });
                }).setNegativeButton("取消",null).show();
    }
}
