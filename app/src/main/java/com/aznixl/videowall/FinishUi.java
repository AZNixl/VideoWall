package com.aznixl.videowall;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.*;

/** Window dressing only: no video readback, blur passes, render loops or per-frame allocations. */
final class FinishUi {
    static final int CLASSIC=0, GLASS=1, DECK=2;
    static final String[] NAMES={"经典原版","浅色液态玻璃","暖银拟物"};
    static final String[] NOTES={"原有平面样式，支持跟随系统和深色", "冰蓝透光面板 · 圆润胶囊与高光边缘", "暖银拉丝底板 · 象牙色面板与机械按键"};
    private static volatile int style;
    static void use(int value){style=value>=0&&value<NAMES.length?value:CLASSIC;}
    static void applyTheme(android.app.Activity a){
        if(!styled())return;
        a.getTheme().applyStyle(style==GLASS?R.style.VwGlass:R.style.VwDeck,true);
        if(a instanceof MainActivity || a instanceof SettingsActivity){
            androidx.core.view.WindowInsetsControllerCompat bars=androidx.core.view.WindowCompat.getInsetsController(a.getWindow(),a.getWindow().getDecorView());
            bars.setAppearanceLightStatusBars(true);
            bars.setAppearanceLightNavigationBars(true);
        }
    }
    static int current(){return style;}
    static boolean styled(){return style!=CLASSIC;}
    static int highlight(){return style==DECK?0xffffbd73:style==GLASS?0xff83edff:PlayerUi.FOCUS;}
    static void backdrop(View view,int fallback){
        if(!styled())view.setBackgroundColor(fallback);
        else view.setBackground(new Backdrop(view.getContext(),style));
    }
    static Drawable panel(Context c,int color,int radius,boolean key,boolean selected){
        return new Panel(c,style,color,radius,key,selected);
    }
    static void playerBar(View v,int fallback){
        if(!styled())v.setBackgroundColor(fallback);
        else v.setBackground(panel(v.getContext(),style==GLASS?0xd0192d46:0xf431302e,0,false,false));
    }
    static void heading(TextView t){
        if(!styled())return;
        t.setTypeface(Typeface.create(style==DECK?"serif":"sans-serif",Typeface.BOLD));
        t.setLetterSpacing(style==GLASS?0.025f:0.045f);
    }
    static void toolbar(LinearLayout bar,int color){
        if(!styled())return;
        bar.setBackground(panel(bar.getContext(),color,style==GLASS?27:13,false,false));
        int gap=WallUi.dp(bar.getContext(),style==GLASS?3:2);
        for(int i=0;i<bar.getChildCount();i++){
            View item=bar.getChildAt(i);
            if(item.getLayoutParams() instanceof LinearLayout.LayoutParams){
                LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)item.getLayoutParams();
                if(lp.weight==0)lp.setMarginEnd(gap);
            }
        }
        LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(-1,-2);
        int m=WallUi.dp(bar.getContext(),10);outer.setMargins(m,m/2,m,m);bar.setLayoutParams(outer);
    }
    private abstract static class FinishDrawable extends Drawable {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final float dp;
        final int kind;
        int alpha=255;
        FinishDrawable(Context c,int k){kind=k;dp=c.getResources().getDisplayMetrics().density;}
        @Override public void setAlpha(int a){alpha=a;invalidateSelf();}
        @Override public int getAlpha(){return alpha;}
        @Override public void setColorFilter(ColorFilter f){p.setColorFilter(f);invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        void ink(int color){p.setShader(null);p.setColor(color);p.setAlpha(Color.alpha(color)*alpha/255);p.setStyle(Paint.Style.FILL);}
        void shade(Shader s){ink(Color.WHITE);p.setShader(s);}
    }
    private static final class Backdrop extends FinishDrawable {
        private Shader wash,a,b,c;
        Backdrop(Context context,int k){super(context,k);}
        @Override protected void onBoundsChange(Rect r){
            if(r.isEmpty())return;
            float w=r.width(),h=r.height();
            if(kind==GLASS){
                wash=new LinearGradient(0,0,w,h,0xffd9edff,0xffedf3ff,Shader.TileMode.CLAMP);
                a=orb(.94f*w,.14f*h,.77f*w,0x9db3b7ff);
                b=orb(.03f*w,.46f*h,.79f*w,0xb984e9df);
                c=orb(.87f*w,.91f*h,.83f*w,0x9fc8d2ff);
            }else wash=new LinearGradient(0,0,w,0,new int[]{0xffcfc9bc,0xffe7e2d7,0xffd4cec0},null,Shader.TileMode.CLAMP);
        }
        Shader orb(float x,float y,float radius,int color){return new RadialGradient(x,y,radius,color,color&0xffffff,Shader.TileMode.CLAMP);}
        @Override public void draw(Canvas canvas){
            Rect r=getBounds();if(r.isEmpty())return;
            shade(wash);canvas.drawRect(r,p);
            if(kind==GLASS){
                shade(a);canvas.drawRect(r,p);shade(b);canvas.drawRect(r,p);shade(c);canvas.drawRect(r,p);
                ink(0x29ffffff);canvas.drawCircle(r.width()*.87f,r.height()*.16f,r.width()*.38f,p);
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp);canvas.drawCircle(r.width()*.14f,r.height()*.47f,r.width()*.42f,p);
            }else{
                p.setStrokeWidth(1f);
                for(float y=r.top;y<r.bottom;y+=dp*3){
                    ink(0x30ffffff);canvas.drawLine(r.left,y,r.right,y,p);
                    ink(0x0b422f21);canvas.drawLine(r.left,y+dp,r.right,y+dp,p);
                }
            }
        }
    }
    private static final class Panel extends FinishDrawable {
        final boolean key,selected,dark,clear;
        final float radius;
        final int fill;
        final RectF face=new RectF();
        private Shader gloss,edge,pressedGloss;
        boolean down;
        Panel(Context c,int k,int color,int radius,boolean key,boolean selected){
            super(c,k);this.key=key;this.selected=selected;
            clear=color==Color.TRANSPARENT && radius==0;
            boolean video=color==PlayerUi.CHIP||color==PlayerUi.SCRIM||color==PlayerUi.BUTTON;
            if(video)color=k==GLASS?0xb61b344f:0xeb3c3934;
            if(color==Color.TRANSPARENT&&!clear)color=k==GLASS?0x9bffffff:0xfff4efe3;
            dark=Color.red(color)*.3+Color.green(color)*.59+Color.blue(color)*.11<140;
            fill=color;
            this.radius=dp*(radius==0?0:k==GLASS?(key?32:radius+5):Math.min(12,radius));
        }
        @Override public boolean isStateful(){return !clear;}
        @Override protected boolean onStateChange(int[] states){
            boolean pressed=false;
            for(int v:states)if(v==android.R.attr.state_pressed)pressed=true;
            if(pressed==down)return false;
            down=pressed;invalidateSelf();return true;
        }
        @Override public void getOutline(Outline o){o.setRoundRect(getBounds(),radius);}
        @Override protected void onBoundsChange(Rect r){
            if(r.isEmpty()||clear)return;
            float x=r.left,y=r.top,w=r.width(),h=r.height();
            if(kind==GLASS){
                gloss=new LinearGradient(x,y,x+w*.12f,y+h,new int[]{dark?0x30ffffff:0x8affffff,0x08ffffff,0x0b97d7f2,0x38ffffff},new float[]{0,.35f,.78f,1},Shader.TileMode.CLAMP);
                edge=new LinearGradient(x,y,x+w*.5f,y+h,new int[]{0xffffffff,0x78ffffff,0x4274a4cc,0xe0ffffff},null,Shader.TileMode.CLAMP);
            }else{
                gloss=new LinearGradient(x,y,x,y+h,new int[]{dark?0x28ffffff:0x95ffffff,0x04ffffff,key?0x28372a18:0x12372a18},new float[]{0,.34f,1},Shader.TileMode.CLAMP);
                pressedGloss=new LinearGradient(x,y,x,y+h,0x40352c23,0x1affffff,Shader.TileMode.CLAMP);
                edge=new LinearGradient(x,y,x,y+h,0xbdffffff,0x8074634d,Shader.TileMode.CLAMP);
            }
        }
        @Override public void draw(Canvas canvas){
            Rect r=getBounds();if(r.isEmpty()||clear)return;
            float pad=radius>0?dp*.65f:0f;
            face.set(r);face.inset(pad,pad);
            if(kind==DECK&&radius>0){
                ink(dark?0xff1e1b18:0xff938b7e);canvas.drawRoundRect(face,radius,radius,p);
                if(down)face.top+=dp*1.6f;else face.bottom-=dp*(key?2.6f:1.5f);
            }
            ink(fill);canvas.drawRoundRect(face,radius,radius,p);
            shade(kind==DECK&&down?pressedGloss:gloss);canvas.drawRoundRect(face,radius,radius,p);
            if(kind==GLASS&&down){ink(0x263286b9);canvas.drawRoundRect(face,radius,radius,p);}
            shade(edge);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp*(kind==GLASS?1.25f:1));canvas.drawRoundRect(face,radius,radius,p);
            if(kind==DECK&&radius>0){
                face.inset(dp*1.45f,dp*1.45f);ink(dark?0x35ffffff:0x4563492e);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp*.6f);canvas.drawRoundRect(face,radius*.85f,radius*.85f,p);
            }
            if(selected){ink(kind==GLASS?0xff155ad4:0xffa24b18);face.inset(dp,dp);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp*2);canvas.drawRoundRect(face,radius,radius,p);}
        }
    }
    /** The swatches use exactly the same renderers as the actual media library. */
    static View sample(Context c,int kind,boolean selected,Runnable apply){
        LinearLayout card=new LinearLayout(c);card.setOrientation(LinearLayout.VERTICAL);
        int m=WallUi.dp(c,12);card.setPadding(m,m,m,m);
        int color=kind==GLASS?0xff074f94:kind==DECK?0xff884018:0xff3847aa;
        if(kind==CLASSIC)card.setBackground(new ColorDrawable(0xffeef0f8));else card.setBackground(new Backdrop(c,kind));
        LinearLayout panel=new LinearLayout(c);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(m,m,m,m);
        if(kind!=CLASSIC)panel.setBackground(new Panel(c,kind,kind==GLASS?0xaaffffff:0xfff5f0e5,16,false,selected));
        LinearLayout line=new LinearLayout(c);line.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title=new TextView(c);title.setText(NAMES[kind]);title.setTextSize(19);title.setTextColor(0xff182739);title.setTypeface(Typeface.DEFAULT_BOLD);
        line.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView chip=new TextView(c);chip.setGravity(android.view.Gravity.CENTER);chip.setTextSize(15);chip.setText(selected?"✓ 使用中":"切换");
        chip.setTextColor(Color.WHITE);chip.setDuplicateParentStateEnabled(true);
        if(kind==CLASSIC)chip.setBackgroundColor(color);else chip.setBackground(new Panel(c,kind,color,14,true,false));
        line.addView(chip,new LinearLayout.LayoutParams(WallUi.dp(c,84),WallUi.dp(c,42)));
        panel.addView(line);TextView detail=new TextView(c);detail.setText(NOTES[kind]);detail.setTextSize(15);detail.setTextColor(0xff354050);detail.setPadding(0,m/2,0,0);panel.addView(detail);
        panel.setDuplicateParentStateEnabled(true);line.setDuplicateParentStateEnabled(true);card.addView(panel);
        card.setOnClickListener(v->apply.run());card.setFocusable(true);card.setSelected(selected);card.setContentDescription(NAMES[kind]+(selected?"，使用中":"，点击切换"));
        return card;
    }
}
