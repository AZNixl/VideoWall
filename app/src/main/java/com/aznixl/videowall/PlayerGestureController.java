package com.aznixl.videowall;

import android.os.Handler;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * 每个视频窗口独立的手势识别器。
 * 不持有 MediaPlayer，也不直接修改播放状态。
 * 一次触摸只允许锁定一个操作，取消事件不提交换片或进度。
 */
final class PlayerGestureController implements View.OnTouchListener {
    interface Host {
        boolean valid();
        boolean solo();
        boolean secondary();
        void tap();
        void doubleTap();
        void edgeStart(float x, int width);
        void edgeMove(View view, float dy);
        void edgeEnd();
        void swipe(int step);
        int duration();
        int position();
        void preview(int target, int duration, int delta);
        void seek(int target);
        void clearPreview();
        boolean canTransform();
        void transform(float ratio, float oldX, float oldY, float x, float y);
        void resetTransform();
        boolean boost();
        void restoreSpeed();
    }

    private static final int IDLE = 0;
    private static final int WAIT = 1;
    private static final int HORIZONTAL = 2;
    private static final int VERTICAL = 3;
    private static final int BOOST = 4;
    private static final int CONSUMED = 5;
    private static final int TRANSFORM = 6;
    private float centerX, centerY, span;
    private float firstX, firstY, secondX, secondY;
    private boolean transformed, resetCandidate;

    private final Host host;
    private final Handler ui;
    private final float density;
    private final int doubleSlop;
    private final int doubleTimeout;
    private final int holdTimeout;

    private int state = IDLE;
    private float downX, downY;
    private int width, height;
    private boolean solo, secondary, changeVideo;
    private boolean moved, secondTap;
    private boolean waitingTap;
    private float tapX, tapY;
    private long tapTime;
    private boolean tapSolo;
    private int startPosition, duration, target;

    PlayerGestureController(View view, Handler ui, Host host) {
        this.ui = ui;
        this.host = host;
        density = view.getResources().getDisplayMetrics().density;
        doubleSlop = ViewConfiguration.get(view.getContext()).getScaledDoubleTapSlop();
        doubleTimeout = ViewConfiguration.getDoubleTapTimeout();
        holdTimeout = ViewConfiguration.getLongPressTimeout();
    }

    private float dp(float value) {
        return value * density;
    }

    private final Runnable confirmTap = this::finishTap;
    private final Runnable hold = this::startHold;

    private void finishTap() {
        if (!waitingTap) return;
        waitingTap = false;
        if (tapSolo && host.valid() && host.solo()) host.tap();
    }

    private void startHold() {
        if (state != WAIT || moved || !host.valid()
                || host.solo() != solo || host.secondary() != secondary) return;
        secondTap = false;
        state = host.boost() ? BOOST : CONSUMED;
    }

    /** 进度跨度按片长缩放，每个窗口宽度最多对应 120 秒。 */
    static int seekTarget(int origin, int duration, float dx, int width) {
        if (duration <= 0 || width <= 0) return Math.max(0, origin);
        long span = Math.min(120000L, duration);
        double fraction = Math.max(-1d, Math.min(1d, dx / (double) width));
        long result = origin + Math.round(fraction * span);
        return (int) Math.max(0L, Math.min((long) duration, result));
    }

    static int axis(float dx, float dy, float threshold) {
        float x = Math.abs(dx);
        float y = Math.abs(dy);
        if (Math.max(x, y) <= threshold) return 0;
        if (x > 1.4f * y) return 1;
        if (y > 1.4f * x) return 2;
        return 0;
    }

    boolean busy() { return state != IDLE || waitingTap; }

    private void endTouch() {
        ui.removeCallbacks(hold);
        int previous = state;
        state = IDLE;
        if (previous == BOOST) host.restoreSpeed();
        if (previous == HORIZONTAL || previous == TRANSFORM) host.clearPreview();
        resetCandidate = false;
        if (previous == VERTICAL && !changeVideo) host.edgeEnd();
        secondTap = false;
    }

    /** 退出、失去焦点、拖进度条、替换窗口时统一撤销。 */
    void cancel() {
        ui.removeCallbacks(confirmTap);
        waitingTap = false;
        endTouch();
    }

    private void begin(View view, MotionEvent event) {
        endTouch();
        width = view.getWidth();
        height = view.getHeight();
        if (width <= 0 || height <= 0) return;
        solo = host.solo();
        secondary = host.secondary();
        downX = event.getX();
        downY = event.getY();
        moved = false;
        state = WAIT;
        changeVideo = !solo || (downX >= width * .2f && downX <= width * .8f);
        if (!changeVideo) host.edgeStart(downX, width);

        long elapsed = event.getEventTime() - tapTime;
        float tx = downX - tapX;
        float ty = downY - tapY;
        secondTap = waitingTap && !secondary && solo == tapSolo
                && elapsed >= 0 && elapsed <= doubleTimeout
                && tx * tx + ty * ty <= (float) doubleSlop * doubleSlop;

        ui.removeCallbacks(confirmTap);
        if (secondTap) waitingTap = false;
        else finishTap();
        ui.postDelayed(hold, holdTimeout);
    }

