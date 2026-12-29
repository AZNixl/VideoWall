package com.aznixl.videowall;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 媒体库和设置页共用的界面规范。播放浮层使用独立配色。 */
final class WallUi {
    static final int PAGE = 16;
    static final int CARD_RADIUS = 16;
    static final int IMAGE_RADIUS = 12;
    static final int BUTTON_RADIUS = 14;
    static final int TOUCH = 48;
    static final int TITLE = 24;
    static final int BODY = 16;
    static final int CAPTION = 14;

    private WallUi() {}

    static int dp(Context context, float value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    static android.graphics.drawable.Drawable surface(Context context,int color,int radius){
        if(FinishUi.styled())return FinishUi.panel(context,color,radius,false,false);
        return flat(context,color,radius);
    }
    private static GradientDrawable flat(Context context,int color,int radius){
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(context, radius));
        return bg;
    }

    static RippleDrawable ripple(Context context, int fill, int radius, int accent) {
        return new RippleDrawable(
                ColorStateList.valueOf(Palette.alpha(accent, 0.16f)),
                FinishUi.styled()?FinishUi.panel(context,fill,radius,true,false):flat(context,fill,radius),
                flat(context,Color.WHITE,FinishUi.current()==FinishUi.GLASS&&radius>0?32:radius));
    }

    static ImageView icon(Context context, int resource, int tint,
                          String label, View.OnClickListener listener) {
        ImageView icon = new ImageView(context);
        icon.setImageResource(resource);
        icon.setColorFilter(tint);
        icon.setContentDescription(label);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int padding = dp(context, 12);
        icon.setPadding(padding, padding, padding, padding);
        icon.setBackground(ripple(context, Color.TRANSPARENT, 24, tint));
        int size = dp(context, TOUCH);
        icon.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        icon.setOnClickListener(listener);
        icon.setFocusable(true);
        return icon;
    }

    static TextView title(Context context, String label, int color) {
        TextView text = new TextView(context);
        text.setText(label);
        text.setTextColor(color);
        text.setTextSize(TITLE);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setGravity(Gravity.CENTER_VERTICAL);
        FinishUi.heading(text);
        return text;
    }

    static void roundImage(ImageView image, int placeholder) {
        image.setBackground(surface(image.getContext(), placeholder, IMAGE_RADIUS));
        image.setClipToOutline(true);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
    }
}
