package com.aznixl.videowall;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 窗口管理、视频选择和收藏夹共用的可回收图文列表。 */
final class VideoPreviewAdapter extends BaseAdapter {
    interface Host {
        void thumbnail(MediaItem item, ImageView target);
        void open(MediaItem item);
        void favorite(MediaItem item);
        void close(MediaItem item);
        void quick(MediaItem item, int action);
    }

    static final class Entry {
        final MediaItem item;
        final String title, detail;
        final boolean highlighted;
        String policy;
        boolean locked;

        Entry(MediaItem item, String title, String detail, boolean highlighted) {
            this.item = item;
            this.title = title;
            this.detail = detail;
            this.highlighted = highlighted;
        }
    }

    private final Context context;
    private final Host host;
    private final boolean allowClose;
    private final int text, muted, accent, card, selected;
    private final List<Entry> entries = new ArrayList<>();
    private Set<String> favorites = java.util.Collections.emptySet();
    private final int slop;

    VideoPreviewAdapter(Context context, Host host, boolean allowClose,
                        int text, int muted, int accent, int card, int selected) {
        this.context = context;
        this.host = host;
        this.allowClose = allowClose;
        this.text = text;
        this.muted = muted;
        this.accent = accent;
        this.card = card;
        this.selected = selected;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    void submit(List<Entry> rows, Set<String> ids) {
        entries.clear();
        entries.addAll(rows);
        favorites = ids;
        notifyDataSetChanged();
    }

    private int dp(int v) { return WallUi.dp(context, v); }
    @Override public int getCount() { return entries.size(); }
    @Override public Entry getItem(int i) { return entries.get(i); }
    @Override public long getItemId(int i) { return entries.get(i).item.id; }
    @Override public boolean hasStableIds() { return true; }

    private TextView label(int size, int color) {
        TextView v = new TextView(context);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private final class Row extends FrameLayout {
        final LinearLayout face;
        final ImageView preview;
        final TextView title, detail, star, action;
        Entry bound;
        TextView strategy, lock;
        float startX, startY;
        int direction;
        boolean active;

        Row() {
            super(VideoPreviewAdapter.this.context);
            setPadding(dp(8), dp(4), dp(8), dp(4));
            action = label(16, Color.WHITE);
            action.setPadding(dp(12), 0, dp(12), 0);
            addView(action, new FrameLayout.LayoutParams(-1, -1));
            face = new LinearLayout(context);
            face.setGravity(Gravity.CENTER_VERTICAL);
            face.setPadding(dp(8), dp(10), 0, dp(10));
            addView(face, new FrameLayout.LayoutParams(-1, -2));
            preview = new ImageView(context);
            WallUi.roundImage(preview, selected);
            face.addView(preview, new LinearLayout.LayoutParams(dp(86), dp(64)));
            LinearLayout words = new LinearLayout(context);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(10), 0, 0, 0);
            title = label(16, text);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            detail = label(14, muted);
            detail.setPadding(0, dp(4), 0, 0);
            words.addView(title);
            words.addView(detail);
            face.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
            star = label(26, accent);
            star.setGravity(Gravity.CENTER);
            face.addView(star, new LinearLayout.LayoutParams(dp(48), dp(56)));
            star.setOnClickListener(v -> {
                if (bound != null) host.favorite(bound.item);
            });
            face.setOnClickListener(v -> {
                if (bound != null) host.open(bound.item);
            });
            if (allowClose) {
                LinearLayout body = new LinearLayout(context);
                body.setOrientation(LinearLayout.VERTICAL);
                removeView(face);
                body.addView(face,new LinearLayout.LayoutParams(-1,-2));
                LinearLayout tools=new LinearLayout(context);
                tools.setPadding(dp(8),0,dp(8),dp(4));
                strategy=tool(tools,"策略",0,0);
                lock=tool(tools,"锁定",1,60);
                tool(tools,"⋮",3,46).setContentDescription("更多窗口操作");
                body.addView(tools);
                addView(body,new FrameLayout.LayoutParams(-1,-2));
            }
            face.setOnTouchListener(this::touch);
        }

        private TextView tool(LinearLayout tools,String name,int code,int width) {
            TextView button=label(code==3 ? 24 : 15,accent);
            button.setGravity(Gravity.CENTER);
            button.setText(name);
            button.setMaxLines(2);
            button.setBackground(WallUi.ripple(context,card,10,accent));
            button.setOnClickListener(v->{ if (bound!=null) host.quick(bound.item,code); });
            tools.addView(button,new LinearLayout.LayoutParams(dp(width),dp(48),width==0 ? 1f : 0f));
            return button;
        }

        boolean starred() {
            return bound != null && favorites.contains(Long.toString(bound.item.id));
        }

        void reset() {
            if (active && direction == 1) requestDisallowInterceptTouchEvent(false);
            active = false;
            direction = 0;
            face.setTranslationX(0);
            action.setVisibility(INVISIBLE);
        }

        void bind(Entry row) {
            reset();
            bound = row;
            if (allowClose) {
                strategy.setText(row.policy+"  ▾");
                lock.setText(row.locked ? "解锁" : "锁定");
                lock.setBackground(WallUi.ripple(context,row.locked ? selected : card,10,accent));
                preview.setContentDescription("换源："+row.item.name);
            }
            title.setText(row.title);
            detail.setText(row.detail);
            face.setBackground(WallUi.surface(context, row.highlighted ? selected : card, 12));
            star.setText(starred() ? "★" : "☆");
            star.setContentDescription((starred() ? "取消收藏 " : "收藏 ") + row.item.name);
            preview.setImageDrawable(null);
            preview.setTag(null);
            host.thumbnail(row.item, preview);
        }

        boolean touch(View view, MotionEvent e) {
            int type = e.getActionMasked();
            if (type == MotionEvent.ACTION_CANCEL || e.getPointerCount() != 1) {
                reset();
                return true;
            }
            if (type == MotionEvent.ACTION_DOWN) {
                reset();
                active = true;
                startX = e.getRawX();
                startY = e.getRawY();
                return true;
            }
            if (!active || bound == null) return true;
            float dx = e.getRawX() - startX;
            float dy = e.getRawY() - startY;
            float x = Math.abs(dx), y = Math.abs(dy);
            if (direction == 0 && Math.max(x, y) > slop) {
                direction = x > y * 1.5f ? 1 : 2;
                if (direction == 1) requestDisallowInterceptTouchEvent(true);
            }
            if (type == MotionEvent.ACTION_MOVE && direction == 1) {
                boolean right = dx > 0;
                if (!right && !allowClose) {
                    face.setTranslationX(0);
                    action.setVisibility(INVISIBLE);
                    return true;
                }
                action.setVisibility(VISIBLE);
                action.setText(right ? (starred() ? "取消收藏" : "收藏") : "关闭");
                action.setGravity(Gravity.CENTER_VERTICAL | (right ? Gravity.LEFT : Gravity.RIGHT));
                action.setBackground(WallUi.surface(context, right ? 0xFF28634D : 0xFFA53B42, 12));
                float limit = face.getWidth() * .55f;
                face.setTranslationX(Math.max(-limit, Math.min(limit, dx)));
            }
            if (type == MotionEvent.ACTION_UP) {
                Entry row = bound;
                boolean tap = direction == 0;
                boolean swipe = direction == 1 && x > y * 1.5f
                        && x >= Math.max(dp(64), face.getWidth() * .28f);
                reset();
                if (tap && allowClose && e.getX()>=preview.getLeft() && e.getX()<preview.getRight()
                        && e.getY()>=preview.getTop() && e.getY()<preview.getBottom())
                    host.quick(row.item,2);
                else if (tap) view.performClick();
                else if (swipe && dx > 0) host.favorite(row.item);
                else if (swipe && allowClose) host.close(row.item);
            }
            return true;
        }
    }

    @Override public View getView(int position, View convert, ViewGroup parent) {
        Row row = convert instanceof Row ? (Row) convert : new Row();
        row.bind(getItem(position));
        return row;
    }
}
