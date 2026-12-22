package com.aznixl.videowall;

import android.animation.ValueAnimator;
import android.media.MediaPlayer;

/** 每个播放窗口一个通道。只调实例增益，不修改系统音量。 */
final class WallAudioController {
    int level = 100, audible = 100;
    private MediaPlayer owner;
    private ValueAnimator fade;
    private float current, target;

    void level(int percent) {
        level = Math.max(0, Math.min(100, percent));
        if (level > 0) audible = level;
    }

    void copyLevels(WallAudioController other) {
        level = other.level;
        audible = other.audible;
    }

    static float gain(int mode, int level, boolean selected, boolean hidden, int background) {
        if (hidden || level == 0 || mode == Prefs.AUDIO_MUTE) return 0f;
        switch (mode) {
            case Prefs.AUDIO_ALL: return 1f;
            case Prefs.AUDIO_FOCUS: return selected ? 1f : 0f;
            case Prefs.AUDIO_MIX: return level / 100f;
            case Prefs.AUDIO_DUCK: return selected ? 1f : background / 100f;
            default: return 0f;
        }
    }

    void detach() {
        if (fade != null) fade.cancel();
        fade = null;
        owner = null;
    }

    private void write(MediaPlayer player, float gain) {
        if (player != owner) return;
        try {
            player.setVolume(gain, gain);
            current = gain;
        } catch (IllegalStateException ignored) { detach(); }
    }

    void apply(MediaPlayer player, float next, int duration) {
        if (player == null) { detach(); return; }
        boolean initial = owner != player;
        if (initial) { detach(); owner = player; }
        if (!initial && target == next && duration > 0) return;
        if (fade != null) fade.cancel();
        fade = null;
        target = next;
        if (initial || duration == 0 || current == next) {
            write(player, next);
            return;
        }
        fade = ValueAnimator.ofFloat(current, next);
        fade.setDuration(duration);
        fade.addUpdateListener(a -> {
            if (a == fade && owner == player) write(player, (Float)a.getAnimatedValue());
        });
        fade.start();
    }
}
