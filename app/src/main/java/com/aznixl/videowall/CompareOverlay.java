package com.aznixl.videowall;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

/** Overlay controls never resize the video grid or steal the gesture revealing them. */
final class CompareOverlay extends FrameLayout {
    private final FrameLayout[] boxes;
    private final View[] labels;
    private View toolbar, progress;
    private boolean playing, touching, visible = true;
    private int selected;
    private final Runnable hide = () -> {
        if (playing && !touching && isAttachedToWindow()) display(false);
    };

    CompareOverlay(Context context, FrameLayout[] boxes, View[] labels) {
        super(context);
        this.boxes = boxes;
        this.labels = labels;
    }

    void attach(View grid, View top, View bar, int barHeight) {
        toolbar = top;
        progress = bar;
        FinishUi.playerBar(top,0xd912151a);
        FinishUi.playerBar(bar,0xd912151a);
        if(FinishUi.styled()&&bar instanceof android.widget.SeekBar){
            android.widget.SeekBar seek=(android.widget.SeekBar)bar;
            seek.setProgressTintList(android.content.res.ColorStateList.valueOf(FinishUi.highlight()));
            seek.setThumbTintList(android.content.res.ColorStateList.valueOf(0xfffafbfc));
            seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x78ffffff));
        }
        top.setClickable(true);
        addView(grid, new LayoutParams(-1, -1));
        addView(top, new LayoutParams(-1, -2, Gravity.TOP));
        addView(bar, new LayoutParams(-1, barHeight, Gravity.BOTTOM));
    }

    void select(int index) {
        selected = index;
        for (int i = 0; i < boxes.length; i++) {
            boxes[i].setForeground(visible && i == index ? PlayerUi.frame(getContext(), true) : null);
        }
    }

    private void display(boolean show) {
        if (show == visible) return;
        visible = show;
        int state = show ? VISIBLE : INVISIBLE;
        toolbar.setVisibility(state);
        progress.setVisibility(state);
        for (View label : labels) label.setVisibility(state);
        select(selected);
    }

    void playback(boolean active) {
        playing = active;
        removeCallbacks(hide);
        if (!active) {
            touching = false;
            display(true);
        } else if (!touching) postDelayed(hide, 3000);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            removeCallbacks(hide);
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_DOWN) display(true);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            playback(playing);
        }
        return handled || touching || action == MotionEvent.ACTION_UP;
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(hide);
        super.onDetachedFromWindow();
    }
}
