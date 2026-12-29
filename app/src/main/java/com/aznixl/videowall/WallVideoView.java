package com.aznixl.videowall;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Surface;
import android.view.TextureView;

import java.io.IOException;

/** 每格一个固定尺寸的纹理视图。矩阵仅改变视频内容，控件和父窗口不参与变换。 */
final class WallVideoView extends TextureView implements TextureView.SurfaceTextureListener {
    static final int FIT = 0, CROP = 1, STRETCH = 2;
    private final Matrix matrix = new Matrix();
    private MediaPlayer player;
    private Surface surface;
    private Uri pending;
    private boolean ready;
    private int videoWidth, videoHeight;
    private int mode = FIT;
    private float scale = 1f, offsetX, offsetY;
    private float extentX, extentY;
    private int pictureBottom;
    private MediaPlayer.OnPreparedListener prepared;
    private MediaPlayer.OnErrorListener error;
    private MediaPlayer.OnCompletionListener completion;
    private Runnable geometryChanged;

    WallVideoView(Context context) {
        super(context);
        setOpaque(false);
        setSurfaceTextureListener(this);
    }

    void setOnPreparedListener(MediaPlayer.OnPreparedListener value) { prepared = value; }
    void setOnErrorListener(MediaPlayer.OnErrorListener value) { error = value; }
    void setOnCompletionListener(MediaPlayer.OnCompletionListener value) { completion = value; }
    void setGeometryChanged(Runnable value) { geometryChanged = value; }
    int pictureBottom() { return pictureBottom > 0 ? pictureBottom : getHeight(); }
    int mode() { return mode; }
    float scaleFactor() { return scale; }

    float panX() { return offsetX; }
    float panY() { return offsetY; }

    void restorePicture(int type, float zoom, float x, float y) {
        pictureRevision++;trimX=trimY=0;
        mode = type == CROP || type == STRETCH ? type : FIT;
        scale = Math.max(1f, Math.min(5f, zoom));
        offsetX = clamp(x);
        offsetY = clamp(y);
        transform();
    }

    void changeMode(int value){
        float x=trimX,y=trimY;
        setMode(value);trim(x,y);
    }
    void setMode(int value) {
        pictureRevision++;trimX=trimY=0;
        mode = value == CROP || value == STRETCH ? value : FIT;
        scale = 1f;
        offsetX = offsetY = 0f;
        transform();
    }

    private static float clamp(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }

    // 以双指中心为锚点，偏移按可平移范围归一化，换布局后仍可恢复。
    void gesture(float ratio, float oldX, float oldY, float x, float y) {
        if (videoWidth <= 0 || videoHeight <= 0 || !(ratio > 0f)) return;
        pictureRevision++;
        float next = Math.max(1f, Math.min(5f, scale * ratio));
        float k = next / scale;
        float dx = x - getWidth() / 2f - k * (oldX - getWidth() / 2f - offsetX * extentX);
        float dy = y - getHeight() / 2f - k * (oldY - getHeight() / 2f - offsetY * extentY);
        scale = next;
        measureRange();
        offsetX = extentX > 0 ? clamp(dx / extentX) : 0;
        offsetY = extentY > 0 ? clamp(dy / extentY) : 0;
        transform();
    }

    private float imageW, imageH, trimX, trimY;
    private int pictureRevision;
    int pictureRevision(){return pictureRevision;}
    float trimX(){return trimX;}
    float trimY(){return trimY;}
    void trim(float x,float y){
        pictureRevision++;
        trimX=x>0&&x<.25f?x:0;
        trimY=y>0&&y<.25f?y:0;
        transform();
    }