    private void tap(MotionEvent event) {
        if (secondTap) {
            secondTap = false;
            host.doubleTap();
            return;
        }
        // 侧栏单击会立即交换主屏，不能延迟，也不留双击候选。
        if (secondary && !solo) {
            host.tap();
            return;
        }
        tapX = downX;
        tapY = downY;
        tapTime = event.getEventTime();
        tapSolo = solo;
        waitingTap = true;
        ui.postDelayed(confirmTap, doubleTimeout);
        // 多路立即选中；单路等双击窗口结束再播放/暂停。
        if (!solo) host.tap();
    }

    private float distance(MotionEvent event) {
        return (float) Math.hypot(event.getX(1) - event.getX(0),
                event.getY(1) - event.getY(0));
    }

    private void beginTransform(MotionEvent event) {
        boolean cleanTap = state == WAIT && !moved
                && event.getEventTime() - event.getDownTime() <= 180;
        cancel();
        if (!host.canTransform()) return;
        firstX = event.getX(0);
        firstY = event.getY(0);
        secondX = event.getX(1);
        secondY = event.getY(1);
        centerX = (firstX + secondX) / 2f;
        centerY = (firstY + secondY) / 2f;
        span = Math.max(dp(8), distance(event));
        transformed = false;
        resetCandidate = cleanTap;
        state = TRANSFORM;
    }

    private void updateTransform(MotionEvent event) {
        float x = (event.getX(0) + event.getX(1)) / 2f;
        float y = (event.getY(0) + event.getY(1)) / 2f;
        float nextSpan = Math.max(dp(8), distance(event));
        if (!transformed) {
            double travel0 = Math.hypot(event.getX(0) - firstX, event.getY(0) - firstY);
            double travel1 = Math.hypot(event.getX(1) - secondX, event.getY(1) - secondY);
            if (Math.max(travel0, travel1) < dp(7)) return;
            transformed = true;
            resetCandidate = false;
        }
        host.transform(nextSpan / span, centerX, centerY, x, y);
        centerX = x;
        centerY = y;
        span = nextSpan;
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        int action = event.getActionMasked();
        if (!host.valid() || action == MotionEvent.ACTION_CANCEL
                || event.getPointerCount() > 2) {
            cancel();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (event.getPointerCount() == 2 && state != IDLE
                    && state != CONSUMED && state != TRANSFORM)
                beginTransform(event);
            else cancel();
            return true;
        }
        if (state == TRANSFORM) {
            if (!host.canTransform() || event.getPointerCount() != 2
                    || width != view.getWidth() || height != view.getHeight()
                    || solo != host.solo() || secondary != host.secondary()) {
                cancel();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_UP)
                updateTransform(event);
            if (action == MotionEvent.ACTION_POINTER_UP) {
                boolean reset = resetCandidate && !transformed
                        && event.getEventTime() - event.getDownTime() <= 260;
                endTouch();
                state = CONSUMED;
                if (reset) host.resetTransform();
            }
            return true;
        }
        if (event.getPointerCount() != 1) {
            cancel();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            begin(view, event);
            return true;
        }
        if (state == IDLE) return true;
        if (solo != host.solo() || secondary != host.secondary()
                || width != view.getWidth() || height != view.getHeight()) {
            cancel();
            return true;
        }

        boolean up = action == MotionEvent.ACTION_UP;
        if (state == BOOST || state == CONSUMED) {
            if (up) endTouch();
            return true;
        }
        if (!up && action != MotionEvent.ACTION_MOVE) return true;

        float dx = event.getX() - downX;
        float dy = downY - event.getY();
        if (state == WAIT && Math.max(Math.abs(dx), Math.abs(dy)) > dp(12)) {
            moved = true;
            secondTap = false;
            ui.removeCallbacks(hold);
            int direction = axis(dx, dy, dp(12));
            if (direction == 1) {
                duration = host.duration();
                startPosition = host.position();
                state = duration > 0 ? HORIZONTAL : CONSUMED;
            } else if (direction == 2) {
                state = VERTICAL;
            }
        }

        if (state == HORIZONTAL) {
            target = seekTarget(startPosition, duration, dx, width);
            if (up) {
                int commit = target;
                endTouch();
                if (Math.abs(dx) > dp(12) && host.valid()) host.seek(commit);
            } else {
                host.preview(target, duration, target - startPosition);
            }
            return true;
        }

        if (state == VERTICAL) {
            if (!changeVideo && !up && Math.abs(dy) > dp(14)) {
                host.edgeMove(view, dy);
            }
            if (up) {
                float threshold = Math.max(dp(24), Math.min(dp(64), height * .18f));
                boolean replace = changeVideo && Math.abs(dy) >= threshold
                        && Math.abs(dy) > 1.4f * Math.abs(dx);
                endTouch();
                if (replace && host.valid()) host.swipe(dy > 0 ? 1 : -1);
            }
            return true;
        }

        if (up) {
            ui.removeCallbacks(hold);
            boolean click = state == WAIT && !moved;
            state = IDLE;
            if (click) tap(event);
            secondTap = false;
        }
        return true;
    }
}
