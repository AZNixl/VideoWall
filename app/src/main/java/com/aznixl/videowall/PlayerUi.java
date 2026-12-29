package com.aznixl.videowall;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;

/**
 * 播放界面的视觉组件。
 * 独立于媒体库主题，避免明暗主题切换影响视频上的可读性。
 */
final class PlayerUi {
    static final int SCRIM = 0xB5151820;
    static final int BUTTON = 0xB3181C24;
    static final int CHIP = 0x24FFFFFF;
    static final int FOCUS = 0xFF8FC1FF;
    static final int ACTIVE = 0xFF285CB9;
    static final int ERROR = 0xFFFFADAD;
    static final int TEXT = 0xFFF2F5FA;

    private PlayerUi() {}

    static ImageView button(Context context, int icon, String label,
                            boolean compact, View.OnClickListener listener) {
        ImageView view = new ImageView(context);
        view.setImageResource(icon);
        view.setColorFilter(Color.WHITE);
        view.setContentDescription(label);
        view.setFocusable(true);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int padding = WallUi.dp(context, compact ? 8 : 11);
        view.setPadding(padding, padding, padding, padding);
        view.setBackground(WallUi.ripple(context,
                compact ? BUTTON : CHIP, compact ? 12 : 15, Color.WHITE));
        int size = WallUi.dp(context, compact ? 36 : 44);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        int margin = WallUi.dp(context, compact ? 2 : 3);
        lp.setMargins(margin, 0, margin, 0);
        view.setLayoutParams(lp);
        view.setOnClickListener(listener);
        return view;
    }

    static void styleSeekBar(SeekBar bar, int index) {
        bar.setProgressTintList(ColorStateList.valueOf(FinishUi.highlight()));
        bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x70FFFFFF));
        bar.setContentDescription("第 " + (index + 1) + " 路播放进度");
    }

    static GradientDrawable frame(Context context, boolean focused) {
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        if (focused) {
            border.setStroke(WallUi.dp(context, 2), FinishUi.highlight());
        }
        return border;
    }

    static String time(long ms) {
        long seconds = Math.max(0L, ms) / 1000;
        if (seconds >= 3600) {
            return String.format(java.util.Locale.ROOT, "%d:%02d:%02d",
                    seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    static String actionLabel(int res) {
        if (res == R.drawable.ic_back) return "返回媒体库";
        if (res == R.drawable.ic_play) return "播放";
        if (res == R.drawable.ic_pause) return "暂停";
        if (res == R.drawable.ic_replay) return "全部重新播放";
        if (res == R.drawable.ic_view_grid || res == R.drawable.ic_view_list) return "切换视频布局";
        if (res == R.drawable.ic_volume_up || res == R.drawable.ic_headset) return "切换音频模式";
        if (res == R.drawable.ic_ab_repeat) return "设置 A-B 循环";
        if (res == R.drawable.ic_subtitles) return "字幕设置";
        if (res == R.drawable.ic_language) return "选择音轨";
        if (res == R.drawable.ic_rewind10) return "后退 10 秒";
        if (res == R.drawable.ic_forward10) return "快进 10 秒";
        if (res == R.drawable.ic_fullscreen) return "放大全屏";
        if (res == R.drawable.ic_fullscreen_exit) return "还原视频墙";
        return "播放控制";
    }
}