    private void measureRange() {
        float w = getWidth(), h = getHeight();
        float contentW=videoWidth*(1-2*trimX),contentH=videoHeight*(1-2*trimY);
        float sx = w / contentW, sy = h / contentH;
        float factor = mode == CROP ? Math.max(sx, sy) : Math.min(sx, sy);
        imageW = (mode == STRETCH ? w : contentW * factor) * scale;
        imageH = (mode == STRETCH ? h : contentH * factor) * scale;
        extentX = Math.max(0f, (imageW - w) / 2f);
        extentY = Math.max(0f, (imageH - h) / 2f);
    }

    private void transform() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || videoWidth <= 0 || videoHeight <= 0) return;
        measureRange();
        float left = (w - imageW) / 2f + offsetX * extentX;
        float top = (h - imageH) / 2f + offsetY * extentY;
        float fullW=imageW/(1-2*trimX),fullH=imageH/(1-2*trimY);
        matrix.setScale(fullW/w,fullH/h);
        matrix.postTranslate(left-trimX*fullW,top-trimY*fullH);
        setTransform(matrix);
        int bottom = Math.min(h, Math.round(top + imageH));
        if (bottom != pictureBottom) {
            pictureBottom = bottom;
            if (geometryChanged != null) geometryChanged.run();
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        transform();
    }

    void videoSize(int w, int h) {
        if (w <= 0 || h <= 0) return;
        videoWidth = w;
        videoHeight = h;
        transform();
    }

    void setVideoURI(Uri uri) {
        stopPlayback();
        pending = uri;
        setMode(FIT);
        openIfReady();
    }

    private void openIfReady() {
        if (surface == null || pending == null || player != null) return;
        Uri uri = pending;
        pending = null;
        try {
            MediaPlayer p = new MediaPlayer();
            player = p;
            p.setOnErrorListener((mp, what, extra) -> {
                if (player == mp) fail(what, extra);
                return true;
            });
            p.setOnVideoSizeChangedListener((mp, w, h) -> {
                if (player == mp) videoSize(w, h);
            });
            p.setOnCompletionListener(mp -> {
                if (player == mp && completion != null) completion.onCompletion(mp);
            });
            p.setOnPreparedListener(mp -> {
                if (player != mp) return;
                ready = true;
                videoSize(mp.getVideoWidth(), mp.getVideoHeight());
                if (prepared != null) prepared.onPrepared(mp);
            });
            p.setSurface(surface);
            p.setDataSource(getContext(), uri);
            p.prepareAsync();
        } catch (IOException | RuntimeException ex) {
            fail(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0);
        }
    }

    private void fail(int what, int extra) {
        MediaPlayer failed = player;
        stopPlayback();
        if (error != null) error.onError(failed, what, extra);
    }

    void pause() {
        if (ready && player != null && player.isPlaying()) player.pause();
    }

    void stopPlayback() {
        pending = null;
        ready = false;
        MediaPlayer old = player;
        player = null;
        videoWidth = videoHeight = pictureBottom = 0;
        if (old != null) old.release();
    }

    void suspend() { stopPlayback(); }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        surface = new Surface(texture);
        if (player == null) openIfReady();
        else {
            try {
                player.setSurface(surface);
            } catch (RuntimeException ex) {
                fail(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0);
                return;
            }
            // 重新绑定输出时，暂停实例可能没有新帧；仅请求刷新当前位置。
            // 不调用 start，不将已结束的视频拉回开头。
            if (ready) {
                try {
                    if (!player.isPlaying()) {
                        int pos = player.getCurrentPosition();
                        int duration = player.getDuration();
                        if (duration > 0 && pos >= 0 && pos < duration - 250)
                            player.seekTo(pos);
                    }
                } catch (RuntimeException ignored) {
                    // 个别设备不支持重新定位，保留播放器原有状态。
                }
            }
        }
        transform();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        try {
            if (player != null) player.setSurface(null);
        } catch (RuntimeException ex) {
            fail(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0);
        } finally {
            if (surface != null) surface.release();
            surface = null;
        }
        return true;
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {
        transform();
    }
    long frameTime;
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        frameTime=android.os.SystemClock.uptimeMillis();
    }
}
